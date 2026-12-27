package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Comparator;

/**
 * Stages 2 and 3.1 in one downstream-first pass. Threshold stream power with n = 1,
 * {@code dz/dt = -K kRock max(0, sqrt(A) S - ks_i)}, solved implicitly against the already updated receiver, then the
 * threshold hillslope limit {@code z <= z_r + Slim d} along the same link, which also overrides lake floors. Every node stays
 * strictly above its receiver. Runs one stack chunk (a set of whole drainage basins) per task.
 * <p>
 * 5b: where a node carries alluvium, the cover is cut first at coverRatio times the rock's erodibility; when it is used up
 * within the step, the rock under it takes the rest of the step at its own rate (the same implicit form from z - H, with the
 * step shortened by the share the cover took). Every lowering of the pass is set loose as sediment at the node.
 */
public final class StreamPowerIncision {
    public static final class Report {
        public double maxDrop;
        public double incisedVolume;
        public int limitedNodes;
    }

    enum CutTime {
        EULER, EXACT;

        static CutTime parse(String value) {
            return switch (value) {
                case "euler" -> EULER;
                case "exact" -> EXACT;
                default -> throw new IllegalArgumentException("Expected cutTime=euler or exact");
            };
        }
    }

    static final CutTime CUT_TIME = CutTime.parse(System.getProperty("rtf.fluvial.cutTime", "euler"));

    // G6 length compensation for large alluvial reaches with low gradients.
    private static final double OCTILE_EXCESS = 8 * (Math.sqrt(2) - 1) / Math.PI - 1;

    private static double regularRate(double kdt, double area, double grade, ErosionParameters p) {
        double share = area / (area + p.areaFloodplain) * p.alluvialSlope / (p.alluvialSlope + Math.max(0, grade));
        return kdt * (1 + OCTILE_EXCESS * share);
    }

    /** Fixed native surface in world coordinates. The moving erosion datum only translates this column. */
    static final class Geology {
        static final double STONE_RATE = 0.65;
        static final double HARD_RATE = hardRate(System.getProperty("rtf.fluvial.hardRate", "0.55"));

        static double hardRate(String text) {
            double rate = Double.parseDouble(text);
            if (!(rate > 0 && rate <= 1)) throw new IllegalArgumentException("Expected hard rock rate in (0,1]");
            return rate;
        }
        static final double HARD_SLOPE = 4.0;
        static final double LOOSE_SLOPE = 0.7;
        CutReceipt.Trace trace;
        KnickpointTrial trial;
        final NativeStrata sampler;
        final float[] raw;
        final boolean metrics = Boolean.getBoolean("rtf.fluvial.publicationMetrics");
        private final CutReceipt.Totals cutTotals = metrics ? new CutReceipt.Totals() : null;
        private long cpuNs;
        private double collapse;
        private int crossings;

        private Geology(NativeStrata sampler, float[] raw) {
            this.sampler = sampler;
            this.raw = raw;
        }

        static Geology create(long seed, float[] raw) {
            return create(NativeStrata.Input.defaults(seed, NativeStrata.DEFAULT_SCALE), raw);
        }

        static Geology create(NativeStrata.Input input, float[] raw) {
            long start = cpu();
            var result = new Geology(new NativeStrata(input), raw);
            long elapsed = start < 0 ? -1 : cpu() - start;
            if (result.metrics) System.err.println("RTF_STRATA " + input.receipt() + " initNs=" + elapsed
                + " hardRate=" + HARD_RATE + " weakRetreat=" + BankCapacity.WEAK_RETREAT);
            return result;
        }

        static long cpu() {
            return EvolutionMetrics.threadCpu();
        }

        void publish(int epoch, double transport, double balance) {
            if (trial != null) trial.publish(epoch);
            if (cutTotals != null) cutTotals.publish(epoch, CUT_TIME);
            if (metrics) System.err.println("RTF_LAYERS epoch=" + epoch + " cpuNs=" + cpuNs + " crossings=" + crossings
                + " slopeVolume=" + collapse + " transport=" + transport + " balance=" + balance);
        }

