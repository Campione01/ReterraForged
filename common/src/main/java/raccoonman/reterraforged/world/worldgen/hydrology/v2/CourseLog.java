package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Per-river counts merged in network order. Each side accounts for half the length of a station. */
final class CourseLog {
    private static final boolean MEASURE = Boolean.getBoolean("rtf.fluvial.memoryMetrics");
    private final BitSet broad = MEASURE ? new BitSet() : null;
    private final BitSet broadCuts = MEASURE ? new BitSet() : null;
    private double broadPath, broadChord;
    private int broadPools;
    private int broadTrials, broadAccepted;
    private double poolX, poolZ;
    private static final String[] LABEL = {"small", "medium", "large"};
    private static final String[] ENDS = {"floor", "height", "lakeOrSea", "terrace", "otherRiver", "join"};
    private static final class Counts {
        int windows, repeated, kept, returned, cutoffs;
        double length, retriedBlocks, keptBlocks, returnedBlocks, confined;
        final double[] room = new double[ENDS.length];
        final Map<String, Integer> reasons = new TreeMap<>();
        final Map<String, Double> blocks = new TreeMap<>();
    }

    private final Counts[] classes = {new Counts(), new Counts(), new Counts()};

    private Counts at(double w) { return classes[w < 8 ? 0 : w < 24 ? 1 : 2]; }

    static byte end(CourseLine.Refusal refusal, boolean join) {
        if (refusal == null) return (byte) (join ? 5 : 0);
        return switch (refusal) {
            case HIGH_BANK, LOW_BANK -> 1;
            case LAKE, UNOWNED, OUTSIDE_LAND -> 2;
            case TERRACE -> 3;
            case OTHER_RIVER -> 4;
            case TIGHT_BEND -> 0;
        };
    }

    void room(double width, double length, byte end) {
        at(width).room[end] += 0.5 * length;
    }

    void window(double width, double length) {
        Counts c = at(width);
        c.windows++;
        c.length += length;
    }

    void cutoff(Planform.Cutoff cut, CourseLand land) {
        at(cut.width).cutoffs++;
        if (broadCuts == null || cut.width < 24 || cut.drop > 0.01 * cut.bypassed) return;
        int q = (int) Math.round(cut.loopT[cut.loopT.length / 2]);
        if (land.left[q] + land.right[q] >= 7 * land.width(q)) {
            broadCuts.set(cut.index);
            broadAccepted++;
        }
    }

    void trial(Planform.Cutoff cut, CourseLand land) {
        if (!MEASURE || cut.width < 24 || cut.drop > 0.01 * cut.bypassed) return;
        int q = (int) Math.round(cut.loopT[cut.loopT.length / 2]);
        if (land.left[q] + land.right[q] >= 7 * land.width(q)) broadTrials++;
    }

    void floor(int i, CourseLand land, int q) {
        if (broad != null && land.width(q) >= 24 && land.left[q] + land.right[q] >= 7 * land.width(q)) broad.set(i);
    }

    /** Large rivers on floors seven widths across. Keep the same 256-block intervals as the island report. */
    void wide(CourseLog river, double[][] rows, double[] arc, int mouth) {
        if (river.broad == null || river.broad.isEmpty()) return;
        for (double from = 0; from < arc[mouth]; from += 256) {
            double to = Math.min(from + 256, arc[mouth]);
            if (!river.broad.get(ChannelNetwork.atOrBefore(arc, (from + to) * 0.5))) continue;
            double fall = ChannelNetwork.valueAt(rows[2], arc, from) - ChannelNetwork.valueAt(rows[2], arc, to);
            if (fall > 0.01 * (to - from)) continue;
            double dx = ChannelNetwork.valueAt(rows[0], arc, to) - ChannelNetwork.valueAt(rows[0], arc, from);
            double dz = ChannelNetwork.valueAt(rows[1], arc, to) - ChannelNetwork.valueAt(rows[1], arc, from);
            broadPath += to - from;
            broadChord += Math.sqrt(dx * dx + dz * dz);
        }
    }

    void pools(ChannelNetwork net, CourseLine.Drawn[] drawn) {
        var counted = new HashSet<Long>();
        for (var lake : net.relicts) {
            if (lake.kind != Planform.OXBOW || !counted.add(((long) lake.stream << 32) | lake.cutoff)) continue;
            if (drawn[lake.stream].trace().log().broadCuts.get(lake.cutoff)) {
                broadPools++;
                poolX = lake.x[lake.x.length / 2];
                poolZ = lake.z[lake.z.length / 2];
            }
        }
    }

    void confined(double width, double blocks) { at(width).confined += blocks; }

    void refused(double width, double length, String reason, boolean retry, boolean split) {
        Counts c = at(width);
        String key = (retry ? "retry." : split ? "kept." : "returned.") + reason;
        c.reasons.merge(key, 1, Integer::sum);
        c.blocks.merge(key, length, Double::sum);
        if (retry) {
            c.repeated++;
            c.retriedBlocks += length;
        } else if (split) {
            c.kept++;
            c.keptBlocks += length;
        } else {
            c.returned++;
            c.returnedBlocks += length;
        }
    }

    void add(CourseLog other) {
        broadTrials += other.broadTrials;
        broadAccepted += other.broadAccepted;
        for (int i = 0; i < classes.length; i++) {
            Counts a = classes[i], b = other.classes[i];
            a.windows += b.windows;
            a.length += b.length;
            a.repeated += b.repeated;
            a.retriedBlocks += b.retriedBlocks;
            a.kept += b.kept;
            a.keptBlocks += b.keptBlocks;
            a.returned += b.returned;
            a.returnedBlocks += b.returnedBlocks;
            a.cutoffs += b.cutoffs;
            a.confined += b.confined;
            for (int j = 0; j < ENDS.length; j++) a.room[j] += b.room[j];
            b.reasons.forEach((k, v) -> a.reasons.merge(k, v, Integer::sum));
            b.blocks.forEach((k, v) -> a.blocks.merge(k, v, Double::sum));
        }
    }

    String summary() {
        var out = new StringBuilder();
        for (int i = 0; i < classes.length; i++) {
            Counts c = classes[i];
            double percent = c.length > 0 ? 100 * (c.keptBlocks + c.returnedBlocks) / c.length : 0;
            out.append(String.format(Locale.ROOT, " %s windows=%d/%d retry=%d/%d kept=%d/%d returned=%d/%d givenBack=%.2f%% cuts=%d",
                LABEL[i], c.windows, Math.round(c.length), c.repeated, Math.round(c.retriedBlocks), c.kept, Math.round(c.keptBlocks),
                c.returned, Math.round(c.returnedBlocks), percent, c.cutoffs));
            out.append(" highBankConfined=").append(Math.round(c.confined));
            c.reasons.forEach((k, v) -> out.append(' ').append(k).append('=').append(v).append('/').append(Math.round(c.blocks.get(k))));
            for (int j = 0; j < ENDS.length; j++) out.append(' ').append(ENDS[j]).append('=').append(Math.round(c.room[j]));
        }
        if (MEASURE) out.append(String.format(Locale.ROOT, " broadMetres=%.1f broadSinuosity=%.4f broadPools=%d",
            broadPath, broadPath / broadChord, broadPools));
        if (MEASURE) out.append(" broadTrialCuts=").append(broadTrials).append(" broadCuts=").append(broadAccepted);
        if (broadPools != 0) out.append(" pool=").append(Math.round(poolX)).append(',').append(Math.round(poolZ));
        return out.toString();
    }
}
