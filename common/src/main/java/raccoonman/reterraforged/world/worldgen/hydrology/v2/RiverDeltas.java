package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.IntStream;

/**
 * River deltas: a river that brings much sediment into a shallow sea divides before its mouth and builds land between its arms. This is
 * the last step of a solve and the same in every mode. It reads the finished landmass, adds {@link DeltaColumns} to its vectors and
 * marks the sea below them as owned, so everything before it is as it would be without deltas.
 * <p>
 * {@link DeltaMouths} says which mouths get one and how far it reaches, {@link DeltaArms} grows the arms, and {@link DeltaLand} lays
 * the land along them until the sediment is used up.
 */
public final class RiverDeltas {
    private static final boolean METRICS = Boolean.getBoolean("rtf.fluvial.memoryMetrics");
    private static final String SWITCH = "rtf.fluvial.deltas";
    /** The river divides at most this many times, so it has up to four mouths. */
    private static final int DIVISIONS = 2;
    /** The arms are this much longer than the reach of the sediment: beside them lie bays. */
    private static final double ARMS_PER_REACH = 1.1;
    /**
     * Shares of that length, tried in turn. Where the floor of the sea falls away in front of the shallows, arms of full length would take
     * far more than the river brings, or have only strips of land beside them: there the delta ends at the edge.
     */
    private static final double[] ARM_SHARES = {1.0, 0.8, 0.64, 0.5};
    /** The first arm begins this many widths before the old coast and keeps the direction of so many widths of river before that. */
    private static final double START_WIDTHS = 1.2, HEADING_WIDTHS = 4.0;
    /** The widened end of a river begins this many of its greatest widths before its last point. */
    private static final double MOUTH_WIDTHS = 4.5;
    /** Arms of one length are grown from this many chance numbers at most, until so many of them have kept all their divisions. */
    private static final int GROWTHS = 12, LAYINGS = 4;
    /** With a course as good as this the search ends, and without one as good as the least the mouth stays as it is. */
    private static final double GOOD = 0.97, LEAST_GOOD = 0.4;
    /** Deltas that lie as near to each other as this share of their reach and these blocks are made one after the other. */
    private static final double NEAR_REACHES = 1.3, NEAR_BLOCKS = 64.0;

    /** Arms of a river that divides {@link #DIVISIONS} times, itself included, and so many lines when all are led on. */
    private static final int MOST_ARMS = (2 << DIVISIONS) - 1;
    /** Sets the draws of the deltas apart from those of the rivers. */
    private static final long SALT = 0x64656c7461L;

    private static final String LEASE = "river-deltas";

    /**
     * What a solve knows about its rivers, one entry per stream of its network.
     *
     * @param outlet    lattice node that the stream ends in, -1 without a mouth at the sea
     * @param discharge its catchment there, blocks^2 weighted by runoff
     * @param sediment  blocks missing from the catchment on the final ground, less what lies in its lakes and on its plains
     * @param width     width of the river before its mouth widens, blocks
     * @param depth     its depth there, blocks
     */
    public record Rivers(int[] outlet, double[] discharge, double[] sediment, double[] width, double[] depth) {}

    /**
     * One way the arms could take, in the order in which they are tried: their length as one of {@link #ARM_SHARES}, the share of their banks
     * that has land with what they have lost of their mouths, and how good the delta along them looks, 1 at best.
     */
    private record Course(int number, DeltaArms.Grown arms, double share, double banks, double quality) {
        /** It can be no better than this, whatever its land. */
        double most() { return Math.min(1.0, (double) arms.mouths() / arms.planned()); }

        /** Plans the land along it. */
        Course judged(DeltaLand land) {
            double banks = land.plan() * most();
            // A bay between the arms sets a course back, but is no reason to have no delta.
            return new Course(number, arms, share, banks, banks < LEAST_GOOD ? banks : banks * land.oneBody());
        }
    }

    /** A finished delta along the course with this share and quality, or why there is none. It took so many plans and passes over the columns. */
    private record Made(DeltaColumns.Builder columns, DeltaLand.Failure failure, double laid, int land, int mouths, double share,
                        double quality, int plans, int passes, DeltaFairway fairway) {}

    private final HydrologyInput in;
    private final StoredForm form;
    private final FluvialReader reader;
    private final DeltaMouths mouths;
    private final List<DeltaMouths.Mouth> found;
    private final Q4PlacementGate.RillIndex kept;