        static double inherited(ErosionState st, ErosionParameters p, int i, int r, double d) {
            double base = (st.flags[r] & NodeFlags.BASE) != 0 ? st.z[r] : st.z0[r];
            double own = (st.z0[i] - base) / d;
            return Math.max(own, Math.min(p.inheritedSlopeFactor * own, p.cliffSlope));
        }
    }

    /** One reusable scratch column per independent routing chunk, never shared across workers. */
    static final class Profile {
        private final CutTime mode;

        Profile() { this(CUT_TIME); }

        Profile(CutTime mode) { this.mode = mode; }

        private final NativeStrata.Column column = new NativeStrata.Column();
        private int top;
        private double stoneSlope;
        double bottom;
        double factor;
        double slope;
        boolean hard;
        int material;
        int crossings;

        void load(Geology geology, ErosionState st, int i) {
            var grid = st.lattice;
            int x = (int) Math.round(st.epochOriginX + i % grid.width * grid.spacing);
            int z = (int) Math.round(st.epochOriginZ + i / grid.width * grid.spacing);
            top = (int) Math.floor(geology.raw[i]);
            geology.sampler.column(x, z, top, column);
            stoneSlope = st.criticalSlopeAt(i);
        }

        /** No layer {@code depth} blocks under the native surface at i has a gentler grade. Needs no loaded column. */
        static double gentlest(ErosionState st, int i, double depth) {
            return depth < 2 ? Geology.LOOSE_SLOPE
                : Math.min(Geology.LOOSE_SLOPE, Math.min(st.criticalSlopeAt(i), Geology.HARD_SLOPE));
        }

        // Invert the layer integral from the foot upwards. The moving datum translates
        // the frozen column; a contact reached from below enters the shallower layer.
        double bankRise(double depth, double run) {
            double start = depth;
            for (int k = column.layerCount() - 1; k >= 0 && depth > 2.0; k--) {
                double upper = k == 0 ? 2.0 : Math.max(2.0, (double) top - column.boundary(k - 1));
                if (upper >= depth) continue;
                int kind = column.materialAt(k).kind();
                double grade = kind == 0 ? Geology.LOOSE_SLOPE : kind == 1 ? stoneSlope : Geology.HARD_SLOPE;
                double required = (depth - upper) / grade;
                if (run <= required) return start - depth + run * grade;
                depth = upper;
                run -= required;
            }
            return start - depth + run * Geology.LOOSE_SLOPE;
        }

        static double threshold(ErosionParameters p, double k) {
            double ks = p.streamPowerThreshold;
            if (p.thresholdRockExponent != 0.0) ks /= p.thresholdRockExponent == 1.0 ? k : Math.sqrt(k);
            return ks;
        }

        void at(double depth) {
            // A boundary belongs to the lower layer. Alluvium is accounted separately.
            int y = top - (int) Math.floor(depth);
            int kind = depth < 2 ? 0 : column.kind(y);
            int lower = depth < 2 ? top - 2 : column.lower(y);
            // Adjacent materials with identical mechanics must not restart the implicit time step.
            while (lower != Integer.MIN_VALUE && column.kind(lower) == kind) lower = column.lower(lower);
            bottom = (double) top - lower;
            material = kind;
            hard = kind == 2;
            factor = kind == 0 ? 1.0 : kind == 1 ? Geology.STONE_RATE : Geology.HARD_RATE;
            slope = kind == 0 ? Geology.LOOSE_SLOPE : kind == 1 ? stoneSlope : Geology.HARD_SLOPE;
        }

        double cut(ErosionParameters p, double base, double z, double receiver, double k0, double sqrtArea,
                   double distance, double cover, double relativeRate) {
            return cut(p, base, z, receiver, k0, sqrtArea, distance, cover, relativeRate, p.incisionPerStep(), null);
        }

