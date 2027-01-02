package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** What rock does in brooks, crests and falls: one form where the water asks for it, and most places without any. */
class FallFormsTest {
    private static StoredForm river(GateFixtures.Drawn line) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, line);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        form.header.read.riffleFronts = form.header.read.softWaters = form.header.read.waterfalls = true;
        return form;
    }

    @Test void aBrookHasNoStoneInItsBends() {
        for (double fall : new double[]{0, 15}) {
            try (var r = new FluvialReader(river(new GateFixtures.Drawn().at(100, 400, 150.4, 4).to(400, 400, 150.4 - fall, 4, 4)))) {
                var out = new BlockSample();
                int stones = 0;
                for (int x = 120; x < 380; x++) {
                    for (int z = 397; z <= 403; z++) {
                        r.sampleForPlacement(x, z, 170, out);
                        if (out.waterSegment < 0 && ColumnClass.place(out.columnClass) == ColumnClass.PLACE_RIFFLE) stones++;
                    }
                }
                assertEquals(0, stones, "dry stones in 260 blocks of a brook that falls " + fall);
            }
        }
    }

    // Lanes at which the lip of a crest has worn back by a block and more, as runs {first, last}.
    private static List<int[]> notches(double width, int drop, int phase, double deep) {
        var form = river(new GateFixtures.Drawn().at(100, 400, 100, width).at(140, 400, 100, width)
            .at(140.6, 400, 100 - drop, width).at(220, 400, 100 - drop, width));
        var v = form.vectors;
        RiverSill.lay(v, 0, v.table.start[1] - 1, 120, 1, 40, drop);
        Arrays.fill(v.table.phase, (byte) phase);
        // The crest is row ten. The row above it holds the deep line of the pool.
        Arrays.fill(v.table.deepAt, 0, 10, (byte) Math.round(127 * deep));
        var found = new ArrayList<int[]>();
        try (var r = new FluvialReader(form)) {
            assertTrue(RiverSill.crest(r.v.table, 10));
            var p = new BlockSample();
            int half = (int) (width / 2);
            int[] run = null;
            for (int d = -half; d <= half; d++) {
                int lip = 0;
                for (int x = 100; x <= 141 && lip == 0; x++) {
                    p.waterSegment = x < 140 ? 0 : 1;
                    p.waterParameter = x < 140 ? (x - 100) / 40.0 : 0;
                    RiverSill.move(r, 0, (x - 100) * .25, d, p);
                    if (r.effectiveLevel(p.waterSegment, p.waterParameter) < 100) lip = x;
                }
                if (lip != 0 && lip < 140) {
                    if (run == null) found.add(run = new int[]{d, d});
                    run[1] = d;
                } else run = null;
            }
        }
        return found;
    }

    @Test void aLowCrestWearsBackOnceUnderItsDeepWater() {
        var seen = new ArrayList<String>();
        int combs = 0, off = 0, crests = 0;
        for (double[] kind : new double[][]{{10, 3}, {14, 2}, {20, 3}, {23, 4}, {30, 2}, {44, 2}}) {
            for (int n = 0; n < 6; n++) {
                double deep = n % 2 == 0 ? .5 : -.5;
                var runs = notches(kind[0], (int) kind[1], 41 * n, deep);
                crests++;
                if (runs.size() != 1) combs++;
                else if ((runs.get(0)[0] + runs.get(0)[1]) * deep < 0) off++;
                if (runs.size() != 1 && seen.size() < 8) seen.add(String.format(Locale.ROOT, "%.0f wide: %d", kind[0], runs.size()));
            }
        }
        assertEquals(0, combs, "of " + crests + " crests without exactly one notch, such as " + seen);
        assertEquals(0, off, "notches away from the deep water");
    }

    private static double spread(List<Double> at) {
        double mean = at.stream().mapToDouble(d -> d).average().orElse(0), sum = 0;
        for (double d : at) sum += (d - mean) * (d - mean);
        return Math.sqrt(sum / Math.max(1, at.size()));
    }

    @Test void theRibsOfAWideFallStandOneBothOrNone() {
        int[] kinds = new int[4];
        var places = List.of(new ArrayList<Double>(), new ArrayList<Double>());
        for (int key = 0; key < 400; key++) {
            double[] sum = new double[2];
            int[] blocks = new int[2];
            for (int x = -19; x <= 19; x++) {
                for (int z = -12; z <= 6; z++) {
                    if (!RiffleFront.exposed(FallLip.ledge(key, 20, .3, x, z))) continue;
                    int side = x < 0 ? 0 : 1;
                    sum[side] += Math.abs(x);
                    blocks[side]++;
                }
            }
            kinds[(blocks[0] > 0 ? 1 : 0) + (blocks[1] > 0 ? 2 : 0)]++;
            for (int side = 0; side < 2; side++) if (blocks[side] > 0) places.get(side).add(sum[side] / blocks[side]);
        }
        String seen = "none, left, right, both: " + Arrays.toString(kinds) + ", places spread by "
            + String.format(Locale.ROOT, "%.1f and %.1f blocks", spread(places.get(0)), spread(places.get(1)));
        for (int n : kinds) assertTrue(n >= 40 && n <= 200, seen);
        assertTrue(spread(places.get(0)) > 1 && spread(places.get(1)) > 1, seen);
    }

    @Test void theRubbleBelowATallFlightHasNoFixedPlan() {
        int[] parts = new int[8];
        var stations = List.of(new ArrayList<Double>(), new ArrayList<Double>());
        for (int key = 0; key < 400; key++) {
            boolean rib = false;
            double[] sum = new double[2];
            int[] blocks = new int[2];
            for (int across = -7; across <= 7; across++) {
                for (int run = -4; run <= 16; run++) {
                    if (!RiffleFront.exposed(FallLanding.apron(key, 8, across, run))) continue;
                    if (run <= 0) rib = true;
                    else {
                        int side = across < 0 ? 0 : 1;
                        sum[side] += run;
                        blocks[side]++;
                    }
                }
            }
            parts[(rib ? 1 : 0) + (blocks[0] > 0 ? 2 : 0) + (blocks[1] > 0 ? 4 : 0)]++;
            for (int side = 0; side < 2; side++) if (blocks[side] > 0) stations.get(side).add(sum[side] / blocks[side]);
        }
        String seen = "by rib (1), left (2) and right rubble (4): " + Arrays.toString(parts) + ", stations spread by "
            + String.format(Locale.ROOT, "%.1f and %.1f blocks", spread(stations.get(0)), spread(stations.get(1)));
        assertTrue(Arrays.stream(parts).max().getAsInt() < 160, seen);
        assertTrue(Arrays.stream(parts).filter(n -> n >= 12).count() >= 6, seen);
        assertTrue(spread(stations.get(0)) > 1.8 && spread(stations.get(1)) > 1.8, seen);
    }
}