    private RiverDeltas(HydrologyInput in, StoredForm form, FluvialReader reader, DeltaMouths mouths, List<DeltaMouths.Mouth> found,
                        Q4PlacementGate.RillIndex kept) {
        this.in = in;
        this.form = form;
        this.reader = reader;
        this.mouths = mouths;
        this.found = found;
        this.kept = kept;
    }

    /** Whether this JVM builds deltas, the rule since producer 27. They belong to natural courses. */
    public static boolean enabled() {
        return CourseRules.enabled() && Boolean.parseBoolean(System.getProperty(SWITCH, "true"));
    }

    /**
     * Sums up what the rivers have brought to the sea. To be called while the solve still has its drainage.
     *
     * @param change  final ground less raw ground of every node, blocks
     * @param scratch a column with one value per node that nobody reads any more; it is overwritten
     */
    public static Rivers rivers(HydrologyInput in, ErosionState state, ChannelNetwork network, FlowRouting routing, float[] change,
                                float[] scratch) {
        try (var rows = new RowParallel(in.erosion.threads, in.threadFactory, in.control)) {
            RiverLoad.sum(state, routing, node -> change[node], scratch, rows);
        }
        return outlets(state, network, routing, scratch);
    }

    /** Read the finished upstream sums after the last ground band has been written. */
    public static Rivers outlets(ErosionState state, ChannelNetwork network, FlowRouting routing, float[] scratch) {
        int count = network.streams.size();
        var rivers = new Rivers(new int[count], new double[count], new double[count], new double[count], new double[count]);
        for (int s = 0; s < count; s++) {
            var stream = network.streams.get(s);
            boolean mouth = stream.nodes.length > 0 && network.reaches.get(stream.reaches[stream.reaches.length - 1]).oceanMouth;
            rivers.outlet[s] = mouth ? stream.endNode : -1;
            if (!mouth) continue;
            rivers.discharge[s] = routing.area[stream.nodes[stream.nodes.length - 1]];
            rivers.sediment[s] = scratch[stream.endNode] * state.lattice.cellArea();
            rivers.width[s] = network.params.baseWidth(rivers.discharge[s]);
            rivers.depth[s] = network.params.baseDepth(rivers.discharge[s], rivers.width[s]);
        }
        return rivers;
    }

    /** Terrain at a mouth's sea nodes before the delta adds them to the owned raster. */
    public interface SeaFloor {
        float seaHeight(int x, int z);
    }

    /** A private sampler for each lane of a mouth survey. */
    public interface ParallelSeaFloor extends SeaFloor, TerraceDrainage.ParallelHeightSource {
        @Override ShoreColumns pointSampler();
    }

    public interface ShoreColumns extends HeightColumns {
        /** Same heights as SeaFloor.seaHeight before the landmass takes ownership. */
        void seaHeights(int[] x, int[] z, int count, float[] heights);
    }

    /** Who pays for the heap that the deltas take beside the landmass. Asked by the thread that solves only. */
    public interface Account {
        /**
         * Holds so many bytes in all from now on, for several deltas side by side. It never waits for them.
         *
         * @return false when they are not free now. Nothing has changed then
         */
        boolean takeIfFree(long bytes);

        /** Holds so many bytes in all from now on, what the deltas cannot do without, 0 at the end. It may wait for them or refuse them. */
        void take(long bytes);
    }

    /** The account of {@link #grow} for the owner of a lease. */
    static Account account(BlockCompositionAssembly.Lease lease) {
        return new Account() {
            private long held;

            @Override public boolean takeIfFree(long bytes) {
                if (!lease.reserveIfFree(LEASE, bytes - held)) return false;
                lease.allocated(LEASE, bytes - held);
                held = bytes;
                return true;
            }

            @Override public void take(long bytes) {
                if (bytes > held) {
                    lease.reserveRequired(LEASE, bytes - held);
                    lease.allocated(LEASE, bytes - held);
                } else {
                    lease.retire(LEASE, held - bytes);
                }
                held = bytes;
            }
        };
    }

    /** Heap bytes for one delta of the greatest reach on a lattice with this spacing in blocks. */
    public static long mostBytes(double spacing) {
        return bytes(DeltaSea.nodeBytes(spacing, DeltaMouths.FARTHEST), columnBytes(DeltaMouths.FARTHEST), workBytes(DeltaMouths.FARTHEST));
    }