        double cut(ErosionParameters p, double base, double z, double receiver, double k0, double sqrtArea,
                   double distance, double cover, double relativeRate, double kdt, CutReceipt receipt) {
            double time = 1.0;
            while (time > 0) {
                at(base - z);
                double k = k0 * factor;
                double goal = receiver + threshold(p, k) * distance / sqrtArea;
                double f = kdt * k * sqrtArea / distance;
                if (p.softIncisionCap && Double.isFinite(p.maxIncision)) {
                    f *= Math.max(0.0, 1.0 - (base - z) / p.maxIncision);
                }
                double boundary = base - bottom;
                if (mode == CutTime.EXACT && cover > 0.0) f *= relativeRate;
                if (z <= goal || f <= 0.0) {
                    if (receipt != null) receipt.segment(material, cover > 0, z, z, boundary, k, goal, f,
                        cover, time, z <= goal ? CutReceipt.Exit.THRESHOLD : CutReceipt.Exit.RATE_ZERO);
                    break;
                }
                if (mode == CutTime.EXACT) {
                    // The receiver, local kdt and head contribution are fixed for this edge.
                    // Renew the depth factor on reaching either the rock contact or the end of cover.
                    boolean mobile = cover > 0;
                    boolean contact = !mobile || z - boundary <= cover;
                    double target = contact ? boundary : z - cover;
                    double until = target > goal
                        ? StrictMath.log1p((z - target) / (target - goal)) / f : Double.POSITIVE_INFINITY;
                    if (until > time) {
                        double end = Math.max(Math.max(target, goal), z + (z - goal) * StrictMath.expm1(-f * time));
                        if (receipt != null) receipt.segment(material, mobile, z, end, boundary, k, goal, f,
                            cover, 0, CutReceipt.Exit.STEP_END);
                        return end;
                    }
                    time -= until;
                    if (receipt != null) receipt.segment(material, mobile, z, target, boundary, k, goal, f,
                        cover, time, contact ? CutReceipt.Exit.CONTACT : CutReceipt.Exit.COVER_SPENT);
                    cover = contact ? Math.max(0, cover - (z - target)) : 0;
                    if (contact) crossings++;
                    z = target;
                    continue;
                }
                if (cover > 0.0) {
                    double fs = f * time * relativeRate;
                    double zs = (z + fs * goal) / (1.0 + fs);
                    double amount = Math.min(cover, z - boundary);
                    if (z - zs <= amount) {
                        if (receipt != null) receipt.segment(material, true, z, zs, boundary, k, goal,
                            f * relativeRate, cover, 0, CutReceipt.Exit.STEP_END);
                        return zs;
                    }
                    if (z - boundary <= cover) {
                        // Solve the same implicit contact equation as for exposed
                        // rock, at the mobile rate, before changing materials.
                        time -= amount / (f * relativeRate * (boundary - goal));
                        if (receipt != null) receipt.segment(material, true, z, boundary, boundary, k, goal,
                            f * relativeRate, cover, time, CutReceipt.Exit.CONTACT);
                        cover -= amount;
                        z = boundary;
                        crossings++;
                        continue;
                    }
                    // Exhaustion within one material keeps the legacy cover
                    // partition: equal rates then reproduce one Euler step.
                    time *= 1.0 - amount / (z - zs);
                    if (receipt != null) receipt.segment(material, true, z, z - amount, boundary, k, goal,
                        f * relativeRate, cover, time, CutReceipt.Exit.COVER_SPENT);
                    cover = 0;
                    z -= amount;
                }
                double fr = f * time;
                double proposed = (z + fr * goal) / (1.0 + fr);
                if (proposed >= boundary) {
                    if (receipt != null) receipt.segment(material, false, z, proposed, boundary, k, goal, f,
                        cover, 0, CutReceipt.Exit.STEP_END);
                    return proposed;
                }
                // Solve b=(z+t*f*goal)/(1+t*f) for the time spent reaching the interface.
                time -= (z - boundary) / (f * (boundary - goal));
                if (receipt != null) receipt.segment(material, false, z, boundary, boundary, k, goal, f,
                    cover, time, CutReceipt.Exit.CONTACT);
                z = boundary;
                crossings++;
            }
            return z;
        }

