package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Membership;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Membership.*;

class CaptureLiteralTest {
    private static final TerraceDrainage.BlockBase BASE = new TerraceDrainage.BlockBase(0, 0, (x, z) -> 30);

    @Test
    void localRangesOverlapOnlyOnTheirArchivedSegmentsAfterReload() {
        var history = capture();
        var original = surface(history);
        var finished = CaptureTraceAssembly.finish(history, original, BASE, SolveControl.NONE);
        assertSame(original.tiles, finished.tiles);
        assertSame(original.vectors, finished.vectors);
        assertTrue(finished.landformFacts().entries().stream()
            .allMatch(e -> e.kind() == CAPTURE || e.kind() == FORMER_COURSE));

        var bytes = finished.adaptiveFacts().encode();
        var decoded = AdaptiveFacts.decode(bytes);
        var reader = new Round6Contracts.InspectionQuery(
            FluvialReader.fromStored(finished.header, finished.source(), finished.vectors, decoded), finished.source(), null);
        assertEquals(EnumSet.of(FORMER_COURSE, WIND_GAP, BEHEADED), at(reader, 20, 8));
        assertEquals(EnumSet.of(FORMER_COURSE, BEHEADED), at(reader, 28, 8));
        assertEquals(EnumSet.of(FORMER_COURSE), at(reader, 36, 8));
        assertTrue(at(reader, 20, 9).isEmpty());
        assertEquals(EnumSet.of(CAPTURE, CAPTURE_EVENT, ACCEPTED_PASS, ELBOW, FORMER_COURSE), at(reader, 8, 8));
        assertEquals(EnumSet.of(CAPTURE, ACCEPTED_PASS, ELBOW), at(reader, 8, 16));
        assertEquals(EnumSet.of(CAPTURE, ACCEPTED_PASS), at(reader, 16, 20));
        assertTrue(at(reader, 16, 28).isEmpty());
        assertArrayEquals(bytes, decoded.encode());
    }

    @Test
    void oneWetInteriorColumnDisqualifiesTheWholeGapWithoutChangingPlacement() {
        var history = capture();
        var water = new BlockFacts.Column(20, 8, 28, 29, WetKind.WETLAND, Round6Contracts.Material.BASE,
            0, Round6Contracts.NO_KEY, false, 0, null, List.of());
        var composed = surface(history).withBlockFacts(BlockFacts.of(List.of(water)));
        var finished = CaptureTraceAssembly.finish(history, composed, BASE, SolveControl.NONE);
        assertSame(composed.blockFacts(), finished.blockFacts());
        assertFalse(hasGap(finished));
        var decoded = AdaptiveFacts.decode(finished.adaptiveFacts().encode());
        var reader = new Round6Contracts.InspectionQuery(
            FluvialReader.fromStored(finished.header, finished.source(), finished.vectors, decoded), finished.source(), null);
        assertEquals(EnumSet.of(FORMER_COURSE, BEHEADED), at(reader, 18, 8));
        var sample = new BlockSample();
        new FluvialReader(finished).sample(20, 8, 30, sample);
        assertEquals(29.0, sample.water);
        assertEquals(28.0, sample.bed);
    }

    @Test
    void missingBaseCannotCertifyDryness() {
        var history = capture();
        var finished = CaptureTraceAssembly.finish(history, surface(history), null, SolveControl.NONE);
        assertFalse(hasGap(finished));
        assertEquals(EnumSet.of(FORMER_COURSE, BEHEADED), at(new Round6Contracts.InspectionQuery(finished, null), 20, 8));
    }

    private static boolean hasGap(StoredForm form) {
        return form.landformFacts().captures().getFirst().traces().stream()
            .anyMatch(t -> t.kind() == CaptureTraceCompiler.Kind.WIND_GAP);
    }

    private static EnumSet<Membership> at(Round6Contracts.InspectionQuery reader, int x, int z) {
        var point = new Round6Contracts.PointFacts();
        reader.sample(x, z, 30, point);
        assertTrue(point.owned);
        var kinds = EnumSet.noneOf(Membership.class);
        for (int i = 0; i < point.count(); i++) {
            assertEquals(0L, point.id(i));
            assertTrue(kinds.add(point.kind(i)));
        }
        return kinds;
    }

    private static EpochEventHistory capture() {
        var history = new EpochEventHistory(1);
        history.begin(new Round6Contracts.EpochKey("capture-test", 15, 1));
        var former = path(8, 8, 16, 8, 24, 8, 32, 8, 40, 8);
        var current = path(8, 8, 8, 16, 16, 16, 16, 24, 16, 32);
        var routes = new CaptureEvidence.Result(1, 2, former, current, 64, 64, 256, 256, 64, 64, 26, 25);
        assertTrue(history.stageCapture(new CaptureTerrainTrial.Receipt(0, routes, List.of(), 0, 0, 3)));
        history.publish();
        return history;
    }

    private static Round6Contracts.Span path(int... xz) {
        return new Round6Contracts.Span() {
            public int size() { return xz.length / 2; }
            public double x(int i) { return xz[2 * i]; }
            public double z(int i) { return xz[2 * i + 1]; }
            public double ground(int i) { return 30 - i; }
            public double water(int i) { return Double.NaN; }
        };
    }

    private static StoredForm surface(EpochEventHistory history) {
        int size = StoredForm.EDGE * StoredForm.EDGE;
        byte[] flags = new byte[size];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        short[] heights = new short[size];
        Arrays.fill(heights, (short) (30 / StoredForm.Z_QUANTUM));
        var tile = new StoredForm.Tile(0, 0, new short[size], heights, flags, null);
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 1, 64, 64, 0, new ReadParameters());
        var f = new float[0];
        var i = new int[0];
        var empty = ChannelVectors.of(new int[]{0}, f, f, f, f, f, i, i, new byte[0], f, i, 0, 0, 1, 1, new int[2], i);
        return new StoredForm(header, new StoredForm.Tile[]{tile}, empty).withEpochHistory(history.stored());
    }
}