    /** The nodes and the columns of all deltas and the work on some of them. When the columns are packed, no work is left. */
    static long bytes(long nodes, long columns, long work) { return nodes + columns + Math.max(work, columns); }

    /** What a delta takes while it is made. */
    static long workBytes(double reach) { return DeltaSea.squareBytes(reach) + DeltaLand.bytes(reach, MOST_ARMS); }

    /** Its columns, from when they are laid to when all are packed. */
    static long columnBytes(double reach) {
        double across = 2 * (ARMS_PER_REACH * reach + NEAR_BLOCKS) / DeltaColumns.CELL;
        return (long) (across * across) * (2L * DeltaColumns.COLUMNS + 96);
    }

    /**
     * Adds the deltas of a landmass. Belongs to the thread that solves.
     *
     * @param form       the finished landmass
     * @param lakeHeads  the lake heads that the solve has verified on this form. The deltas leave them and their lakes as they are
     * @param account    pays for the deltas until they are finished
     * @param lease      pays for a reader of the landmass
     * @param statistics gets the counts, may be null
     * @return the form itself where no river builds a delta
     */
    public static StoredForm grow(HydrologyInput in, StoredForm form, Rivers rivers, List<Q4PlacementGate.Admission> lakeHeads,
                                  Account account, BlockCompositionAssembly.Lease lease, Map<String, Object> statistics) {
        long started = System.nanoTime();
        in.control.check();
        var regions = ErosionSolver.regions(in.control);
        long mask = NetworkWorkspace.maskBytes(in.nodeKind.length, regions);
        long survey = form.header.read.softWaters ? MouthSurvey.bytes(rivers, form.vectors.streamCount) : 0;
        long held = mask + survey;
        if (DryRivers.remapsOutlets(form.vectors, rivers)) {
            // The caller retains its original outlets while the split reaches use their own five columns.
            long count = form.vectors.readerCache.source.length;
            held += 32L + regions.array(Integer.BYTES * count) + 4 * regions.array(Double.BYTES * count);
        }
        account.take(held);
        try {
            return grow(in, form, rivers, lakeHeads, account, lease, statistics, started, held);
        } finally {
            account.take(0);
        }
    }

    private static StoredForm grow(HydrologyInput in, StoredForm form, Rivers rivers, List<Q4PlacementGate.Admission> lakeHeads,
                                   Account owner, BlockCompositionAssembly.Lease lease, Map<String, Object> statistics, long started, long held) {
        var mouths = new DeltaMouths(in, form);
        if (form.header.read.lakeEnds && Boolean.getBoolean("rtf.fluvial.memoryMetrics")) LakeEnds.report(form);
        rivers = DryRivers.outlets(form.vectors, rivers);
        var found = mouths.find(rivers);
        PublicationProgress.report(in.control, PublicationProgress.Step.DELTAS, 1, 4);
        if (form.header.read.softWaters) {
            for (var mouth : found) {
                int outlet = form.vectors.start[mouth.stream() + 1] - 1;
                double run = ARMS_PER_REACH * mouth.reach() + START_WIDTHS * mouth.width();
                held += DeltaFairway.bytes(MOST_ARMS, run, mouth.width(), outlet + 1 - form.vectors.start[mouth.stream()]);
            }
        }
        Account account = retaining(owner, held);
        var report = new LinkedHashMap<String, Object>();
        for (var verdict : DeltaMouths.Verdict.values()) report.put(verdict.name(), mouths.verdicts[verdict.ordinal()]);
        StoredForm result = form;
        if (!found.isEmpty() || RiverPieces.MOUTHS.on()) {
            try (var reader = FluvialReader.open(form, lease)) {
                var kept = Q4PlacementGate.RillIndex.withLakes(lakeHeads, account::take);
                result = new RiverDeltas(in, form, reader, mouths, found, kept).build(account, report, rivers);
            }
        }
        report.put("seconds", (System.nanoTime() - started) / 1e9);
        if (statistics != null) statistics.put("19_riverDeltas", report);
        if (METRICS) System.err.println("RTF_DELTAS " + report);
        return result;
    }

    private static Account retaining(Account owner, long retained) {
        return new Account() {
            @Override public boolean takeIfFree(long bytes) { return owner.takeIfFree(retained + bytes); }
            @Override public void take(long bytes) { owner.take(retained + bytes); }
        };
    }