        float limit(double base, float z, double receiver, double distance, double inherited) {
            while (true) {
                at(base - z);
                double wall = receiver + Math.max(inherited, slope) * distance;
                if (z <= wall) return z;
                double boundary = base - bottom;
                // at() assigns equality to the lower material. A double
                // slightly above the contact can still land on it in storage.
                float stored = (float) wall;
                if (wall > boundary && stored > boundary) return stored;
                float next = (float) boundary;
                if (next > boundary) next = Math.nextDown(next);
                z = next;
            }
        }
    }

    private StreamPowerIncision() {
    }

    static float bounded(ErosionState st, ErosionParameters p, int i, double grade, float current) {
        if (p.maxIncision < Double.POSITIVE_INFINITY) grade = Math.max(grade, Math.min(current, st.z0[i] - p.maxIncision));
        return st.floorAt(i, (float) grade, current);
    }

    /** Downstream boundary for the gorge survey. Samples only the candidate trunk, without booking any excavation. */
    static java.util.function.IntToDoubleFunction projected(ErosionState st, FlowRouting flow, ErosionParameters p) {
        var pass = new Pass(st, flow, p, null, null, null);
        return i -> {
            int r = flow.receiver[i];
            double d = st.lattice.distance[flow.direction[i]], zr = st.z[r], zi = st.z[i];
            double grade = zi;
            if (flow.area[i] >= p.channelHeadArea) grade = pass.uniform(i, d, zr, zi);
            float y = bounded(st, p, i, grade, (float) zi);
            y = (float) Math.min(y, zr + st.slopeLimit(i, r, d, p) * d);
            return y <= zr ? Math.min(zi, zr + p.epsilon) : y;
        };
    }

    public static Report apply(ErosionState st, FlowRouting routing, ErosionParameters p, Report report, RowParallel parallel) {
        return apply(st, routing, p, report, parallel, null, null);
    }

    static Report apply(ErosionState st, FlowRouting routing, ErosionParameters p, Report report, RowParallel parallel,
                        BankCapacity capacity) {
        return apply(st, routing, p, report, parallel, capacity, null);
    }

    static Report apply(ErosionState st, FlowRouting routing, ErosionParameters p, Report report, RowParallel parallel,
                        BankCapacity capacity, Geology geology) {
        apply(st, routing, p, report, parallel, null, capacity, geology);
        return report;
    }

    static int apply(ErosionState st, FlowRouting routing, ErosionParameters p, Report report,
                     RowParallel parallel, LakeEvolution witness) {
        return apply(st, routing, p, report, parallel, witness, null, null);
    }

