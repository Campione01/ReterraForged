package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.LongConsumer;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;

/**
 * Gives every river of a finished network its natural course, in place of {@link UnboundSmoothing}. The sources, the mouths and
 * the committed corridors keep their place. Each river is a task of its own that reads stored lines only. Then
 * {@link CourseJoins} leads the tributaries into the finished courses of their receivers. A confluence that cannot move keeps its
 * place too. Nothing is written before the last one is done.
 */
final class RiverCourses {
    private static final boolean METRICS = Boolean.getBoolean("rtf.fluvial.memoryMetrics");

    /**
     * A river as the network left it.
     *
     * @param rows  rows as in {@link ChannelNetwork#profile}
     * @param mouth last vertex of the river, in the sea or the lake that it enters; vertices after it stay
     * @param held  vertices that keep their place
     * @param seed  makes the variation of this river its own
     * @param receiver number of the river it ends in, or -1
     * @param join  vertex of the receiver at which it ends, or -1
     * @param tail  vertex from which on it is led into the finished course of its receiver, not before the last held one, or -1
     *              where it keeps its end. Then the receiver must hold {@code join}.
     * @param open  whether its end is not certified as it is: without a bend it has no way into its receiver
     */
    record River(double[][] rows, int mouth, BitSet held, int seed, int receiver, int join, int tail, boolean open) {
        River(double[][] rows, int mouth, BitSet held, int seed, int receiver, int join) {
            this(rows, mouth, held, seed, receiver, join, -1, false);
        }
    }

    /** An open river without any legal bend, and how many were tried, by the reason against them. */
    record Lost(int river, Map<String, Integer> reasons) {}

    /**
     * The finished courses of a network.
     *
     * @param kept         rivers whose join had to keep its old place
     * @param refusedBends bends that were tried and refused, by {@link CourseJoins.Refusal}
     * @param lost         open rivers without a way into their receiver. If there are any, the courses are not final.
     */
    record Network(CourseJoins joins, BitSet kept, int[] refusedBends, List<Lost> lost) {}

    /** What became of a network: its rivers without a way into their receiver, or if there are none, what kept some of its old shape. */
    record Applied(List<Lost> lost, Map<String, Integer> refused) {}

    private RiverCourses() {}

    /**
     * Draws all courses on the workers and leads the tributaries into their receivers on the calling thread. A join that is refused
     * keeps its place from then on, and its two rivers are drawn again. An open river has no such place: it is lost if no bend is found
     * beside the final courses of the others.
     *
     * @param drawn   gets the courses before the joins. The entry of a river without any free vertex is null.
     * @param scratch told the bytes that the workers and the new rows need, before any of them exists, and 0 at the end
     */
    static Network draw(List<River> rivers, CourseLine.Drawn[] drawn, CourseRules rules, CourseLine.Ground ground,
                        CourseJoins.Certificate certificate, RowParallel workers, LongConsumer scratch, SolveControl control) {
        int most = Math.clamp(drawn.length, 1, workers.threads());
        scratch.accept(bytes(rivers, most));
        try {
            var kept = new BitSet();
            int[] refusedBends = new int[CourseJoins.Refusal.values().length];
            var affected = new BitSet();
            affected.set(0, drawn.length);
            List<River> last = rivers;
            while (true) {
                List<River> round = last;
                var neighbours = new CourseNeighbours(round, rules);
                int[] tasks = affected.stream().toArray();
                workers.forLanes(Math.min(most, Math.max(1, tasks.length)), tasks.length, (lane, t) -> {
                    River river = round.get(tasks[t]);
                    drawn[tasks[t]] = CourseLine.draw(tasks[t], river.rows, river.mouth, river.held, river.seed, rules, ground, neighbours);
                });
                var joins = new CourseJoins(round, drawn, rules, ground, certificate, refusedBends, control);
                BitSet refused = joins.lead();
                var lost = new java.util.ArrayList<Lost>();
                refused.stream().filter(k -> round.get(k).open).forEach(k -> lost.add(new Lost(k, bends(joins.refused(k)))));
                if (lost.size() == refused.cardinality()) return new Network(joins, kept, refusedBends, lost);
                refused.stream().filter(k -> !round.get(k).open).forEach(kept::set);
                last = keeping(rivers, kept);
                // A receiver ignored the tails as they were. The other rivers obeyed bands that move, and need no more room beside
                // bands that stay.
                affected.clear();
                for (int k = 0; k < drawn.length; k++) {
                    if (last.get(k).tail == round.get(k).tail) continue;
                    affected.set(k);
                    affected.set(last.get(k).receiver);
                }
            }
        } finally {
            scratch.accept(0);
        }
    }