    private StoredForm build(Account account, Map<String, Object> report, Rivers rivers) {
        int count = found.size();
        int[] group = groups();
        var members = new LinkedHashMap<Integer, List<Integer>>();
        for (int d = 0; d < count; d++) members.computeIfAbsent(group[d], g -> new ArrayList<>()).add(d);
        var groups = new ArrayList<>(members.values());
        int most = Math.min(groups.size(), Math.max(1, in.erosion.threads));
        var batches = DeltaBatches.reserve(account, found, most, in.spacing, kept.bytes());
        // Whose the sea is can be asked on this thread only.
        var seas = new DeltaSea[count];
        for (int d = 0; d < count; d++) seas[d] = new DeltaSea(in, mouths, found.get(d));
        var made = new Made[count];
        var earlier = new DeltaColumns.Builder[groups.size()];
        Arrays.setAll(earlier, g -> new DeltaColumns.Builder());
        int longest = groups.stream().mapToInt(List::size).max().orElse(0);
        try (var rows = new RowParallel(in.erosion.threads, in.threadFactory, in.control)) {
            // One delta of every group in a round: a cancelled solve ends between two tasks only, and a group can be a whole coast.
            for (int round = 0; round < longest; round++) {
                int member = round;
                int[] left = IntStream.range(0, groups.size()).filter(g -> groups.get(g).size() > member).toArray();
                batches.run(rows, left.length, task -> found.get(groups.get(left[task]).get(member)).reach(), (planes, task) -> {
                    int g = left[task], d = groups.get(g).get(member);
                    made[d] = make(planes, found.get(d), seas[d], earlier[g]);
                    seas[d] = null;
                    if (made[d].columns != null) earlier[g].lay(made[d].columns);
                });
            }
            report.put("sideBySide", batches.sideBySide());
            Arrays.fill(earlier, null);
            var all = join(group, made);
            in.control.check();
            PublicationProgress.report(in.control, PublicationProgress.Step.DELTAS, 2, 4);
            report(report, made);
            // A river that has built a delta has no sand left for a deposit before it.
            var survey = form.header.read.softWaters ? new MouthSurvey(in, mouths) : null;
            long cells = RiverPieces.MOUTHS.on() ? MouthPlan.maxCells(rivers, survey != null) : 0;
            if (cells > 0) {
                var built = new BitSet(rivers.outlet().length);
                var fairways = new ArrayList<DeltaFairway>();
                for (int d = 0; d < count; d++) {
                    var delta = made[d];
                    if (delta.columns != null) built.set(found.get(d).stream());
                    if (delta.fairway != null) fairways.add(delta.fairway);
                    made[d] = null;
                }
                long builtBytes = all.bytes() + cells * (AdaptiveLeaves.arrayBytes(2L * DeltaColumns.COLUMNS) + 96L);
                long work = MouthPlan.workBytes(rows.threads(), rivers.outlet().length, ErosionSolver.regions(in.control));
                account.take(bytes(kept.bytes(), builtBytes, work));
                MouthPlan.lay(in, form, reader, rivers, all, mouths, kept, built, rows,
                    batch -> account.take(bytes(kept.bytes(), builtBytes, work + batch)), survey);
                MouthFloor.finish(in, survey == null ? reader : survey.ends(reader), all, mouths, kept, account, rows, fairways);
                if (survey != null) survey.terminals(reader, all, kept, account);
            }
            PublicationProgress.report(in.control, PublicationProgress.Step.DELTAS, 3, 4);
            Arrays.fill(made, null);
            // The builder, packed columns and both lattice masks overlap until
            // ownedBelow hands the updated tiles to the stored form.
            if (!all.isEmpty()) {
                long mask = 32L + AdaptiveLeaves.arrayBytes(8L * Math.ceilDiv(in.owned.length, Long.SIZE));
                account.take(kept.bytes() + 2 * all.bytes() + 2 * mask);
            }
            if (RiverPieces.TYPES.on()) report.put("sealedBanks", all.sealBanks(reader));
            var columns = all.build(form.vectors.table != null);
            var result = columns == null ? form : form.withDeltas(columns, ownedBelow(columns));
            return survey == null ? result : survey.publish(result);
        }
    }