    static int apply(ErosionState st, FlowRouting routing, ErosionParameters p, Report report,
                     RowParallel parallel, LakeEvolution witness, BankCapacity capacity, Geology geology) {
        int chunks = routing.chunkCount;
        boolean trial = geology != null && geology.trial != null;
        if (trial) geology.trial.begin(chunks);
        var pass = new Pass(st, routing, p, capacity, geology, witness == null ? null : witness.scratchNodes());
        var ranges = new ArrayList<Cut>();
        BasinCuts.Range work = (chunk, from, to) -> {
            if (from == to) return;
            Cut cut = pass.run(chunk, from, to);
            synchronized (ranges) { ranges.add(cut); }
        };
        // Great basins are shared out only where the order of the sums cannot show.
        if (capacity != null && !trial && capacity.exactSums()) routing.cuts.downstreamFirst(routing, parallel, work);
        else parallel.forTasks(chunks, c -> work.run(c, routing.chunkStart[c], routing.chunkStart[c + 1]));
        ranges.sort(Comparator.comparingInt(cut -> cut.from));
        boolean measure = geology != null && geology.metrics;
        if (measure) {
            geology.cpuNs = 0;
            geology.crossings = 0;
            geology.collapse = 0;
        }
        // Partial results combine in chunk order, so the report is the same for any thread count.
        int count = 0;
        double vol = 0.0;
        for (int at = 0; at < ranges.size(); ) {
            Cut sum = ranges.get(at);
            count = pass.compact(sum, count);
            while (++at < ranges.size() && ranges.get(at).chunk == sum.chunk) {
                count = pass.compact(ranges.get(at), count);
                sum.add(ranges.get(at));
            }
            report.maxDrop = Math.max(report.maxDrop, sum.maxDrop);
            vol += sum.volume;
            if (measure) {
                geology.cpuNs += sum.cpuNs;
                if (sum.times != null) geology.cutTotals.add(sum.times);
                geology.crossings += sum.profile.crossings;
                geology.collapse += sum.collapse * st.lattice.cellArea();
            }
            report.limitedNodes += sum.limited;
            if (capacity != null) capacity.count(sum.clipped, sum.retained);
        }
        report.incisedVolume += vol * st.lattice.cellArea();
        return count;
    }

    /** What one range of the stack gave. Heights and their sums in blocks. */
    private static final class Cut {
        final int chunk, from;
        final Profile profile;
        CutReceipt.Totals times;
        double maxDrop, volume, retained, collapse, stepRate;
        int limited, clipped, sites;
        long cpuNs;
        /** The node whose rock column the profile holds. */
        int loaded = -1;

        Cut(int chunk, int from, Profile profile) {
            this.chunk = chunk;
            this.from = from;
            this.profile = profile;
        }

        void add(Cut other) {
            maxDrop = Math.max(maxDrop, other.maxDrop);
            volume += other.volume;
            retained += other.retained;
            collapse += other.collapse;
            limited += other.limited;
            clipped += other.clipped;
            cpuNs += other.cpuNs;
            if (profile != null) profile.crossings += other.profile.crossings;
            if (times == null) times = other.times;
            else if (other.times != null) times.add(other.times);
        }
    }

    /** One incision over ranges of the stack. The steps of a node are methods of their own, which the compiler gets ready sooner. */
    private static final class Pass {
        private final ErosionState st;
        private final FlowRouting routing;
        private final ErosionParameters p;
        private final BankCapacity capacity;
        private final Geology geology;
        private final int[] sites;
        private final RegularPoll poll;
        private final Round6Contracts.DriverFields drivers;
        private final double kdt;
        private final boolean measure;

        Pass(ErosionState st, FlowRouting routing, ErosionParameters p, BankCapacity capacity, Geology geology, int[] sites) {
            this.st = st;
            this.routing = routing;
            this.p = p;
            this.capacity = capacity;
            this.geology = geology;
            this.sites = sites;
            // Never wait for admission from an active lane, including a coordinator running inline.
            poll = new RegularPoll(st.epochWriteMask == null ? SolveControl.NONE : st.epochWriteMask.epochControl());
            drivers = st.epochWriteMask == null ? null : st.epochDrivers;
            kdt = p.incisionPerStep();
            measure = geology != null && geology.metrics;
        }

        Cut run(int chunk, int from, int to) {
            long start = measure ? Geology.cpu() : -1;
            var cut = new Cut(chunk, from, geology == null ? null : new Profile());
            var trial = geology == null || geology.trial == null ? null : geology.trial.chunk(chunk);
            for (int q = from; q < to; q++) {
                if ((q & 4095) == 0) poll.check();
                int i = routing.stack[q];
                if ((st.flags[i] & NodeFlags.FIXED) != 0) {
                    // The original loop leaves lastDrop intact on fixed nodes.
                    if (sites != null && st.lastDrop.get(i) > 0) sites[from + cut.sites++] = i;
                } else if (st.epochLandAllowed(i)) {
                    lower(i, routing.receiver[i], cut, trial);
                } else {
                    st.lastDrop.set(i, 0f);
                }
            }
            if (measure) cut.cpuNs = start < 0 ? -1 : Geology.cpu() - start;
            return cut;
        }

