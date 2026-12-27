package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.function.LongConsumer;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.Drawn;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverCourses.River;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.X;

/** The ordinary network fitted to this solve's banks, levels and holds. Its stations, including
 * certified approaches, are the zero-displacement positions of the motion pass. */
record CourseBasis(List<River> rivers, int[][] stations, int[] certified, long bytes, int smoothing, int swing) {
    static CourseBasis fit(List<River> source, CourseRules rules, CourseLine.Ground ground,
                           CourseJoins.Certificate certificate, RowParallel workers, LongConsumer scratch, SolveControl control) {
        int count = source.size();
        long directory = AdaptiveLeaves.arrayBytes(256L * count);
        scratch.accept(directory);
        var inputs = new ArrayList<River>(count);
        for (var r : source) {
            // The ordinary drawing includes a mouth's continuation into open water. Motion ends at the shore.
            int last = r.receiver() < 0 ? r.rows()[X].length - 1 : r.mouth();
            inputs.add(new River(r.rows(), last, r.held(), r.seed(), r.receiver(), r.join(), r.ordinaryTail(), r.open(), r.nodes()));
        }
        var fitted = new Drawn[count];
        // A certified tail keeps its contact if motion fails. Settle competing pins in geographic order here too.
        var ordinary = RiverCourses.drawPass(inputs, fitted, rules.withoutMotion(), ground, certificate,
            workers, size -> { if (size != 0) scratch.accept(directory + size); }, control, true).joins();
        var rivers = new ArrayList<River>(count);
        int[][] stations = new int[count][];
        int[] certified = new int[count];
        long bytes = directory;
        int smoothing = 0, swing = 0;
        for (int k = 0; k < count; k++) {
            if (fitted[k] != null) {
                smoothing += fitted[k].census().smoothingWithdrawn;
                swing += fitted[k].census().swingWithdrawn;
            }
            var old = source.get(k);
            var rows = ordinary.rows(k);
            int[] index = stations[k] = ordinary.index(k);
            int mouth = index[old.mouth()];
            var fixed = new BitSet(rows[X].length);
            for (int i = old.held().nextSetBit(0); i >= 0; i = old.held().nextSetBit(i + 1)) {
                int a = i > 0 && old.held().get(i - 1) ? index[i - 1] : index[i];
                fixed.set(a, index[i] + 1);
            }
            int pin = ordinary.join(k), bend = certified[k] = ordinary.bend(k);
            // A donor above an unresolved open mouth has not yet been tried. Its node still
            // names a station on the receiver, and the motion pass must settle it there.
            if (pin < 0 && old.receiver() >= 0) pin = ordinary.index(old.receiver())[old.join()];
            int tail = old.tail() < 0 ? -1 : index[old.tail()];
            if (bend >= 0) tail = Math.min(tail, bend);
            rivers.add(new River(rows, mouth, fixed, old.seed(), old.receiver(), pin, tail, old.open() && bend < 0, old.nodes(),
                tail, old.kinds()));
            bytes += rows.length * AdaptiveLeaves.arrayBytes(8L * rows[X].length)
                + AdaptiveLeaves.arrayBytes(8L * Math.ceilDiv(rows[X].length, 64)) + 3 * AdaptiveLeaves.arrayBytes(4L * index.length);
        }
        return new CourseBasis(rivers, stations, certified, bytes, smoothing, swing);
    }

    void restoreIndices(CourseJoins joined, Drawn[] drawn) {
        if (RiverCourses.METRICS) joined.rounding += " basisWithdrawn=" + smoothing + "/" + swing;
        for (int k = 0; k < stations.length; k++) {
            joined.originalIndices(k, stations[k], certified[k]);
            var line = drawn[k];
            if (line == null) continue;
            if (line.census().firstRefusal != null) {
                limits(k, rivers.get(k).rows(), line.census().firstRefusal);
                line.census().firstRefusal = null;
            }
            drawn[k] = new Drawn(line.rows(), compose(stations[k], line.index()), line.census(), line.trace());
        }
    }

    /** First refusal of further smoothing, in runs on the ordinary course, reported in river order. */
    private static void limits(int river, double[][] line, byte[] reason) {
        var names = CourseLine.Refusal.values();
        var out = new StringBuilder();
        for (int i = 0; i < reason.length;) {
            int first = i++;
            while (i < reason.length && reason[first] == reason[i]) i++;
            if (reason[first] == 0) continue;
            int mid = (first + i - 1) >>> 1;
            out.append(' ').append(names[reason[first] - 1]).append('=').append(i - first).append('@')
                .append(Math.round(line[X][mid])).append(',').append(Math.round(line[CourseLine.Z][mid]));
        }
        if (!out.isEmpty()) System.err.println("RTF_COURSE_LIMITS river=" + river + out);
    }

    static int[] compose(int[] original, int[] moved) {
        int[] result = new int[original.length];
        for (int i = 0; i < result.length; i++) result[i] = moved[original[i]];
        return result;
    }
}