    /** Numbers the deltas so that those near each other have the same number, that of the greatest river. */
    private int[] groups() {
        int count = found.size();
        int[] group = new int[count];
        for (int d = 0; d < count; d++) group[d] = d;
        for (boolean changed = true; changed;) {
            changed = false;
            for (int a = 0; a < count; a++) {
                for (int b = a + 1; b < count; b++) {
                    if (group[a] == group[b] || !near(found.get(a), found.get(b))) continue;
                    group[a] = group[b] = Math.min(group[a], group[b]);
                    changed = true;
                }
            }
        }
        return group;
    }

    private static boolean near(DeltaMouths.Mouth a, DeltaMouths.Mouth b) {
        double dx = a.x() - b.x(), dz = a.z() - b.z(), apart = NEAR_REACHES * (a.reach() + b.reach()) + 2 * NEAR_BLOCKS;
        return dx * dx + dz * dz < apart * apart;
    }

    /** Lays the deltas together in their order. One that has come to one of another group is made again beside that. */
    private DeltaColumns.Builder join(int[] group, Made[] made) {
        var all = new DeltaColumns.Builder();
        var owner = new HashMap<Long, Integer>();
        var again = new BitSet();
        for (int d = 0; d < made.length; d++) {
            in.control.check();
            boolean met = again.get(group[d]);
            if (!met && made[d].columns != null) {
                boolean[] others = {false};
                int own = group[d];
                made[d].columns.forCells((x, z) -> {
                    for (int dz = -DeltaColumns.CELL; dz <= DeltaColumns.CELL; dz += DeltaColumns.CELL) {
                        for (int dx = -DeltaColumns.CELL; dx <= DeltaColumns.CELL; dx += DeltaColumns.CELL) {
                            var there = owner.get(key(x + dx, z + dz));
                            others[0] |= there != null && there != own;
                        }
                    }
                });
                met = others[0];
            }
            if (met) {
                again.set(group[d]);
                made[d] = make(new DeltaSquares.Planes(), found.get(d), new DeltaSea(in, mouths, found.get(d)), all);
            }
            if (made[d].columns == null) continue;
            int own = group[d];
            made[d].columns.forCells((x, z) -> owner.put(key(x, z), own));
            all.lay(made[d].columns);
        }
        return all;
    }

    private static long key(int x, int z) { return (long) x << 32 | z & 0xffffffffL; }

    private void report(Map<String, Object> report, Made[] made) {
        int[] failures = new int[DeltaLand.Failure.values().length], mouthsOf = new int[(1 << DIVISIONS) + 1];
        long land = 0;
        int plans = 0, passes = 0;
        double laid = 0.0;
        var list = new ArrayList<Map<String, Object>>();
        for (int d = 0; d < made.length; d++) {
            var one = made[d];
            plans += one.plans;
            passes += one.passes;
            failures[one.failure.ordinal()]++;
            var mouth = found.get(d);
            var row = new LinkedHashMap<String, Object>();
            row.put("x", Math.round(mouth.x()));
            row.put("z", Math.round(mouth.z()));
            row.put("reach", Math.round(mouth.reach()));
            row.put("width", Math.round(10 * mouth.width()) / 10.0);
            row.put("volume", Math.round(mouth.volume()));
            row.put("result", one.failure.name());
            row.put("laid", Math.round(one.laid));
            if (one.columns != null) {
                mouthsOf[one.mouths]++;
                land += one.land;
                laid += one.laid;
                row.put("land", one.land);
                row.put("mouths", one.mouths);
                row.put("share", one.share);
                row.put("quality", Math.round(100 * one.quality) / 100.0);
            }
            list.add(row);
        }
        for (var failure : DeltaLand.Failure.values()) report.put(failure == DeltaLand.Failure.NONE ? "built" : "failed" + failure.name(), failures[failure.ordinal()]);
        report.put("byMouths", Arrays.toString(mouthsOf));
        report.put("landColumns", land);
        report.put("laidBlocks", laid);
        report.put("plans", plans);
        report.put("passes", passes);
        report.put("deltas", list);
    }

    // ---- one delta ----