        int compact(Cut cut, int count) {
            if (cut.sites != 0) System.arraycopy(sites, cut.from, sites, count, cut.sites);
            return count + cut.sites;
        }

        private void lower(int i, int r, Cut cut, KnickpointTrial.Chunk trial) {
            double d = st.lattice.distance[routing.direction[i]];
            double zr = st.z[r], zi = st.z[i], zNew = zi;
            boolean channel = routing.area[i] >= p.channelHeadArea;
            CutReceipt receipt = geology == null || geology.trace == null ? null : geology.trace.select(i);
            cut.stepRate = kdt;
            int gorge = st.gorges == null ? -1 : st.gorges.index(i);
            if (st.gorges != null && (st.flags[i] & NodeFlags.LAKE_OUTLET) != 0 && st.gorges.sill(i)) {
                st.lastDrop.set(i, 0);
                return;
            }
            if (gorge >= 0) zNew = st.gorges.height(gorge);
            else if (channel) zNew = geology == null ? uniform(i, d, zr, zi) : layered(i, r, d, zr, zi, cut, trial, receipt);
            double ordinary = zNew;
            // The slope limit comes after the lake floor: a sill undercut beyond its stable slope collapses and the lake
            // then drains through it at the next re-conditioning.
            float beforeSlope = bounded(st, p, i, zNew, (float) zi);
            float zf = gorge >= 0 ? beforeSlope : limit(i, r, d, zr, beforeSlope, cut), afterSlope = zf;
            // A restored shoulder can meet the height of its first unedited donor. Continue the
            // strict D8 grade up that link as well. The receiver is already final in this pass.
            if (zf <= zr) zf = st.gorges != null && (gorge >= 0 || zi <= zr)
                ? Math.nextUp((float) zr) : (float) Math.min(zi, zr + p.epsilon);
            // The receiver already reflects its accepted cross-section. Book
            // only the cut that fits both banks, including any proposed wall collapse.
            if (capacity != null && zf < capacity.minimum(i)) {
                cut.retained += (double) capacity.minimum(i) - zf;
                cut.clipped++;
                zf = capacity.minimum(i);
            }
            if (measure) cut.collapse += Math.max(0.0, (double) beforeSlope - zf);
            if (receipt != null && receipt.layers != null) geology.trace.accept(receipt, i, r, d, zi, ordinary, beforeSlope,
                afterSlope, capacity == null ? Double.NEGATIVE_INFINITY : capacity.minimum(i), zf, cut.stepRate);
            double drop = st.gorges != null && zf > zi ? 0 : zi - zf;
            st.lastDrop.set(i, (float) drop);
            if (sites != null && (float) drop > 0 && channel) sites[cut.from + cut.sites++] = i;
            if (drop > cut.maxDrop) cut.maxDrop = drop;
            cut.volume += drop;
            st.z[i] = zf;
            if (st.supply != null && drop > 0.0) st.supply.add(i, (float) drop);
            st.takeAlluvium(i, drop);
        }

        private double threshold(int i, double d, double zr, double sqrtA) {
            // Resistant rock needs more stream power before it erodes: ks_i = ks / kRock^e (e = 1 by default, 0 = DESIGN).
            double ks = p.streamPowerThreshold, exponent = p.thresholdRockExponent;
            double ksi = exponent == 0.0 ? ks : (exponent == 1.0 ? ks / st.kRock[i] : ks / Math.sqrt(st.kRock[i]));
            return zr + ksi * d / sqrtA;
        }

