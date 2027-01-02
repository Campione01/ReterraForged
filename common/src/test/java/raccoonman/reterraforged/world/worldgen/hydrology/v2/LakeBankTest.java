package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeOutlineTest.*;

class LakeBankTest {
    @Test void aBrookNeedsTheBankOnlyAboveBothTheLipAndTheOneToOneApproach() {
        var form = land((i, j) -> j < SHORE, 2, 4, 0, 0);
        form.header.read.forProducer(StoredForm.ICE_SHORE_PRODUCER);
        try (var r = new FluvialReader(form)) {
            var sample = new BlockSample();
            int lip = 0, approach = 0;
            for (int z = 566; z < 600; z++) {
                var line = LakeOutline.line(r, null, 520, z, sample);
                if (line == null) continue;
                double threshold = line.level + Math.max(3, line.out);
                assertFalse(FilterMark.lakeBank(r, 520, z, Math.nextDown(threshold), sample));
                assertTrue(FilterMark.lakeBank(r, 520, z, Math.nextUp(threshold), sample));
                if (line.out <= 3) {
                    assertFalse(FilterMark.lakeBank(r, 520, z, threshold, sample));
                    lip++;
                } else approach++;
            }
            assertTrue(lip > 0 && approach > 0);
            assertFalse(FilterMark.lakeBank(r, 520, 900, LEVEL + 100, sample));
        }
    }

    @Test void aDeepBasinDoesNotMakeThePlateauAboveItACrag() {
        var form = land((i, j) -> j < SHORE, 32, 23, 0, 0);
        form.header.read.forProducer(StoredForm.ICE_SHORE_PRODUCER);
        try (var reader = new FluvialReader(form)) {
            var point = new BlockSample();
            int banks = 0;
            for (int x = 460; x < 524; x++) {
                boolean wet = false;
                for (int z = 540; z < 585; z++) {
                    reader.sampleForPlacement(x, z, LEVEL + 23, point);
                    if (wet && !Double.isFinite(point.water)) {
                        assertTrue(point.height >= LEVEL + 1 && point.height < LEVEL + 6);
                        banks++;
                    }
                    wet = Double.isFinite(point.water);
                }
            }
            assertEquals(64, banks);
        }
    }

    @Test void aHeldShoreCutsTheHillWhereTheLakeActuallyStops() {
        var river = new GateFixtures.Drawn().at(800, 700, LEVEL + 1, 8).to(800, 540, LEVEL, 8, 10);
        var before = land((i, j) -> j < SHORE, 2, 6, 0, 0, river);
        var after = land((i, j) -> j < SHORE, 2, 6, 0, 0, river);
        after.header.read.forProducer(StoredForm.ICE_SHORE_PRODUCER);
        try (var old = new FluvialReader(before); var next = new FluvialReader(after)) {
            var a = new BlockSample();
            var b = new BlockSample();
            int banks = 0;
            for (int x = 773; x < 780; x++) {
                boolean wet = false;
                for (int z = 535; z <= 615; z++) {
                    old.sampleForPlacement(x, z, LEVEL + 27, a);
                    next.sampleForPlacement(x, z, LEVEL + 27, b);
                    assertEquals(a.water, b.water);
                    if (Double.isFinite(a.water)) assertEquals(a.bed, b.bed);
                    else if (wet) {
                        assertFalse(FilterMark.lakeBank(old, x, z, LEVEL + 27, a));
                        assertTrue(FilterMark.lakeBank(next, x, z, LEVEL + 27, b));
                        assertTrue(a.height >= LEVEL + 18);
                        assertTrue(b.height >= LEVEL + 1 && b.height < LEVEL + 6);
                        assertTrue(b.sideCut > 8.25);
                        var fresh = new BlockSample();
                        next.sampleForPlacement(x, z, LEVEL + 27, fresh);
                        assertEquals(fresh.height, b.height);
                        banks++;
                    }
                    wet = Double.isFinite(a.water);
                }
            }
            assertEquals(7, banks);
        }
    }

    @Test void theProfileCannotCutAOneToOneApproach() {
        var form = land((i, j) -> j < SHORE, 2, 4, 0, 0);
        form.header.read.forProducer(StoredForm.ICE_SHORE_PRODUCER);
        try (var r = new FluvialReader(form)) {
            var sample = new BlockSample();
            int checked = 0;
            for (int z = 570; z < 608; z++) {
                var line = LakeOutline.at(r, null, 520, z, null, sample);
                if (line == null || line.out < 4) continue;
                double height = LEVEL + line.out;
                r.sampleForPlacement(520, z, height, sample);
                assertEquals(height, sample.height, 1e-10);
                checked++;
            }
            assertTrue(checked > 10);
        }
    }
}
