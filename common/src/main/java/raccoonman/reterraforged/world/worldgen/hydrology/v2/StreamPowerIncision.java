package raccoonman.reterraforged.world.worldgen.hydrology.v2;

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
            stoneSlope = st.criticalSlope[i];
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
        int[] sites = witness == null ? null : witness.scratchNodes();
        int[] lengths = witness == null ? null : witness.scratchLengths();
        int chunks = routing.chunkCount;
        boolean measure = geology != null && geology.metrics;
        long[] cpu = measure ? new long[chunks] : null;
        CutReceipt.Totals[] times = measure ? new CutReceipt.Totals[chunks] : null;
        double[] collapse = measure ? new double[chunks] : null;
        int[] crossed = measure ? new int[chunks] : null;
        double[] maxDrop = new double[chunks];
        double[] volume = new double[chunks];
        int[] limited = new int[chunks];
        double[] retained = capacity == null ? null : new double[chunks];
        int[] clipped = capacity == null ? null : new int[chunks];
        if (geology != null && geology.trial != null) geology.trial.begin(chunks);
        // A single catchment can occupy the entire stack. Never wait for
        // admission from an active lane, including a coordinator running inline.
        var poll = new RegularPoll(st.epochWriteMask == null ? SolveControl.NONE : st.epochWriteMask.epochControl());
        parallel.forTasks(chunks, c -> {
            long start = measure ? Geology.cpu() : -1;
            applyRange(st, routing, p, c, maxDrop, volume, limited, capacity, retained, clipped, geology, collapse, crossed,
                sites, lengths, times, poll);
            if (measure) cpu[c] = start < 0 ? -1 : Geology.cpu() - start;
        });
        if (measure) {
            geology.cpuNs = 0;
            geology.crossings = 0;
            geology.collapse = 0;
        }
        // Partial results combine in chunk order, so the report is the same for any thread count.
        int count = 0;
        double vol = 0.0;
        for (int c = 0; c < chunks; c++) {
            report.maxDrop = Math.max(report.maxDrop, maxDrop[c]);
            vol += volume[c];
            if (measure) {
                geology.cpuNs += cpu[c];
                if (times[c] != null) geology.cutTotals.add(times[c]);
                geology.crossings += crossed[c];
                geology.collapse += collapse[c] * st.lattice.cellArea();
            }
            report.limitedNodes += limited[c];
            if (sites != null && lengths[c] != 0) {
                System.arraycopy(sites, routing.chunkStart[c], sites, count, lengths[c]);
                count += lengths[c];
            }
            if (capacity != null) capacity.count(clipped[c], retained[c]);
        }
        report.incisedVolume += vol * st.lattice.cellArea();
        return count;
    }

    private static void applyRange(ErosionState st, FlowRouting routing, ErosionParameters p, int chunk,
                                   double[] maxDropOut, double[] volumeOut, int[] limitedOut, BankCapacity capacity,
                                   double[] retained, int[] clipped, Geology geology, double[] collapse, int[] crossed,
                                   int[] sites, int[] lengths, CutReceipt.Totals[] times, RegularPoll poll) {
        Profile profile = geology == null ? null : new Profile();
        CutReceipt.Totals cuts = null;
        var trace = geology == null ? null : geology.trace;
        var trial = geology == null || geology.trial == null ? null : geology.trial.chunk(chunk);
        float[] z = st.z;
        float[] z0 = st.z0;
        float[] kRock = st.kRock;
        float[] lastDrop = st.lastDrop;
        byte[] flags = st.flags;
        int[] recv = routing.receiver;
        byte[] dir = routing.direction;
        float[] area = routing.area;
        int[] stack = routing.stack;
        double[] dist = st.lattice.distance;
        double kdt = p.incisionPerStep();
        double ks = p.streamPowerThreshold;
        double rockExponent = p.thresholdRockExponent;
        double headArea = p.channelHeadArea;
        double maxIncision = p.maxIncision;
        boolean capped = maxIncision < Double.POSITIVE_INFINITY;
        boolean softCap = capped && p.softIncisionCap;
        float eps = p.epsilon;
        float[] alluvium = st.alluvium;
        float[] supply = st.supply;
        var drivers = st.epochWriteMask == null ? null : st.epochDrivers;
        double cover = p.coverRatio;
        double maxDrop = 0.0;
        double volume = 0.0;
        int limited = 0, put = routing.chunkStart[chunk];

        for (int q = routing.chunkStart[chunk], e = routing.chunkStart[chunk + 1]; q < e; q++) {
            if ((q & 4095) == 0) poll.check();
            int i = stack[q];
            if ((flags[i] & NodeFlags.FIXED) != 0) {
                // The original loop leaves lastDrop intact on fixed nodes.
                if (sites != null && lastDrop[i] > 0) sites[put++] = i;
                continue;
            }
            if (!st.epochLandAllowed(i)) {
                lastDrop[i] = 0f;
                continue;
            }
            int r = recv[i];
            double d = dist[dir[i]];
            double zr = z[r];
            double zi = z[i];
            double sqrtA = Math.sqrt(area[i]);
            // Resistant rock needs more stream power before it erodes: ks_i = ks / kRock^e (e = 1 by default, 0 = DESIGN).
            double ksi = rockExponent == 0.0 ? ks : (rockExponent == 1.0 ? ks / kRock[i] : ks / Math.sqrt(kRock[i]));
            double floor = zr + ksi * d / sqrtA;
            double zNew = zi;
            CutReceipt receipt = trace == null ? null : trace.select(i);
            boolean observe = trial != null && area[i] >= headArea;
            if (observe && receipt == null) {
                receipt = trial.scalar;
                receipt.resetClock();
            }
            double stepRate = kdt;
            if (profile != null) {
                profile.load(geology, st, i);
                if ((zi > floor || receipt != null) && area[i] >= headArea) {
                    double h = alluvium == null ? 0.0 : alluvium[i];
                    double rate = h <= 0.0 || drivers == null ? cover
                        : 1.0 + (cover - 1.0) * (0.5 + 0.5 * Math.clamp(drivers.sedimentSupply(i), 0f, 1f));
                    stepRate = st.regularEvolution ? regularRate(kdt, area[i], (zi - zr) / d, p) : kdt;
                    if (times != null && cuts == null) cuts = times[chunk] = new CutReceipt.Totals();
                    CutReceipt clock = receipt != null || cuts == null ? receipt : cuts.clock();
                    long start = cuts == null ? -1 : cuts.cpu();
                    double ordinary = profile.cut(p, z0[i], zi, zr, kRock[i], sqrtA, d, h, rate, stepRate, clock);
                    if (cuts != null) cuts.record(clock, start);
                    if (zi > floor) zNew = ordinary;
                }
            } else if (zi > floor && area[i] >= headArea) {
                double localK = st.regularEvolution ? regularRate(kdt, area[i], (zi - zr) / d, p) : kdt;
                double f = localK * kRock[i] * sqrtA / d;

                // Soft cap: erosion fades as the cut nears maxIncision, so a reach does not grade flat and stop dead at the cap.
                if (softCap) f *= Math.max(0.0, 1.0 - (z0[i] - zi) / maxIncision);
                double h = alluvium == null ? 0.0 : alluvium[i];
                if (h > 0.0) {
                    // Supply controls detachment of the existing cover. The rock retains its own rate once exposed.
                    double relativeRate = drivers == null ? cover
                        : 1.0 + (cover - 1.0) * (0.5 + 0.5 * Math.clamp(drivers.sedimentSupply(i), 0f, 1f));
                    double fs = f * relativeRate;
                    double zs = (zi + fs * floor) / (1.0 + fs);
                    if (zi - zs <= h) {
                        zNew = zs;
                    } else {
                        double fr = f * (1.0 - h / (zi - zs));
                        zNew = (zi - h + fr * floor) / (1.0 + fr);
                    }
                } else {
                    zNew = (zi + f * floor) / (1.0 + f);
                }
            }
            if (observe) {
                long start = Geology.cpu();
                trial.visit(st, routing, p, i, r, d, zNew, stepRate, profile, receipt);
                trial.cpu += Geology.cpu() - start;
            }
            double ordinary = zNew;
            if (capped) zNew = Math.max(zNew, Math.min(zi, z0[i] - maxIncision));
            float zf = st.floorAt(i, (float) zNew, (float) zi);
            // The slope limit comes after the lake floor: a sill undercut beyond its stable slope collapses and the lake
            // then drains through it at the next re-conditioning.
            float beforeSlope = zf;
            if (profile != null) {
                zf = profile.limit(z0[i], zf, zr, d, Geology.inherited(st, p, i, r, d));
                if (zf < beforeSlope) limited++;
            } else {
                double wall = zr + st.slopeLimit(i, r, d, p) * d;
                if (zf > wall) {
                    zf = (float) wall;
                    limited++;
                }
            }
            float afterSlope = zf;
            if (zf <= zr) zf = (float) Math.min(zi, zr + eps);
            // The receiver already reflects its accepted cross-section. Book
            // only the cut that fits both banks, including any proposed wall collapse.
            if (capacity != null && zf < capacity.minimum(i)) {
                retained[chunk] += (double) capacity.minimum(i) - zf;
                clipped[chunk]++;
                zf = capacity.minimum(i);
            }
            if (collapse != null) collapse[chunk] += Math.max(0.0, (double) beforeSlope - zf);
            if (receipt != null && receipt.layers != null) trace.accept(receipt, i, r, d, zi, ordinary, beforeSlope, afterSlope,
                capacity == null ? Double.NEGATIVE_INFINITY : capacity.minimum(i), zf, stepRate);
            double drop = zi - zf;
            lastDrop[i] = (float) drop;
            if (sites != null && lastDrop[i] > 0 && !(area[i] < headArea)) sites[put++] = i;
            if (drop > maxDrop) maxDrop = drop;
            volume += drop;
            z[i] = zf;
            if (supply != null && drop > 0.0) supply[i] += (float) drop;
            st.takeAlluvium(i, drop);
        }
        if (lengths != null) lengths[chunk] = put - routing.chunkStart[chunk];
        if (crossed != null) crossed[chunk] = profile.crossings;
        maxDropOut[chunk] = maxDrop;
        volumeOut[chunk] = volume;
        limitedOut[chunk] = limited;
    }
}