        // Supply controls detachment of the existing cover. The rock retains its own rate once exposed.
        private double coverRate(int i) {
            return drivers == null ? p.coverRatio
                : 1.0 + (p.coverRatio - 1.0) * (0.5 + 0.5 * Math.clamp(drivers.sedimentSupply(i), 0f, 1f));
        }

        private double layered(int i, int r, double d, double zr, double zi, Cut cut, KnickpointTrial.Chunk trial, CutReceipt receipt) {
            double sqrtA = Math.sqrt(routing.area[i]), floor = threshold(i, d, zr, sqrtA), zNew = zi;
            if (trial != null && receipt == null) {
                receipt = trial.scalar;
                receipt.resetClock();
            }
            if (zi > floor || receipt != null) {
                load(i, cut);
                double h = st.alluvium == null ? 0.0 : st.alluvium[i];
                double rate = h <= 0.0 ? p.coverRatio : coverRate(i);
                if (st.regularEvolution) cut.stepRate = regularRate(kdt, routing.area[i], (zi - zr) / d, p);
                if (measure && cut.times == null) cut.times = new CutReceipt.Totals();
                CutReceipt clock = receipt != null || cut.times == null ? receipt : cut.times.clock();
                long start = cut.times == null ? -1 : cut.times.cpu();
                double ordinary = cut.profile.cut(p, st.z0[i], zi, zr, st.kRock[i], sqrtA, d, h, rate, cut.stepRate, clock);
                if (cut.times != null) cut.times.record(clock, start);
                if (zi > floor) zNew = ordinary;
            }
            if (trial != null) {
                long start = Geology.cpu();
                trial.visit(st, routing, p, i, r, d, zNew, cut.stepRate, cut.profile, receipt);
                trial.cpu += Geology.cpu() - start;
            }
            return zNew;
        }

        private double uniform(int i, double d, double zr, double zi) {
            double sqrtA = Math.sqrt(routing.area[i]), floor = threshold(i, d, zr, sqrtA);
            if (!(zi > floor)) return zi;
            double localK = st.regularEvolution ? regularRate(kdt, routing.area[i], (zi - zr) / d, p) : kdt;
            double f = localK * st.kRock[i] * sqrtA / d;
            // Soft cap: erosion fades as the cut nears maxIncision, so a reach does not grade flat and stop dead at the cap.
            if (p.softIncisionCap && p.maxIncision < Double.POSITIVE_INFINITY) {
                f *= Math.max(0.0, 1.0 - (st.z0[i] - zi) / p.maxIncision);
            }
            double h = st.alluvium == null ? 0.0 : st.alluvium[i];
            if (!(h > 0.0)) return (zi + f * floor) / (1.0 + f);
            double fs = f * coverRate(i);
            double zs = (zi + fs * floor) / (1.0 + fs);
            if (zi - zs <= h) return zs;
            double fr = f * (1.0 - h / (zi - zs));
            return (zi - h + fr * floor) / (1.0 + fr);
        }

        private float limit(int i, int r, double d, double zr, float zf, Cut cut) {
            if (geology == null) {
                double wall = zr + st.slopeLimit(i, r, d, p) * d;
                if (!(zf > wall)) return zf;
                cut.limited++;
                return (float) wall;
            }
            double inherited = Geology.inherited(st, p, i, r, d);
            // Under the gentlest wall the node is under the wall of its layer, too. Most dry nodes need no column.
            if (zf <= zr + Math.max(inherited, Profile.gentlest(st, i, (double) st.z0[i] - zf)) * d) return zf;
            load(i, cut);
            float limited = cut.profile.limit(st.z0[i], zf, zr, d, inherited);
            if (limited < zf) cut.limited++;
            return limited;
        }

        private void load(int i, Cut cut) {
            if (cut.loaded == i) return;
            cut.profile.load(geology, st, i);
            cut.loaded = i;
        }
    }
}