    /** Tries several courses of the arms until the land finds its place along one of them. */
    private Made make(DeltaSquares.Planes planes, DeltaMouths.Mouth mouth, DeltaSea sea, DeltaColumns.Builder earlier) {
        var vectors = form.vectors;
        int from = vectors.start[mouth.stream()], last = vectors.start[mouth.stream() + 1] - 1, points = last - from + 1;
        double[] x = new double[points], z = new double[points], way = new double[points];
        double widest = mouth.width();
        for (int q = 0; q < points; q++) {
            x[q] = vectors.x[from + q];
            z[q] = vectors.z[from + q];
            widest = Math.max(widest, vectors.width[from + q]);
            if (q > 0) way[q] = way[q - 1] + Math.sqrt((x[q] - x[q - 1]) * (x[q] - x[q - 1]) + (z[q] - z[q - 1]) * (z[q] - z[q - 1]));
        }
        // The river leaves its old coast where the raw ground under its line stays below the sea.
        int coast = points - 1;
        while (coast > 0 && sea.contains(x[coast], z[coast]) && sea.raw(x[coast], z[coast]) < in.seaLevel) coast--;
        int start = at(way, way[coast] - START_WIDTHS * mouth.width());
        int before = Math.max(0, at(way, way[start] - HEADING_WIDTHS * mouth.width()) - 1);
        double heading = start == before ? DeltaMouths.heading(vectors, mouth.stream(), HEADING_WIDTHS * mouth.width())
            : StrictMath.atan2(z[start] - z[before], x[start] - x[before]);
        int widens = Math.min(start, Math.max(0, at(way, way[points - 1] - MOUTH_WIDTHS * widest) - 1));

        double far = ARMS_PER_REACH * mouth.reach();
        sea.measure(earlier, x[start], z[start], Math.max(5 * mouth.width(), 0.5 * far));
        double[] halves = new double[points - widens];
        for (int q = 0; q < halves.length; q++) halves[q] = 0.5 * vectors.width[from + widens + q];
        var end = new DeltaLines.Line(DeltaLines.Kind.RIVER, null, Arrays.copyOfRange(x, widens, points), Arrays.copyOfRange(z, widens, points),
            0.5 * mouth.width(), mouth.depth());
        long seed = DeltaNoise.mix(DeltaNoise.mix(SALT + in.network.seed) ^ key((int) Math.rint(mouth.x()), (int) Math.rint(mouth.z())));
        var today = new DeltaToday(sea, reader, in.seaLevel, kept, earlier, end, halves, seed);

        double[] riverX = Arrays.copyOfRange(x, widens, start + 1), riverZ = Arrays.copyOfRange(z, widens, start + 1);
        double[] firstX = Arrays.copyOfRange(x, start, coast + 1), firstZ = Arrays.copyOfRange(z, start, coast + 1);
        var floor = new DeltaSquares.Floor(sea, today, in.seaLevel);
        Function<Course, DeltaLand> along = course -> new DeltaLand(planes, floor, today, new DeltaLines(riverX, riverZ, mouth.width(),
            mouth.depth(), course.arms.arms()), course.arms.arms(), course.share * far, mouth.volume(),
            reader.rp.softWaters ? vectors : null, from, way[widens], way[start]);

        // Each course is judged on squares. The best one is laid, the next only if it fails.
        var courses = new ArrayList<Course>();
        // Courses that have lost so many of their mouths that they cannot be better than one found before them.
        var behind = new ArrayList<Course>();
        Course best = null;
        int number = 0, plans = 0, passes = 0;
        var failure = DeltaLand.Failure.VOLUME;
        double blocks = 0.0;
        search:
        for (double share : ARM_SHARES) {
            for (var arms : grow(mouth, sea, firstX, firstZ, heading, share * far, seed)) {
                var course = new Course(number++, arms, share, 0.0, 0.0);
                if (best != null && course.most() <= best.quality) {
                    behind.add(course);
                    continue;
                }
                var land = along.apply(course);
                course = course.judged(land);
                plans += land.plans;
                if (course.banks < LEAST_GOOD) {
                    if (course.banks > 0) failure = DeltaLand.Failure.BARE_ARMS;
                    blocks = land.planned();
                    continue;
                }
                courses.add(course);
                if (best == null || course.quality > best.quality) best = course;
                if (course.quality >= GOOD) break search;
            }
        }
        // Of two that look as good the one tried first.
        var bestFirst = Comparator.<Course>comparingDouble(course -> -course.quality).thenComparingInt(Course::number);
        courses.sort(bestFirst);
        for (int k = 0; k < Math.min(LAYINGS, courses.size()); k++) {
            var course = courses.get(k);
            // The arms are chosen as they have grown. Only the chosen ones wind, so that their bends decide nothing about where they lead.
            if (reader.rp.softWaters) DeltaBends.lay(sea, course.arms);
            var land = along.apply(course);
            land.plan();
            var laid = land.lay();
            plans += land.plans;
            passes += land.passes;
            if (laid.columns() != null) {
                int mx = (int) Math.rint(x[coast]), mz = (int) Math.rint(z[coast]);
                return new Made(laid.columns().from(mx, mz, mouth.width()),
                    laid.failure(), laid.laid(), laid.land(), laid.mouths(), course.share, course.quality,
                    plans, passes,
                    reader.rp.softWaters ? new DeltaFairway(mx, mz, vectors.width[last], course.arms.arms()) : null);
            }
            failure = laid.failure();
            blocks = laid.laid();
            for (var late : behind) {
                var other = along.apply(late);
                var judged = late.judged(other);
                plans += other.plans;
                if (judged.banks >= LEAST_GOOD) courses.add(judged);
            }
            behind.clear();
            courses.sort(bestFirst);
        }
        return new Made(null, failure, blocks, 0, 0, 0.0, 0.0, plans, passes, null);
    }