    /** The rivers with these joins where the network stage left them. */
    private static List<River> keeping(List<River> rivers, BitSet kept) {
        BitSet[] held = new BitSet[rivers.size()];
        for (int k = 0; k < held.length; k++) held[k] = (BitSet) rivers.get(k).held.clone();
        kept.stream().forEach(k -> {
            River river = rivers.get(k);
            held[k].set(river.tail, river.mouth + 1);
            held[river.receiver].set(river.join);
        });
        var result = new java.util.ArrayList<River>(held.length);
        for (int k = 0; k < held.length; k++) {
            River river = rivers.get(k);
            int tail = river.tail < 0 || kept.get(k) ? -1 : Math.max(river.tail, held[k].previousSetBit(river.mouth - 1));
            result.add(new River(river.rows, river.mouth, held[k], river.seed, river.receiver, river.join, tail, river.open));
        }
        return result;
    }

    /** The new rows, once more with the bends, the stored bands of all rivers, and the workspaces of the longest rivers, one for each
     * lane. The trials of the joins, one at a time, take less than the workspaces that are free again by then. */
    private static long bytes(List<River> rivers, int lanes) {
        int vertices = 0;
        long bytes = 0;
        long[] workspaces = new long[rivers.size()];
        double left = Double.POSITIVE_INFINITY, top = left, right = Double.NEGATIVE_INFINITY, bottom = right;
        for (int k = 0; k < workspaces.length; k++) {
            River river = rivers.get(k);
            int stations = CourseLine.stations(river.rows, river.mouth, river.held);
            vertices = Math.addExact(vertices, river.rows[0].length);
            bytes += (2L * river.rows.length + 1) * AdaptiveLeaves.arrayBytes(8L * stations);
            workspaces[k] = CourseLine.workspaceBytes(stations);
            for (double x : river.rows[CourseLine.X]) {
                left = Math.min(left, x);
                right = Math.max(right, x);
            }
            for (double z : river.rows[CourseLine.Z]) {
                top = Math.min(top, z);
                bottom = Math.max(bottom, z);
            }
        }
        if (vertices == 0) return 0;
        Arrays.sort(workspaces);
        for (int k = 1; k <= lanes; k++) bytes += workspaces[workspaces.length - k];
        return bytes + CourseNeighbours.bytes(rivers.size(), vertices, right - left, bottom - top);
    }

    /**
     * Draws the courses of a network and puts them into it, unless a river has no way into its receiver. Tells the blocks of stored line
     * that kept some of their old shape, by reason: refused when smoothed or swung, or confined to less than half of the swing from the
     * start.
     */
    static Applied apply(ChannelNetwork network, CourseRules rules, CourseLine.Ground ground,
                                      CourseJoins.Certificate certificate, RowParallel workers, LongConsumer scratch,
                                      SolveControl control) {
        long started = System.nanoTime(), cpu = EvolutionMetrics.coordinator();
        var log = org.apache.logging.log4j.LogManager.getLogger("ReTerraForged");
        List<Stream> streams = network.streams;
        var rivers = new River[streams.size()];
        for (int k = 0; k < rivers.length; k++) {
            control.check();
            rivers[k] = river(network, streams.get(k), rules);
        }
        var drawn = new CourseLine.Drawn[rivers.length];
        var courses = draw(Arrays.asList(rivers), drawn, rules, ground, certificate, workers, scratch, control);
        if (!courses.lost.isEmpty()) return new Applied(courses.lost, null);
        var joins = courses.joins;
        var census = new CourseLine.Census();
        for (int k = 0; k < drawn.length; k++) {
            Stream s = streams.get(k);
            if (drawn[k] == null) census.addHeld(s.length);
            else census.add(drawn[k].census());
            double[][] rows = joins.rows(k);
            s.mouthVertex = joins.index(k)[s.mouthVertex];
            ChannelNetwork.setProfile(s, rows);
            s.length = ChannelNetwork.arc(rows)[s.x.length - 1];
            if (rivers[k].receiver < 0) continue;
            s.joinStation = joins.join(k);
            if (joins.bend(k) < 0) {
                log.info("Confluence stream={} receiver={} keeps its place at ({}, {})", k, s.receivingStream,
                    s.x[s.mouthVertex], s.z[s.mouthVertex]);
                continue;
            }
            s.joinWater = s.water[s.mouthVertex];
            s.terminalRepairStart = s.param[joins.bend(k)];
        }
        var refused = refusals(census);
        String summary = summary(census, refused, rivers.length, System.nanoTime() - started, EvolutionMetrics.coordinator() - cpu)
            + summary(rivers, courses);
        log.info("River courses {}", summary);
        if (METRICS) System.err.println("RTF_COURSES " + summary);
        return new Applied(List.of(), refused);
    }

