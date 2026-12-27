package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PointMembershipIndex.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Membership;

class PointMembershipIndexTest {
    @Test void anEndpointCapIncludesItsCircleButNothingBeyond() {
        var band = new Band(8, 8, 16, 8, 1, 5);
        var entry = new Entry(Membership.ACTIVE, 3, 0, band);
        var index = new PointMembershipIndex(List.of(entry), 1);
        var detail = new Detail();
        index.collect(19, 12, detail);
        assertEquals(1, detail.count());
        assertEquals(1, detail.fraction(0));
        assertEquals(0, detail.edge(0));
        index.collect(22, 8, detail);
        assertEquals(0, detail.count());
    }

    @Test void countsIncludeNegativeCellsAndSortingBeforeAdmission() {
        var entry = new Entry(Membership.BASIN, 1, 0, new Rectangle(-33, -1, 0, 0));
        var entries = List.of(entry);
        var facts = LandformFacts.of(List.of(), List.of(), entries);
        var index = new PointMembershipIndex(entries, 6);
        assertEquals(index.bytes(), FluvialReader.actualPointIndexBytes(1, 6, 6, false));
        assertEquals(index.bytes(), FluvialReader.actualPointIndexBytes(facts, false));
        long building = FluvialReader.actualPointIndexBytes(facts, true);
        org.junit.jupiter.api.Assertions.assertTrue(building >= index.bytes() + index.keyBytes());
        org.junit.jupiter.api.Assertions.assertTrue(FluvialReader.aprioriPointIndexBytes(true) >= building);
        assertEquals(0, FluvialReader.actualPointIndexBytes(LandformFacts.EMPTY, false));
        assertThrows(IllegalArgumentException.class, () -> FluvialReader.actualPointIndexBytes(2, 4, 3, true));
        var huge = LandformFacts.of(List.of(), List.of(), List.of(new Entry(Membership.BASIN, 1, 0,
            new Rectangle(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE))));
        assertEquals(PointMembershipIndex.sortBytes(1), FluvialReader.actualPointIndexBytes(huge, true));
        assertThrows(IllegalArgumentException.class, () -> FluvialReader.actualPointIndexBytes(huge, false));
    }

    @Test void sortedPiecesKeepFirstEqualMarginAcrossNegativeCells() {
        var a = new Entry(Membership.ACTIVE, 3, 0, new Band(-34, -1, -30, -1, 2, 2));
        var b = new Entry(Membership.ACTIVE, 3, 1, new Band(-30, -1, -34, -1, 2, 2));
        var c = new Entry(Membership.LAKE, 1, 0, new Rectangle(-33, -1, 0, 0));
        var entries = List.of(c, b, a);
        var index = new PointMembershipIndex(entries, 14);
        var detail = new Detail();
        index.collect(-33, -1, detail);
        assertEquals(2, detail.count());
        assertEquals(Membership.ACTIVE, detail.kind(0));
        assertEquals(3, detail.id(0));
        assertEquals(Double.doubleToRawLongBits(0.25), Double.doubleToRawLongBits(detail.fraction(0)));
        assertEquals(-2.0, detail.edge(0));
        assertEquals(Membership.LAKE, detail.kind(1));
        assertEquals(AdaptiveLeaves.arrayBytes(14 * 8), index.keyBytes());
        assertEquals(48 + AdaptiveLeaves.arrayBytes(24) + AdaptiveLeaves.arrayBytes(48)
            + AdaptiveLeaves.arrayBytes(28) + AdaptiveLeaves.arrayBytes(56), index.bytes());
        assertThrows(IllegalArgumentException.class, () -> new PointMembershipIndex(entries, 13));
        assertThrows(IllegalArgumentException.class, () -> new PointMembershipIndex(List.of(b, a, a), 20));
    }
}