    /** Several courses of arms of one length, those first that have kept all their divisions. */
    private static List<DeltaArms.Grown> grow(DeltaMouths.Mouth mouth, DeltaSea sea, double[] x, double[] z, double heading, double length,
                                              long seed) {
        var grown = new ArrayList<DeltaArms.Grown>();
        for (int k = 0; k < GROWTHS; k++) {
            var arms = new DeltaArms(sea, x, z, heading, mouth.width(), mouth.depth(), length + START_WIDTHS * mouth.width(), DIVISIONS,
                DeltaNoise.mix(seed + 100 + k)).grow();
            // A river that could divide and does not is no delta.
            if (arms.mouths() > 1 || arms.planned() == 1) grown.add(arms);
            if (grown.stream().filter(one -> one.mouths() == one.planned()).count() == LAYINGS) break;
        }
        grown.sort(Comparator.comparingInt(one -> one.planned() - one.mouths()));
        return grown.subList(0, Math.min(LAYINGS, grown.size()));
    }

    /** The first point of a line that lies at least so many blocks along it. */
    private static int at(double[] way, double blocks) {
        int q = 0;
        while (q < way.length - 1 && way[q] < blocks) q++;
        return q;
    }

    // ---- the landmass ----

    /** The tiles of the form with every sea node owned that decides a column of a delta, and one node around those. */
    private StoredForm.Tile[] ownedBelow(DeltaColumns columns) {
        var owned = new BitSet(in.owned.length);
        int[] cells = columns.cells();
        short[] stored = columns.columns();
        for (int c = 0; c < columns.cellCount(); c++) {
            for (int at = 0; at < DeltaColumns.COLUMNS; at++) {
                if (stored[c * DeltaColumns.COLUMNS + at] == 0) continue;
                int i = (int) Math.floor((cells[2 * c] * DeltaColumns.CELL + at % DeltaColumns.CELL - in.originX) / in.spacing + 0.5);
                int j = (int) Math.floor((cells[2 * c + 1] * DeltaColumns.CELL + at / DeltaColumns.CELL - in.originZ) / in.spacing + 0.5);
                owned.set(j * in.width + i);
            }
        }
        var around = new BitSet(in.owned.length);
        around.or(owned);
        for (int node = owned.nextSetBit(0); node >= 0; node = owned.nextSetBit(node + 1)) {
            int i = node % in.width, j = node / in.width;
            for (int z = Math.max(0, j - 1); z <= Math.min(in.height - 1, j + 1); z++) {
                for (int x = Math.max(0, i - 1); x <= Math.min(in.width - 1, i + 1); x++) around.set(z * in.width + x);
            }
        }
        for (int node = around.nextSetBit(0); node >= 0; node = around.nextSetBit(node + 1)) {
            // The water at a speck of land in our sea is ours only where the delta changes it.
            boolean sea = in.nodeKind[node] == HydrologyInput.OCEAN || in.nodeKind[node] == HydrologyInput.UNOWNED_LAND && owned.get(node);
            if (!sea || in.owned[node] != 0 || !mouths.owns(node)) around.clear(node);
        }
        return DeltaTiles.owning(form, in, around);
    }
}