    /** What the course of a stream may move: all but its source, committed corridors and its last point in the sea or a lake. Both
     * ends keep their point and not their direction. */
    private static River river(ChannelNetwork network, Stream s, CourseRules rules) {
        double[][] rows = ChannelNetwork.profile(s);
        double[] arc = ChannelNetwork.arc(rows);
        int seed = ChannelNetwork.noiseSeed(network.params, s);
        var held = new BitSet();
        for (var link : s.phaseLinks) {
            held.set(ChannelNetwork.atOrBefore(s.param, link.start()), ChannelNetwork.atOrAfter(s.param, link.end()) + 1);
        }
        if (s.receivingStream < 0 || s.joinStation < 0) {
            int last = arc.length - 1;
            if (s.terminalRepairStart <= s.param[last]) held.set(ChannelNetwork.atOrAfter(s.param, s.terminalRepairStart), last + 1);
            if (s.approachRefused) held.set(0, last + 1);
            return new River(rows, last, held, seed, -1, -1);
        }
        double width = network.streams.get(s.receivingStream).width[s.joinStation];
        // A join that keeps its place holds the rest of the line, so the approach that was certified lies in it.
        int tail = Math.min(ChannelNetwork.atOrBefore(arc, arc[s.mouthVertex] - rules.join(width)),
            ChannelNetwork.atOrAfter(s.param, s.terminalRepairStart));
        tail = Math.max(0, Math.max(tail, held.previousSetBit(s.mouthVertex - 1)));
        return new River(rows, s.mouthVertex, held, seed, s.receivingStream, s.joinStation, tail, s.approachOpen);
    }

    private static Map<String, Integer> refusals(CourseLine.Census census) {
        var result = new TreeMap<String, Integer>();
        for (var reason : CourseLine.Refusal.values()) {
            int smoothing = (int) Math.round(census.smoothingRefused[reason.ordinal()]);
            int swing = (int) Math.round(census.swingRefused[reason.ordinal()]);
            int confined = (int) Math.round(census.swingConfined[reason.ordinal()]);
            if (confined > 0) result.put("confined." + reason, confined);
            if (smoothing > 0) result.put("smoothing." + reason, smoothing);
            if (swing > 0) result.put("swing." + reason, swing);
        }
        return java.util.Collections.unmodifiableMap(result);
    }

    private static Map<String, Integer> bends(int[] refused) {
        var result = new TreeMap<String, Integer>();
        for (var reason : CourseJoins.Refusal.values()) if (refused[reason.ordinal()] > 0) result.put(reason.toString(), refused[reason.ordinal()]);
        return result;
    }

    private static String summary(River[] rivers, Network network) {
        long joins = Arrays.stream(rivers).filter(river -> river.receiver >= 0).count(), open = Arrays.stream(rivers).filter(River::open).count();
        return String.format(Locale.ROOT, " joins=%d openJoins=%d keptJoins=%d refusedBends=%s", joins, open, network.kept.cardinality(),
            bends(network.refusedBends));
    }

    private static String summary(CourseLine.Census census, Map<String, Integer> refused, int rivers, long nanos, long coordinatorNanos) {
        double percent = census.length > 0 ? 100 / census.length : 0;
        return String.format(Locale.ROOT, "rivers=%d km=%.1f held=%.1f%% angular=%.1f%% straight=%.1f%% farthestShift=%.1f"
                + " withdrawnRivers=%d/%d refusedBlocks=%s millis=%d coordinatorMillis=%d",
            rivers, census.length / 1000, census.held * percent, census.stayedAngular * percent, census.stayedStraight * percent,
            census.farthestShift, census.smoothingWithdrawn, census.swingWithdrawn, refused, nanos / 1_000_000, coordinatorNanos / 1_000_000);
    }
}
