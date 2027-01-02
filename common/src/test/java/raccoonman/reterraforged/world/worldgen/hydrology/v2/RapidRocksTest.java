package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.zip.CRC32;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Where the reader puts stones into a river: in steep or walled rock, by the place, and nowhere else. */
class RapidRocksTest {
    static final int HEAD = 170, LENGTH = 2 * HEAD;

    // A straight river through (500, 500) that drops by one block at each lip, given in blocks from its head.
    static StoredForm river(int producer, int kind, double width, double angle, int phase, double... lips) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        double dx = Math.cos(angle), dz = Math.sin(angle), x = 500 - HEAD * dx, z = 500 - HEAD * dz;
        double level = 100.25;
        var line = new GateFixtures.Drawn().at(x, z, level, width);
        for (double lip : lips) {
            line.at(x + (lip - .5) * dx, z + (lip - .5) * dz, level, width);
            level = Math.floor(level) - .25;
            line.at(x + (lip + .5) * dx, z + (lip + .5) * dz, level, width);
        }
        line.at(x + LENGTH * dx, z + LENGTH * dz, level, width);
        var v = GateFixtures.drawnVectors(flat, line);
        var rows = RiverTable.neutral(v, 1);
        Arrays.fill(rows.phase, (byte) phase);
        rows.types.type()[0] = (byte) kind;
        if (RapidRocks.rock(rows, 0)) Arrays.fill(rows.grain, (byte) ColumnClass.GRAIN_ROCK);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
        var read = form.header.read;
        read.riffleFronts = read.softWaters = read.waterfalls = true;
        read.forProducer(producer);
        return form;
    }

    // One block down every 1 / slope blocks, never quite evenly.
    private static double[] stairs(double slope, int seed) {
        var lips = new ArrayList<Double>();
        double at = 12 + 9 * ValueNoise.corner(seed, 0, 1);
        for (int i = 0; at < LENGTH - 12; i++) {
            lips.add(at);
            at += (.7 + .6 * ValueNoise.corner(seed, i, 2)) / slope;
        }
        return lips.stream().mapToDouble(d -> d).toArray();
    }

    /** {along the river, across it, blocks} of every stone that stands in the water. */
    private static List<double[]> stones(StoredForm form, double width, double angle) {
        var left = new HashSet<Long>();
        double dx = Math.cos(angle), dz = Math.sin(angle);
        int reach = HEAD + 20;
        try (var r = new FluvialReader(form)) {
            var out = new BlockSample();
            for (int z = 500 - reach; z <= 500 + reach; z++) {
                for (int x = 500 - reach; x <= 500 + reach; x++) {
                    if (Math.abs((z - 500) * dx - (x - 500) * dz) > width * .5 + 8) continue;
                    r.sampleForPlacement(x, z, 120, out);
                    if (!Double.isFinite(out.water) && out.waterSegment < 0
                        && ColumnClass.place(out.columnClass) == ColumnClass.PLACE_RIFFLE) left.add(BlockWindow.key(x, z));
                }
            }
        }
        var found = new ArrayList<double[]>();
        var pending = new ArrayDeque<Long>();
        while (!left.isEmpty()) {
            long start = left.iterator().next();
            left.remove(start);
            pending.add(start);
            double along = 0, across = 0;
            int size = 0;
            while (!pending.isEmpty()) {
                long at = pending.remove();
                int x = BlockWindow.x(at), z = BlockWindow.z(at);
                along += HEAD + (x - 500) * dx + (z - 500) * dz;
                across += (z - 500) * dx - (x - 500) * dz;
                size++;
                for (int i = 0; i < 9; i++) {
                    long next = BlockWindow.key(x + i % 3 - 1, z + i / 3 - 1);
                    if (left.remove(next)) pending.add(next);
                }
            }
            found.add(new double[]{along / size, across / size, size});
        }
        found.sort((a, b) -> Double.compare(a[0], b[0]));
        return found;
    }

    @Test void aShortGorgeCannotDropRubbleOnTheLevelGravelBeyondItsWalls() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(32, 500, 100, 24).at(992, 500, 100, 24));
        // A level river through a succession of short rock cuts. Each draw starts
        // in rock but a patch can extend well into the gravel on either side.
        int[] starts = new int[31];
        byte[] types = new byte[starts.length];
        Arrays.fill(types, (byte) RiverTypes.POOL_RIFFLE);
        for (int i = 1; i < starts.length; i += 2) {
            starts[i] = 8 * i;
            starts[i + 1] = starts[i] + 2;
            types[i] |= RiverTypes.GORGE;
        }
        int rows = RiverTable.rowStarts(v.start, v.x, v.z)[1];
        var table = RiverTable.of(v.start, v.x, v.z, RiverTable.neutralColumns(rows, 1), starts, types, new byte[types.length]);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
        var read = form.header.read.forProducer(StoredForm.CURRENT_PRODUCER);
        read.riffleFronts = read.softWaters = read.waterfalls = true;
        try (var reader = new FluvialReader(form)) {
            byte[] fronts = reader.fronts(0);
            for (int i = 0; i < rows; i++) {
                if (fronts[i] == StepFront.RUBBLE) assertTrue(RapidRocks.rock(table, i), "rubble on level gravel at row " + i);
            }
        }
    }

    @Test void aCalmRiverCarriesNoStoneAtAnyStep() {
        double[][] steps = {{170}, {150, 158}, {120, 127, 135, 142}, {60, 200, 290}};
        var bare = new ArrayList<String>();
        int rivers = 0, stony = 0;
        for (int kind : new int[]{RiverTypes.NONE, RiverTypes.MEANDERING, RiverTypes.POOL_RIFFLE, RiverTypes.BRAIDED, RiverTypes.MOUTH}) {
            for (double width : new double[]{10, 15, 22, 34, 50, 78}) {
                int n = rivers++;
                double angle = n % 3 == 0 ? 0 : .3 + .41 * n;
                int found = stones(river(StoredForm.WATERFALLS_PRODUCER, kind, width, angle, 37 * n, steps[n % steps.length]), width, angle).size();
                if (found > 0) stony++;
                if (found > 0 && bare.size() < 6) bare.add("type " + kind + ", " + width + " wide: " + found);
            }
        }
        assertEquals(0, stony, "of " + rivers + " calm rivers carry stones, such as " + bare);
    }

    private static final class Tally {
        final List<Double> gaps = new ArrayList<>(), sizes = new ArrayList<>();
        int lips, with, patches, left, bare, rivers;

        void add(double[] lips, List<double[]> stones) {
            rivers++;
            if (stones.isEmpty()) bare++;
            for (double lip : lips) {
                this.lips++;
                if (stones.stream().anyMatch(s -> s[0] > lip - 14 && s[0] < lip + 3)) with++;
            }
            double end = Double.NEGATIVE_INFINITY, before = Double.NaN;
            for (double[] stone : stones) {
                sizes.add(stone[2]);
                if (stone[1] < 0) left++;
                if (stone[0] - end > 9) {
                    patches++;
                    if (!Double.isNaN(before)) gaps.add(stone[0] - before);
                    before = stone[0];
                }
                end = stone[0];
            }
        }

        double each() { return rivers * (double) LENGTH / patches; }

        double spread() {
            double mean = gaps.stream().mapToDouble(d -> d).average().orElse(0), sum = 0;
            for (double gap : gaps) sum += (gap - mean) * (gap - mean);
            return Math.sqrt(sum / gaps.size()) / mean;
        }

        @Override public String toString() {
            return String.format(Locale.ROOT, "%d rivers, %d without a stone; stones at %d of %d steps; a patch every %.0f blocks, distances spread by %.2f"
                + " of their mean; %d stones of %s blocks, %d of them on the left", rivers, bare, with, lips, each(), spread(), sizes.size(),
                sizes.stream().map(Double::intValue).sorted().toList(), left);
        }
    }

    private static Tally tally(double slope, int... kinds) {
        var tally = new Tally();
        for (int n = 0; n < 32; n++) {
            double width = 12 + n % 7 * 3.5, angle = n % 3 == 0 ? 0 : .35 + .41 * n;
            double[] lips = stairs(slope, n);
            tally.add(lips, stones(river(StoredForm.WATERFALLS_PRODUCER, kinds[n % kinds.length], width, angle, 29 * n, lips), width, angle));
        }
        return tally;
    }

    @Test void rubbleInSteepRockIsSparseAndKeepsNoRhythm() {
        var steep = tally(.05, RiverTypes.STEP_POOL, RiverTypes.BEDROCK, RiverTypes.BEDROCK | RiverTypes.GORGE);
        var gentle = tally(.012, RiverTypes.BEDROCK, RiverTypes.POOL_RIFFLE | RiverTypes.GORGE);
        String seen = "\nsteep: " + steep + "\ngentle gorge: " + gentle;
        assertTrue(steep.with > .1 * steep.lips && steep.with < .6 * steep.lips, "share of the steps" + seen);
        assertTrue(steep.each() > 28 && steep.each() < 90, "distance of the patches" + seen);
        assertTrue(steep.spread() > .4, "even distances" + seen);
        assertTrue(steep.sizes.stream().filter(s -> s <= 5).count() > .5 * steep.sizes.size(), "most of them small" + seen);
        assertTrue(steep.sizes.stream().anyMatch(s -> s >= 14), "none of them large" + seen);
        assertTrue(steep.left > .3 * steep.sizes.size() && steep.left < .7 * steep.sizes.size(), "one side" + seen);
        assertTrue(gentle.patches > 0 && gentle.each() > 2 * steep.each(), "a gentle gorge holds as much as a rapid" + seen);
    }

    private static void take(CRC32 crc, BlockSample out) {
        for (long value : new long[]{Double.doubleToLongBits(out.height), Double.doubleToLongBits(out.water), out.columnClass, out.landform}) {
            for (int i = 0; i < 64; i += 8) crc.update((int) (value >>> i));
        }
    }

    // Any stride prime to the square visits each column once.
    static long read(FluvialReader r, int side, int stride, boolean fresh) {
        long sum = 0;
        var out = new BlockSample();
        int n = side * side;
        for (int k = 0, i = 0; k < n; k++, i = (i + stride) % n) {
            if (fresh) out = new BlockSample();
            r.sampleForPlacement(500 - side / 2 + i % side, 500 - side / 2 + i / side, 120, out);
            var crc = new CRC32();
            crc.update(i);
            crc.update(i >> 8);
            take(crc, out);
            sum += crc.getValue() * (2L * i + 1);
        }
        return sum;
    }

    @Test void rubbleSeenInAnyOrderIsTheSame() {
        try (var r = new FluvialReader(river(StoredForm.WATERFALLS_PRODUCER, RiverTypes.STEP_POOL, 30, .5, 77, stairs(.06, 5)))) {
            long rows = read(r, 97, 1, false);
            assertEquals(rows, read(r, 97, 98, false), "down the columns");
            assertEquals(rows, read(r, 97, 4001, false), "to and fro");
            assertEquals(rows, read(r, 97, 1, true), "each column by itself");
        }
    }
}
