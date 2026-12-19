package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.*;

class PublicationLookupTest {
    @Test void cachedMeasurementsResolveCollisionsByFullCoordinateAndKeepWaterBits() {
        var cache = new ExactProfileAssembly.MeasuredColumns();
        var sample = new BlockSample();
        var probe = new PublicationSurvey.Probe();
        assertFalse(cache.get(Integer.MIN_VALUE, 0, sample, probe));
        sample.geometryParameter = 0.875;
        sample.geometrySegment = 41;
        sample.water = -0.0;
        sample.stream = 31;
        sample.lake = 4;
        sample.height = 303;
        sample.landform = BlockSample.CHANNEL;
        probe.pending = 298.25;
        cache.save(-1, -2, sample, probe);
        probe.pending = Double.NaN;
        var out = new BlockSample();
        assertTrue(cache.get(-1, -2, out, probe));
        assertEquals(298.25, probe.pending);
        assertTrue(out.owned);
        assertEquals(sample.height, out.height);
        assertEquals(-0.0, out.water);
        assertEquals(sample.geometryParameter, out.geometryParameter);
        assertEquals(sample.geometrySegment, out.geometrySegment);
        assertEquals(sample.stream, out.stream);
        assertEquals(sample.lake, out.lake);
        assertEquals(sample.landform, out.landform);
        cache.save(63, -2, sample, probe);
        assertFalse(cache.get(-1, -2, out, probe));
    }

    private static BlockFacts.Column dry(int x) {
        return new BlockFacts.Column(x, -2, 10, NO_Y, WetKind.DRY, Material.BASE, 0, NO_KEY, false, NO_KEY, null, List.of());
    }

    @Test void orderedGapsRemainValidAcrossReverseLookupsAndReaderChanges() {
        var scratch = new BlockSample();
        var a = BlockFacts.of(List.of(dry(-2), dry(1), dry(2)));
        var b = BlockFacts.of(List.of(dry(0), dry(4)));
        assertNull(a.column(-3, -2, scratch));
        assertSame(a.column(-2, -2, scratch), a.column(-2, -2));
        assertNull(a.column(-1, -2, scratch));
        assertEquals(dry(0), b.column(0, -2, scratch));
        assertNull(a.column(0, -2, scratch));
        assertEquals(dry(1), a.column(1, -2, scratch));
        assertEquals(dry(2), a.column(2, -2, scratch));
        assertNull(a.column(3, -2, scratch));
        assertEquals(dry(4), b.column(4, -2, scratch));
        assertNull(BlockFacts.EMPTY.column(4, -2, scratch));
        assertEquals(dry(-2), a.column(-2, -2, scratch));
    }
}
