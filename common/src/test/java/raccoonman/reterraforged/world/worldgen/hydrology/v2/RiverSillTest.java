package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RiverSillTest {
    @Test void narrowingAcrossAToothBoundaryKeepsEveryOffsetInDownstreamOrder() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var out = new BlockSample();
        for (int width : new int[]{20, 14}) {
            double narrow = width - 0.02;
            var line = new GateFixtures.Drawn().at(100, 400, 100, width)
                .at(138, 400, 100, width).at(139, 400, 100, narrow)
                .at(140, 400, 100, narrow).at(140.6, 400, 97.9, narrow)
                .at(180, 400, 97.9, narrow);
            var v = GateFixtures.drawnVectors(flat, line);
            var table = RiverTable.neutral(v, 1);
            table.types.type()[0] = RiverTypes.STEP_POOL;
            Arrays.fill(table.reach, (byte) ColumnClass.PLACE_BED);
            // Row ten has an even seed at width 20. The seven-block boundary
            // changes the tooth count for an odd seed.
            table.phase[40 / RiverTable.ROW_BLOCKS] = (byte) (width == 20 ? 0 : 1);
            var form = RiverSteps.finish(new StoredForm(flat.header, flat.tiles, v).withRiverTable(table));
            try (var r = new FluvialReader(form)) {
                boolean advanced = false;
                for (int offset = -width / 2; offset <= width / 2; offset++) {
                    double previous = -1, water = 100, shift = 0;
                    for (int s = 0; s <= 80; s++) {
                        r.sampleForPlacement(100 + s, 400 + offset, 150, out);
                        String where = "width " + width + " offset " + offset + " station " + s;
                        if (Math.abs(offset) == width / 2) {
                            assertTrue(Double.isNaN(out.water), where);
                            continue;
                        }
                        assertTrue(Double.isFinite(out.water), where);
                        int q = out.waterSegment;
                        assertTrue(q >= 0, where);
                        double at = r.arcAt[q] + out.waterParameter * (r.arcAt[q + 1] - r.arcAt[q]);
                        assertTrue(at >= previous, where);
                        assertTrue(out.water <= water, where);
                        if (s == 38) {
                            shift = at - s;
                            assertTrue(shift >= 0 && shift <= 2, where);
                            advanced |= shift > 1;
                        }
                        if (s == 39) assertEquals(shift, at - s, 1e-9, where);
                        if (s == 80) assertEquals(97.9f, out.water, where);
                        previous = at;
                        water = out.water;
                    }
                }
                assertTrue(advanced, "No notch at width " + width);
            }
        }
    }
}
