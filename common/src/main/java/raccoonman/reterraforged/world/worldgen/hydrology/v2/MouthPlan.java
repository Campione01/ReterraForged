package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.function.LongConsumer;

/** Low coasts left after the deltas have been laid. Only the coordinator asks for ownership and publishes cells. */
final class MouthPlan {
    private static final boolean METRICS = Boolean.getBoolean("rtf.fluvial.memoryMetrics");
    static final double ESTUARY = 12;
    private static final double FLATS = 20, SPIT_LIMIT = 40;
    private static final double LOW_SHORE = 3, STEEP = 0.04;
    /** A coast that lies back by so many widths on both sides counts as lying across the river. */
    private static final double SQUARE_COAST = 0.2;
    /** Blocks between two looks at the level of a river. */
    static final double TIDE_STEP = 2;
    /** So many widths of river level with the sea open a funnel to its full width. */
    private static final double FULL_FUNNEL = 4;
    /** Widths over which the bank of a funnel gives way to the shore beyond its end, and over which it leads back to a shore that goes on. */
    private static final double RUN_OUT = 0.84, TO_SHORE = 2.5;
    private static final int CELL = DeltaColumns.CELL;
    private static final int KIND_SHIFT = 6;
    // Eight widths, at most 1.6 beyond the river's end, both end radii (2.58 and at most 0.67 widths), the outward swing and the flood rings.
    // The longer coastal arm is only for mouths up to 40 wide.
    private static final double MOST_BEYOND = 1.6;
    private static final int MAX_SIDE = (int) Math.ceil((11.5 + MOST_BEYOND) * WidthLaw.MAX_WIDTH_BLOCKS) + 16;
    private static final int DRY = 1, WET = 2, SEA_EDGE = 4, KEEP = 8, ATTACHED = 16, BEFORE = 32, AFTER = 64;
    private static final byte OWN = Byte.MIN_VALUE;

    private enum Shape { BEACH, MARSH, FUNNEL, LAGOON }

    /** Coastal strip in the local frame of the outlet. The river itself can turn beyond either side. */
    private record Extent(double inland, double offshore, double side) {
        static Extent of(double width, Shape shape) {
            if (shape == Shape.BEACH) return new Extent(Math.max(16, 3.0 * width), Math.max(8, width), Math.max(12, 2.3 * width));
            if (shape == Shape.MARSH) {
                double depth = marshDepth(width);
                return new Extent(1.8 * depth, 0.85 * depth, 1.8 * depth);
            }
            if (shape == Shape.LAGOON) return new Extent(1.5 * width, 4 * width, 4.4 * width);
            return new Extent(0, 0.8 * width, 1.6 * width);
        }

        long cells(double opposite) {
            // Every touched cell lies inside this rectangle enlarged by one cell diagonal all round.
            double both = 2 * Math.sqrt(2) * CELL;
            return (long) Math.ceil((inland + offshore + both) * (side + opposite + both) / DeltaColumns.COLUMNS);
        }
    }

    static long maxCells(RiverDeltas.Rivers rivers, boolean moving) {
        long count = 0;
        for (int s = 0; s < rivers.outlet().length; s++) {
            if (rivers.outlet()[s] < 0) continue;
            double w = rivers.width()[s];
            if (w < ESTUARY) {
                var marsh = Extent.of(w, Shape.MARSH);
                count += marsh.cells(marsh.side);
                continue;
            }
            // Sweeping a disk along a bent line adds at most its diameter times the length of each segment.
            double r = (0.5 + flare(w) + MouthPlanTrace.BANK_NOISE + spread(w) + MouthPlanTrace.FLAT_NOISE) * w
                + MouthPlanTrace.outward(w, moving) + Math.sqrt(2) * CELL;
            double length = (MouthPlanTrace.MAX_LENGTH + (moving ? MOST_BEYOND : 0)) * w;
            count += (long) Math.ceil(r * (Math.PI * r + 2 * length) / DeltaColumns.COLUMNS);
            if (w <= SPIT_LIMIT) count += Extent.of(w, Shape.LAGOON).cells(MouthSpit.FAR_SIDE * w);
        }
        return count;
    }

    private static double marshDepth(double width) { return 25 + 2 * width; }

    static short marshFlat(double height, double wave, double blend) {
        double change = Math.clamp(1.11 + 0.075 * wave - height, -2, DeltaColumns.DRY_RISE) * blend;
        if (change < -0.03) return DeltaColumns.encode(DeltaColumns.LOWERED, height + change);
        if (change > 0.03) return DeltaColumns.encode(DeltaColumns.RAISED, height + change);
        return 0;
    }

    private static double flare(double width) { return width >= FLATS ? 0.74 : 0.48; }
    private static double spread(double width) { return width >= FLATS ? 1.10 : 0.64; }

    /** The batch, one window being surveyed and the mask of outlets already taken by deltas. */
    static long workBytes(int lanes, int streams, HeapRegions regions) {
        return 16384L * (lanes + 1) + RiverWork.bytes(lanes) + 3 * regions.array(Long.BYTES * Math.ceilDiv((long) streams, Long.SIZE));
    }

    private final HydrologyInput in;
    private final FluvialReader reader;
    private final DeltaMouths mouths;
    private final Q4PlacementGate.RillIndex kept;
    private final DeltaColumns.Builder deltas;
    private final Counts counts = new Counts();
    private final ChannelVectors vectors;
    private final MouthSurvey survey;
    /** Ends open on the lattice for which no window has been written. */
    private final BitSet bare = new BitSet();

    private MouthPlan(HydrologyInput in, StoredForm form, FluvialReader reader, DeltaColumns.Builder deltas,
                      DeltaMouths mouths, Q4PlacementGate.RillIndex kept, MouthSurvey survey) {
        this.survey = survey;
        this.in = in;
        this.vectors = form.vectors;
        this.reader = reader;
        this.deltas = deltas;
        this.mouths = mouths;
        this.kept = kept;
    }

    static void lay(HydrologyInput in, StoredForm form, FluvialReader reader, RiverDeltas.Rivers rivers, DeltaColumns.Builder deltas,
                    DeltaMouths mouths, Q4PlacementGate.RillIndex kept, BitSet built, RowParallel workers) {
        lay(in, form, reader, rivers, deltas, mouths, kept, built, workers, ignored -> {});
    }

    static void lay(HydrologyInput in, StoredForm form, FluvialReader reader, RiverDeltas.Rivers rivers, DeltaColumns.Builder deltas,
                    DeltaMouths mouths, Q4PlacementGate.RillIndex kept, BitSet built, RowParallel workers, LongConsumer reserve) {
        lay(in, form, reader, rivers, deltas, mouths, kept, built, workers, reserve, null);
    }

    static void lay(HydrologyInput in, StoredForm form, FluvialReader reader, RiverDeltas.Rivers rivers, DeltaColumns.Builder deltas,
                    DeltaMouths mouths, Q4PlacementGate.RillIndex kept, BitSet built, RowParallel workers, LongConsumer reserve,
                    MouthSurvey survey) {
        var plan = new MouthPlan(in, form, reader, deltas, mouths, kept, survey);
        var ocean = mouths.ocean();
        int blocked = 0, cuts = 0;
        long cpu = 0, start = deltas.bytes();
        var batch = new Window[workers.threads()];
        var regions = ErosionSolver.regions(in.control);
        long live = 0, granted = 0;
        int count = 0, pixels = 0;
        for (int s = 0; s < rivers.outlet().length; s++) {
            if (!eligible(form.vectors, rivers, built, s)) continue;
            in.control.check();
            int end = form.vectors.start[s + 1] - 1;
            double span = in.network.mouthFlare * rivers.width()[s];
            if (span >= ESTUARY && !form.vectors.isDry(s)
                    && !MouthReach.open(in, ocean, form.vectors.x[end], form.vectors.z[end], span)) {
                // The shore plan can reach the river through water too narrow for the coarse survey.
                if (count > 0) {
                    plan.flush(workers, batch, count);
                    pixels = count = 0;
                    live = 0;
                }
                blocked++;
                Window w = plan.window(s, rivers.width()[s]);
                reserve.accept(deltas.bytes() - start + (w == null ? 0 : w.bytes(regions)) + MouthCut.bytes(span));
                granted = 0;
                if (w != null) {
                    w.prepare();
                    w.plan();
                    if (METRICS) plan.counts.samples += w.samples;
                    if (w.reaches(Math.round(form.vectors.x[end]), Math.round(form.vectors.z[end]), ocean)) {
                        w.write();
                        continue;
                    }
                }
                long before = EvolutionMetrics.threadCpu();
                var cut = new MouthCut(in, reader, mouths, kept, deltas, s, span, ocean);
                boolean made = cut.lay(workers);
                if (made && survey != null && rivers.width()[s] >= ESTUARY) {
                    cut.deposit(survey, plan.sand(s, rivers.width()[s]));
                    survey.flared(s, span);
                }
                if (METRICS) System.err.println("RTF_MOUTH_END " + s + " " + form.vectors.x[end] + " " + form.vectors.z[end]
                    + " node=" + rivers.outlet()[s] + " width=" + span + " cut=" + made);
                if (!made) {
                    if (reader.rp.softWaters) {
                        reserve.accept(deltas.bytes() - start + (w == null ? 0 : w.bytes(regions)) + MouthCut.bytes(span)
                            + plan.ownCutBytes(s, regions));
                    }
                    if (plan.receives(s, w)) {
                        if (w != null && w.hasSea) w.write();
                        if (survey != null) survey.unresolved(s);
                    } else {
                        // A funnel in front of a dry end would be a basin of its own.
                        made = plan.ownCut(s, rivers.width()[s], ocean, workers);
                    }
                }
                if (made) cuts++;
                cpu += EvolutionMetrics.threadCpu() - before;
                continue;
            }
            Window w = plan.window(s, rivers.width()[s]);
            if (survey != null && span < ESTUARY) survey.unresolved(s);
            if (survey != null && rivers.width()[s] >= ESTUARY) {
                survey.add(s, rivers.width()[s], form.vectors.x[end], form.vectors.z[end],
                    DeltaMouths.heading(form.vectors, s, rivers.width()[s]), plan.sand(s, rivers.width()[s]), 0);
            }
            plan.bare.set(s);
            if (w == null) continue;
            // An earlier outlet reserves whole cells. Do not let another outlet read them before the commit.
            if (count == batch.length || pixels + w.size > MAX_SIDE * MAX_SIDE || w.overlaps(batch, count)) {
                plan.flush(workers, batch, count);
                pixels = count = 0;
                live = 0;
            }
            // Each prepared window keeps its own flags, arm widths, proposed floor and queue until the batch commits.
            live += w.bytes(regions);
            if (live > granted) {
                reserve.accept(live);
                granted = live;
            }
            w.prepare();
            batch[count++] = w;
            pixels += w.size;
        }
        if (count > 0) plan.flush(workers, batch, count);
        if (reader.rp.softWaters) {
            // The nodes of a coarse lattice can lie in the sea where the blocks between them are dry.
            for (int s = plan.bare.nextSetBit(0); s >= 0; s = plan.bare.nextSetBit(s + 1)) {
                in.control.check();
                reserve.accept(deltas.bytes() - start + plan.ownCutBytes(s, regions));
                if (plan.receives(s, null)) continue;
                if (survey != null) survey.withdraw(s);
                blocked++;
                if (plan.ownCut(s, rivers.width()[s], ocean, workers)) cuts++;
            }
            // No new bank can influence another mouth's choice of plan or cut.
            for (int s = 0; s < rivers.outlet().length; s++) {
                double width = rivers.width()[s], span = width * in.network.mouthFlare;
                if (MouthPassage.opening(width, in.network.mouthFlare) <= 0 || !eligible(form.vectors, rivers, built, s)) continue;
                int end = form.vectors.start[s + 1] - 1;
                if (form.vectors.width[end] >= span) continue;
                in.control.check();
                reserve.accept(deltas.bytes() - start + MouthPassage.bytes(width, span, regions));
                var passage = new MouthPassage(in, reader, mouths, kept, deltas, s, width);
                int added = passage.widen();
                if (METRICS) System.err.println("RTF_MOUTH_PASSAGE " + s + " width=" + width + " added=" + added
                    + " ocean=" + passage.outletDistance() + " wet=" + (passage.wetColumns() - added));
            }
        }
        if (METRICS) System.err.println("RTF_MOUTH_CUT blocked=" + blocked + " cuts=" + cuts + " cpuNs=" + cpu);
        if (METRICS) plan.counts.report();
    }

    private void flush(RowParallel workers, Window[] batch, int count) {
        RiverWork.longest(workers, count, count, i -> batch[i].size, (lane, i) -> batch[i].plan());
        for (int i = 0; i < count; i++) {
            if (METRICS) counts.samples += batch[i].samples;
            // In the order of the streams, whatever the batch: each sees the same windows before it.
            if (batch[i].hasSea && receives(batch[i].stream, batch[i])) {
                batch[i].write();
                bare.clear(batch[i].stream);
            }
            batch[i] = null;
        }
    }

    /** Whether this end touches water that can take the river up, with the arms its window would open. Brooks are not asked. */
    private boolean receives(int stream, Window window) {
        double width = vectors.width[vectors.start[stream + 1] - 1];
        return !reader.rp.softWaters || width < ESTUARY
            || new MouthWater(in, reader, deltas, stream, width, window == null ? null : window::opens).receivesRiver();
    }

    private long ownCutBytes(int stream, HeapRegions regions) {
        double width = vectors.width[vectors.start[stream + 1] - 1];
        return MouthWater.bytes(width, regions) + MouthCut.bytes(width);
    }

    /** The last way to the sea for an end on dry blocks. Without it the river narrows to its tip. */
    private boolean ownCut(int stream, double width, BitSet ocean, RowParallel workers) {
        var cut = MouthCut.ofRiver(in, reader, mouths, kept, deltas, stream, ocean);
        boolean made = cut.lay(workers);
        if (survey != null) {
            if (made) survey.breached(stream, vectors.width[vectors.start[stream + 1] - 1], cut.way());
            else survey.unresolved(stream);
            if (made && width >= ESTUARY) cut.deposit(survey, sand(stream, width));
        }
        int end = vectors.start[stream + 1] - 1;
        if (METRICS) System.err.println("RTF_MOUTH_DRY " + stream + " " + vectors.x[end] + " " + vectors.z[end]
            + " width=" + vectors.width[end] + " cut=" + made);
        return made;
    }

    static boolean eligible(ChannelVectors vectors, RiverDeltas.Rivers rivers, BitSet built, int s) {
        int node = rivers.outlet()[s];
        if (node < 0 || built.get(s) || vectors.end[s] != ChannelVectors.END_OCEAN
            || vectors.kind != null && vectors.kind[s] != ChannelVectors.KIND_ACTIVE
            || vectors.start[s + 1] - vectors.start[s] < 2 || !(rivers.width()[s] > 0)) return false;
        // Several streams can end at the same node. A delta on one of them owns the outlet.
        for (int d = built.nextSetBit(0); d >= 0; d = built.nextSetBit(d + 1)) {
            if (node == rivers.outlet()[d]) return false;
        }
        return true;
    }

    private Window window(int stream, double width) {
        var coast = coast(stream, width);
        if (coast == null) return null;
        // A mouth keeps its kind while its coast moves by a few blocks.
        double drift = drift(coast.x, coast.z, in.network.seed);
        Shape shape = width < ESTUARY ? (drift > -0.2 ? Shape.MARSH : Shape.BEACH) : Shape.FUNNEL;
        if (width <= SPIT_LIMIT) {
            double bay = Math.max(ESTUARY, width);
            var shore = MouthSpit.survey(coast, (x, z) -> base(x, z) - in.seaLevel, bay);
            if (shore != null && lowShore(shore, bay, 3)) {
                if (METRICS) counts.suitable++;
                if (Math.abs(drift) >= 1.0 / 3) {
                    if (METRICS) counts.chosen++;
                    return new Window(shore, width, stream, Shape.LAGOON, drift);
                }
            }
        }
        return lowShore(coast, width, 1) ? new Window(coast, width, stream, shape, drift) : null;
    }

    static double drift(int x, int z, int seed) {
        long key = (long) (x >> KIND_SHIFT) << 32 | z >> KIND_SHIFT & 0xffffffffL;
        return (DeltaNoise.mix(key ^ seed) >> 11) * 0x1.0p-52;
    }

    record Coast(int x, int z, double dx, double dz, int landVertex) {}

    /** Follow the stored extension back to the last crossing of the raw coast, even on a single long chord. */
    private Coast coast(int stream, double width) {
        int first = vectors.start[stream], end = vectors.start[stream + 1] - 1;
        int q = end;
        while (q > first && base(vectors.x[q], vectors.z[q]) < in.seaLevel) q--;
        double x = vectors.x[q], z = vectors.z[q];
        if (!(base(x, z) >= in.seaLevel)) return null;
        if (q < end) {
            double dx = vectors.x[q + 1] - x, dz = vectors.z[q + 1] - z;
            double land = 0, sea = 1;
            for (int step = 0; step < 12; step++) {
                double mid = 0.5 * (land + sea);
                if (base(x + mid * dx, z + mid * dz) >= in.seaLevel) land = mid;
                else sea = mid;
            }
            x += land * dx;
            z += land * dz;
        }
        int up = q;
        while (up > first && Math.hypot(x - vectors.x[up], z - vectors.z[up]) < 2.5 * width) up--;
        double dx = x - vectors.x[up], dz = z - vectors.z[up], length = Math.hypot(dx, dz);
        if (length < 1.0) return null;
        return new Coast((int) Math.round(x), (int) Math.round(z), dx / length, dz / length, q);
    }

    /**
     * One bank of a funnel. The coast seldom lies square across a river: on one side it can go on beside the outlet, and there the bank has
     * to run out into that shore.
     *
     * @param beyond blocks from the river's end out to where the bank meets the shore of its side, 0 for a coast that lies across
     * @param share  how much of the full opening the bank has there, 1 at most. Below 0 the shore lies before the river itself
     */
    record Shoulder(double beyond, double share) {
        static Shoulder across() { return new Shoulder(0, 1); }
    }

    /**
     * @param opens share of its full width by which the funnel opens
     * @param hand  1 for the right side looking down the river, else -1
     */
    private Shoulder shoulder(Coast coast, double width, double opens, int hand) {
        double full = flare(width) * width * opens, half = 0.5 * width, first = SQUARE_COAST * width;
        for (double out = first; ; out = Math.min(out + 2, full)) {
            double free = 0;
            while (free < half + full && base(coast.x + out * coast.dx - hand * free * coast.dz,
                coast.z + out * coast.dz + hand * free * coast.dx) < in.seaLevel) free++;
            if (free >= half + full) return out == first ? Shoulder.across() : new Shoulder(out, 1);
            if (out >= full) return new Shoulder(out, (free - half) / full);
        }
    }

    /**
     * How far up the tide comes in a river.
     *
     * @param from blocks from the head of the river to where the question begins
     * @return blocks from there up to where its water stands above the sea, {@code most} where that is farther
     */
    static double tidal(FluvialReader reader, int stream, double from, double most) {
        most = Math.min(most, from - reader.arcAt[reader.v.start[stream]]);
        for (double way = 0; way < most; way += TIDE_STEP) {
            int q = RiverEdges.segment(reader, stream, from - way);
            double level = reader.effectiveLevel(q, RiverEdges.fraction(reader, q, from - way));
            if (DeltaColumns.higher(level, reader.h.seaLevel, reader.rp)) return Math.max(0, way - TIDE_STEP);
        }
        return most;
    }

    /** Blocks from the head of the river to the coast. */
    private double arc(Coast coast) {
        int q = coast.landVertex;
        return reader.arcAt[q] + Math.hypot(coast.x - vectors.x[q], coast.z - vectors.z[q]);
    }

    /** The same bilinear base as DeltaSea, without opening an 800-block sea window at every little creek. */
    private double base(double x, double z) {
        return base(in, x, z);
    }

    static double base(HydrologyInput in, double x, double z) {
        double u = (x - in.originX) / in.spacing, v = (z - in.originZ) / in.spacing;
        if (!(u >= 0 && v >= 0 && u < in.width - 1 && v < in.height - 1)) return Double.NaN;
        int i = (int) u, j = (int) v, node = j * in.width + i;
        double a = u - i, b = v - j;
        var h = in.baseElevation;
        return (1 - b) * ((1 - a) * h[node] + a * h[node + 1])
            + b * ((1 - a) * h[node + in.width] + a * h[node + in.width + 1]);
    }

    private boolean lowShore(Coast coast, double width, int minimum) {
        int low = 0, land = 0;
        double near = Math.max(12, width), span = Math.max(28, 1.5 * width);
        for (int hand = -1; hand <= 1; hand += 2) {
            for (int i = 0; i < 3; i++) {
                double across = hand * (1.05 + 0.48 * i) * Math.max(8, width);
                double x = coast.x - near * coast.dx - across * coast.dz, z = coast.z - near * coast.dz + across * coast.dx;
                double bank = base(x, z) - in.seaLevel;
                if (!(bank >= 0)) continue;
                land++;
                double rise = base(x - span * coast.dx, z - span * coast.dz) - in.seaLevel - bank;
                if (bank <= LOW_SHORE && rise < span * STEEP) low++;
            }
        }
        return low >= minimum && low * 2 >= land;
    }

    /** Blocks that a river without a delta has brought to a coast that can keep some of them. A high or steep one keeps none. */
    private double sand(int stream, double width) {
        var coast = coast(stream, width);
        boolean low = coast != null && lowShore(coast, width, 1);
        if (METRICS) {
            int end = vectors.start[stream + 1] - 1;
            System.err.println("RTF_MOUTH_SAND " + stream + " " + vectors.x[end] + " " + vectors.z[end] + " width=" + width
                + " blocks=" + Math.round(mouths.sand(stream)) + " low=" + low + " size=" + MouthFans.size(width, mouths.sand(stream)));
        }
        return low ? mouths.sand(stream) : 0;
    }

    private static double ease(double t) {
        t = Math.clamp(t, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private final class Window {
        final Coast coast;
        final double width, bay, drift;
        final int stream;
        final Extent extent;
        Shape shape;
        final int x0, z0, stride, size;
        final BlockSample sample = new BlockSample();
        byte[] flags, armWidth;
        short[] proposed;
        int[] queue;
        final MouthPlanTrace trace;
        final Shoulder leftBank, rightBank;
        /** Share of its full width by which the funnel opens. */
        final double opens;
        final Shore shore;
        final double[] centre;
        final int reach;
        final MouthBanks banks;
        final MouthBed bed;
        boolean hasSea;

        Window(Coast coast, double width, int stream, Shape shape, double drift) {
            this.coast = coast;
            this.width = width;
            this.stream = stream;
            this.shape = shape;
            this.drift = drift;
            banks = reader.rp.softWaters ? new MouthBanks(reader, stream, width) : null;
            bed = banks == null ? null : new MouthBed();
            bay = Math.max(ESTUARY, width);
            var bounds = Extent.of(shape == Shape.LAGOON ? bay : width, shape);
            double nose = 0;
            if (shape == Shape.LAGOON) {
                // The stored river can continue beyond the coast. Turn the sand around that water.
                for (int q = coast.landVertex; q < vectors.start[stream + 1]; q++) {
                    double offshore = (vectors.x[q] - coast.x) * coast.dx + (vectors.z[q] - coast.z) * coast.dz;
                    nose = Math.max(nose, offshore + 0.5 * vectors.width[q]);
                }
                nose += MouthSpit.half(bay, 1) + 2;
                double sea = Math.max(2.2 * bay, nose + MouthSpit.half(bay, 1) + 3);
                bounds = new Extent(bounds.inland, Math.min(bounds.offshore, sea), bounds.side);
            }
            extent = bounds;
            // The tide makes the funnel. It comes up no farther than the river stands level with the sea, and a short funnel opens less.
            double length = width * (MouthPlanTrace.MAX_LENGTH - 2 * Math.abs(drift));
            if (banks != null && width >= ESTUARY) length = Math.max(TIDE_STEP, tidal(reader, stream, arc(coast), length));
            opens = banks == null ? 1 : Math.min(1, length / (FULL_FUNNEL * width));
            Shoulder onLeft = Shoulder.across(), onRight = onLeft;
            if (banks != null && shape == Shape.FUNNEL) {
                onLeft = shoulder(coast, width, opens, -1);
                onRight = shoulder(coast, width, opens, 1);
                // With land on both sides the river comes into a narrow inlet, and its funnel opens the way there.
                if (onLeft.share < 1 && onRight.share < 1) onLeft = onRight = Shoulder.across();
            }
            leftBank = onLeft;
            rightBank = onRight;
            double beyond = Math.max(onLeft.beyond, onRight.beyond);
            trace = width < ESTUARY ? null : new MouthPlanTrace(vectors, vectors.start[stream], coast.landVertex,
                coast.x, coast.z, width, length, flare(width), MouthPlan.spread(width), banks != null, beyond > 0 ? beyond + RUN_OUT * width : 0, coast.dx, coast.dz);
            shore = shape == Shape.LAGOON || shape == Shape.MARSH ? new Shore(nose) : null;
            double mid = (extent.offshore - extent.inland) * 0.5, half = (extent.offshore + extent.inland) * 0.5;
            double cx = coast.x + mid * coast.dx, cz = coast.z + mid * coast.dz;
            double rx = half * Math.abs(coast.dx) + extent.side * Math.abs(coast.dz);
            double rz = half * Math.abs(coast.dz) + extent.side * Math.abs(coast.dx);
            double left = cx - rx, right = cx + rx, top = cz - rz, bottom = cz + rz;
            if (trace != null) {
                left = Math.min(left, trace.left);
                right = Math.max(right, trace.right);
                top = Math.min(top, trace.top);
                bottom = Math.max(bottom, trace.bottom);
            }
            // One ring to see higher water, one empty ring around the flood.
            x0 = (int) Math.floor(left) - 2;
            z0 = (int) Math.floor(top) - 2;
            stride = (int) Math.ceil(right) + 3 - x0;
            int rows = (int) Math.ceil(bottom) + 3 - z0;
            if (stride > MAX_SIDE || rows > MAX_SIDE) throw new IllegalArgumentException("mouth exceeds window");
            size = stride * rows;
            centre = trace == null ? new double[(int) Math.ceil(Math.max(16, 3.0 * width)) + 1] : null;
            reach = trace != null ? 0 : banks == null ? followRiver() : Math.min(followRiver(), (int) tidal(reader, stream, arc(coast), centre.length));
        }

        /** Lateral position of the old bed by block inland. Stop at a reversal instead of cutting across the bend. */
        int followRiver() {
            int next = 1;
            double last = 0, offset = 0;
            for (int q = coast.landVertex; q >= vectors.start[stream] && next < centre.length; q--) {
                double x = vectors.x[q] - coast.x, z = vectors.z[q] - coast.z;
                double inland = -x * coast.dx - z * coast.dz, across = z * coast.dx - x * coast.dz;
                if (inland <= last) {
                    if (next == 1) continue;
                    break;
                }
                while (next < centre.length && next <= inland) {
                    double d = offset + (across - offset) * ((next - last) / (inland - last));
                    if (Math.abs(d) > 0.8 * width) return next - 1;
                    centre[next++] = d;
                }
                last = inland;
                offset = across;
            }
            return next - 1;
        }

        boolean overlaps(Window[] batch, int count) {
            for (int i = 0; i < count; i++) {
                var other = batch[i];
                if (Math.floorDiv(x0, CELL) <= Math.floorDiv(other.x0 + other.stride - 1, CELL)
                        && Math.floorDiv(other.x0, CELL) <= Math.floorDiv(x0 + stride - 1, CELL)
                        && Math.floorDiv(z0, CELL) <= Math.floorDiv(other.z0 + other.size / other.stride - 1, CELL)
                        && Math.floorDiv(other.z0, CELL) <= Math.floorDiv(z0 + size / stride - 1, CELL)) return true;
            }
            return false;
        }

        long bytes(HeapRegions regions) {
            // Before it is written, the water that it leads to is followed beyond the window.
            return 2 * regions.array(size) + regions.array((long) Short.BYTES * size) + regions.array((long) Integer.BYTES * size)
                + (banks == null ? 0 : MouthBanks.BYTES + MouthBed.BYTES + MouthWater.bytes(vectors.width[vectors.start[stream + 1] - 1], regions));
        }

        boolean reaches(int x, int z, BitSet ocean) {
            int i = x - x0, j = z - z0;
            if (i < 0 || i >= stride || j < 0 || j >= size / stride) return false;
            // A pond can seed AFTER too. Follow only the component touching the last river column.
            int tail = visitWater(j * stride + i, 0);
            for (int head = 0; head < tail; head++) {
                int at = queue[head];
                if (ocean.get(nearestNode(x0 + at % stride, z0 + at / stride))) {
                    if (survey != null && width >= ESTUARY) {
                        survey.add(stream, width, x0 + at % stride, z0 + at / stride, StrictMath.atan2(coast.dz, coast.dx), sand(stream, width), 0);
                    }
                    return true;
                }
                tail = visitWater(at - 1, tail);
                tail = visitWater(at + 1, tail);
                tail = visitWater(at - stride, tail);
                tail = visitWater(at + stride, tail);
            }
            return false;
        }

        /** Whether the plan would open this dry block and the sea reaches it there. */
        boolean opens(int x, int z) {
            int i = x - x0, j = z - z0;
            if (i < 0 || i >= stride || j < 0 || j >= size / stride) return false;
            int at = j * stride + i;
            return (flags[at] & AFTER) != 0 && newWater(at);
        }

        int visitWater(int at, int tail) {
            // Only owned columns entered AFTER. Consume OWN as the unvisited bit, leaving AFTER for write().
            if ((flags[at] & AFTER) != 0 && (flags[at] & OWN) != 0) {
                flags[at] &= ~OWN;
                queue[tail++] = at;
            }
            return tail;
        }

        void prepare() {
            flags = new byte[size];
            armWidth = new byte[size];
            proposed = new short[size];
            queue = new int[size];
            if (trace != null) trace.trace(x0, z0, stride, queue);
            for (int row = 1; row + 1 < size / stride; row++) {
                if ((row & 31) == 0) in.control.check();
                int z = z0 + row;
                for (int i = 1; i < stride - 1; i++) {
                    int x = x0 + i;
                    double along = (x - coast.x) * coast.dx + (z - coast.z) * coast.dz;
                    double across = (z - coast.z) * coast.dx - (x - coast.x) * coast.dz;
                    int at = row * stride + i;
                    if (queue[at] == 0) {
                        if (along < -extent.inland - 2 || along > extent.offshore + 2 || Math.abs(across) > extent.side + 2) continue;
                        if (shape == Shape.LAGOON && trace != null
                                && Math.copySign(1.0, drift) * across < -MouthSpit.FAR_SIDE * bay - 2) continue;
                        if (shape == Shape.MARSH) {
                            // The crossing moves at most two blocks per block alongshore. Include its diagonal neighbours.
                            double inland = shore.position(shore.old, across) - along, depth = marshDepth(width);
                            if (inland < -0.25 * depth - 4 || inland > 1.11 * depth + 4) continue;
                        }
                    }
                    if (owned(x, z)) flags[at] = OWN;
                }
            }
        }

        int nearestNode(int x, int z) {
            int i = (int) Math.floor((x - in.originX) / in.spacing + 0.5);
            int j = (int) Math.floor((z - in.originZ) / in.spacing + 0.5);
            return j * in.width + i;
        }

        boolean owned(int x, int z) {
            double raw = base(x, z);
            if (!Double.isFinite(raw)) return false;
            int node = nearestNode(x, z);
            byte kind = in.nodeKind[node];
            return kind == HydrologyInput.LAND ? in.owned[node] != 0
                : (kind == HydrologyInput.OCEAN || kind == HydrologyInput.UNOWNED_LAND && raw < in.seaLevel) && mouths.owns(node);
        }

        long samples;

        void plan() {
            // A delta cell fits the four channel windows of one reader. The
            // only writes to neighbouring points OR in KEEP, consumed by join.
            int bottom = size / stride - 1;
            for (int top = 1, stop; top < bottom; top = stop) {
                stop = Math.min(bottom, top + CELL - ((z0 + top) & (CELL - 1)));
                for (int left = 1, end; left < stride - 1; left = end) {
                    end = Math.min(stride - 1, left + CELL - ((x0 + left) & (CELL - 1)));
                    boolean taken = deltas.cell(x0 + left, z0 + top) != null;
                    for (int row = top; row < stop; row++) readRow(row, left, end, taken);
                }
            }
            join();
        }

        private void readRow(int row, int left, int end, boolean taken) {
            int z = z0 + row;
            for (int i = left; i < end; i++) {
                int at = row * stride + i, x = x0 + i;
                if ((flags[at] & OWN) == 0) continue;
                double along = (x - coast.x) * coast.dx + (z - coast.z) * coast.dz;
                double across = (z - coast.z) * coast.dx - (x - coast.x) * coast.dz;
                read(at, x, z, along, across, taken);
            }
        }

        void read(int at, int x, int z, double along, double across, boolean taken) {
            double raw = base(x, z);
            if (METRICS) samples++;
            reader.sampleGround(x, z, raw, sample);
            if (DeltaColumns.higher(sample.water, in.seaLevel, reader.rp)) {
                for (int dz = -stride; dz <= stride; dz += stride) {
                    for (int dx = -1; dx <= 1; dx++) flags[at + dz + dx] |= KEEP;
                }
                return;
            }
            if (taken || kept.touches(x, z) || sample.lake >= 0 || sample.relict >= 0 || sample.entrenched >= 0
                || sample.cliffBand || sample.stream >= 0 && sample.stream != stream) return;
            double height = (sample.owned ? sample.height : raw) - in.seaLevel;
            boolean wet = sample.owned ? Double.isFinite(sample.water) : height < 0;
            boolean sea = wet && (!sample.owned || sample.landform == BlockSample.SEA);
            if (wet && !sea && sample.landform != BlockSample.CHANNEL) return;
            if (!wet && !sample.owned) return;
            flags[at] |= wet ? WET : DRY;
            double open = shape == Shape.MARSH ? width : extent.offshore;
            if (sea && along >= open - 1) {
                flags[at] |= SEA_EDGE;
                hasSea = true;
            }
            if (wet && !sea || height > LOW_SHORE) return;
            if (shape == Shape.BEACH) {
                if (!sea && along >= -extent.inland && along <= extent.offshore && Math.abs(across) <= extent.side) {
                    beach(at, along, across, height);
                }
                return;
            }
            if (sea && shape != Shape.LAGOON) return;
            double wave = ShoreCurve.noise(in.network.seed, x, z, Math.max(7, width * 0.54));
            if (shape == Shape.MARSH) {
                if (along >= -extent.inland && along <= extent.offshore && Math.abs(across) <= extent.side) {
                    marsh(at, along, across, height, wave);
                }
                return;
            }
            if (!sea && queue[at] != 0) funnel(at, x, z, along, height, wave);
            if (shape == Shape.LAGOON && trace == null && !sea) beach(at, along, across, height);
            if (shape == Shape.LAGOON && DeltaColumns.kind(proposed[at]) != DeltaColumns.ARM) {
                lagoon(at, along, across, height, sea, wave);
            }
        }

        void funnel(int at, int x, int z, double along, double height, double wave) {
            int entry = queue[at];
            double t = trace.inland(entry, x, z), offset = trace.beside(entry, x, z);
            var bank = offset > 0 ? rightBank : leftBank;
            boolean goesOn = bank.beyond > 0;
            // Towards the outlet a bank whose coast goes on leads back to that shore. The other one ends round the river's end.
            double own = goesOn ? ease(-trace.along(t) / (TO_SHORE * width)) : 1;
            if (!goesOn && t < 0) offset = Math.copySign(Math.hypot(offset, trace.along(t)), offset);
            t = Math.max(0, t);
            double opening = ShoreCurve.fade(t - 1, 1) * opens, share = bank.share + own * (1 - bank.share);
            offset -= own * trace.shift(t, opening, drift);
            opening *= share;
            double distance = Math.abs(offset);
            double fade = ShoreCurve.fade(along - (goesOn ? bank.beyond + RUN_OUT * width : width), RUN_OUT * width);
            double half = trace.half(opening, wave) * ease((1 - t) / 0.15) * fade;
            // In a tidal inlet the old opening can be the only connection to the sea.
            // Keep that core. The two shoulders swing independently outside it.
            if (banks != null) {
                half += own * Math.max(0, opening) * fade * (RiverEdges.amplitude(width) + banks.swing(offset > 0, trace.along(t)));
            }
            if (distance < half) {
                double depth = 0.36 + Math.min(3.3, 0.11 * width) * ShoreCurve.fade(distance - half, 0.72 * half);
                if (bed != null) depth = bed.depth(x, z, offset, half, .36 + Math.min(3.3, .11 * width), .36,
                    banks.wall(offset > 0, trace.along(t)));
                arm(at, 2 * half, depth);
                return;
            }
            double flat = half + trace.flat(t, wave) * fade * opens * Math.max(0, share);
            if (distance >= flat) return;
            if (width >= FLATS && t < 0.69) {
                double bend = ShoreCurve.noise(in.network.seed + 17, x, z, width * 0.86);
                double branch = half + (flat - half) * (0.53 + 0.31 * bend) * ease(t / 0.29);
                double span = Math.clamp(width * 0.18, 2.5, 9) * ease((0.69 - t) / 0.19);
                double edge = Math.abs(distance - branch) - 0.5 * span;
                if (edge < 0) {
                    arm(at, span, 0.65 + 0.72 * ShoreCurve.fade(edge, 0.36 * span));
                    return;
                }
            }
            double target = 0.28 + 0.14 * wave;
            double cut = Math.min(2, height - target) * ShoreCurve.fade(distance - flat, Math.max(5, 0.42 * width));
            if (cut > 0.03) proposed[at] = DeltaColumns.encode(DeltaColumns.LOWERED, height - cut);
        }

        void beach(int at, double along, double across, double height) {
            if (reach == 0 || -along > reach) return;
            double inland = Math.max(0, -along);
            int k = Math.min((int) inland, reach - 1);
            double t = inland / reach;
            double wave = StrictMath.sin(0.14 * across + 0.08 * along + 7 * drift);
            double shift = centre[k] + (inland - k) * (centre[k + 1] - centre[k]);
            double offset = across - shift - width * (0.08 * drift * (1 - t) + 0.035 * wave);
            double distance = Math.abs(offset);
            double half = width * (0.5 + 0.10 * ease(1 - t));
            if (banks != null) half += ease(1 - t) * (RiverEdges.amplitude(width) + banks.swing(offset > 0, -inland));
            if (distance < half && t < 0.98) {
                double depth = 1 + Math.min(3.0, 0.1 * width) * (1 - distance / half);
                if (bed != null) depth = bed.depth(x0 + at % stride, z0 + at / stride, offset, half, 1 + Math.min(3, .1 * width), .75,
                    banks.wall(offset > 0, -inland));
                arm(at, 2 * half, depth);
                return;
            }
            double flat = Math.min(extent.side - 1 - Math.abs(shift), half + width * (0.42 + 0.11 * wave) * ease((1 - t) / 0.78));
            if (distance >= flat) return;
            // Leave a dry lip just above the water and ease it back into the original bank.
            double target = 0.40 + 0.12 * wave;
            double cut = Math.min(2, height - target) * ease((flat - distance) / 5) * ease((1 - t) / 0.22);
            if (cut > 0.03) proposed[at] = DeltaColumns.encode(DeltaColumns.LOWERED, height - cut);
        }

        void arm(int at, double span, double depth) {
            proposed[at] = DeltaColumns.encode(DeltaColumns.ARM, -depth);
            armWidth[at] = (byte) Math.clamp(Math.round(span), 1, 255);
        }

        void lagoon(int at, double along, double across, double height, boolean sea, double wave) {
            double s = Math.copySign(1.0, drift) * across, d = s / bay;
            if (s < shore.tip - 7 || s > extent.side || height < -MouthSpit.DEPTH) return;
            double half = MouthSpit.half(bay, wave);
            double crest = shore.position(shore.main, across);
            double edge = (s < shore.tip ? Math.hypot(s - shore.tip, along - shore.nose)
                : shore.distance(shore.main, along, across)) - half;
            if (sea && edge < 0) {
                proposed[at] = DeltaColumns.encode(DeltaColumns.LAND, 1.06 + 0.94 * ShoreCurve.fade(edge, 0.74 * half));
                return;
            }
            if (d <= 0.70 || along >= crest || edge < 0) return;
            double tail = ease((4.2 - d) / 0.9);
            double lip = shore.position(shore.old, across) - bay * (0.41 + 0.075 * wave);
            double back = crest + (lip - crest) * tail * ease((d - 0.70) / 0.58);
            if (along <= back) return;
            double deep = ShoreCurve.fade(Math.max(back - along, -edge), 0.19 * bay);
            proposed[at] = DeltaColumns.encode(DeltaColumns.OPEN, -1 - (0.65 + 0.20 * wave) * deep);
        }

        void marsh(int at, double along, double across, double height, double wave) {
            double depth = marshDepth(width), side = Math.abs(across) / extent.side;
            double inland = shore.position(shore.old, across) - along;
            double back = depth * (1 + 0.11 * wave) * ease((1 - side) / 0.39);
            if (inland >= back || inland < -0.25 * depth) return;
            if (Math.abs(across) < width * 1.5) {
                beach(at, along, across, height);
                if (DeltaColumns.kind(proposed[at]) == DeltaColumns.ARM) return;
                proposed[at] = 0;
            }
            double span = (2.5 + 0.14 * width) * ease((0.86 - side) / 0.18);
            if (span > 0) {
                double channel = shore.distance(shore.main, along, across) - 0.5 * span;
                if (across > 0 && side >= 0.27 && side < 0.72) {
                    double branch = 0.74 * span * ease((0.72 - side) / 0.12);
                    double fork = shore.distance(shore.spur, along, across) - 0.5 * branch;
                    if (fork < channel) {
                        span = branch;
                        channel = fork;
                    }
                }
                if (channel < 0) {
                    arm(at, span, 0.58 + 0.8 * ShoreCurve.fade(channel, 0.48 * span));
                    return;
                }
            }
            double blend = ShoreCurve.fade(inland - back, 0.25 * depth) * ShoreCurve.fade(-inland - 2, 6);
            proposed[at] = marshFlat(height, wave, blend);
        }

        /** Trace the local land-to-sea crossing outwards from the mouth. */
        private final class Shore {
            static final int STEPS = 32;
            final double step = extent.side / STEPS;
            final double[] old = new double[2 * STEPS + 1], main = new double[old.length], spur = new double[old.length];
            final double tip, nose;

            Shore(double seaward) {
                double limit = shape == Shape.MARSH ? marshDepth(width) * 0.62 : bay;
                for (int hand = -1; hand <= 1; hand += 2) {
                    for (int k = 1; k <= STEPS; k++) {
                        int i = STEPS + hand * k;
                        old[i] = crossing(old[i - hand], hand * k * step, limit);
                    }
                }
                double previous = old[0];
                for (int i = 1; i + 1 < old.length; i++) {
                    double here = old[i];
                    old[i] = 0.25 * (previous + 2 * here + old[i + 1]);
                    previous = here;
                }
                if (shape == Shape.LAGOON) {
                    bar(seaward);
                    double opening = trace == null ? 0.60 * width : (0.5 + flare(width)) * width;
                    tip = MouthSpit.half(bay, 0) - (0.12 + 0.24 * Math.abs(drift)) * opening;
                    nose = position(main, Math.copySign(1.0, drift) * tip);
                } else {
                    tip = nose = 0;
                    creeks();
                }
            }

            double ground(double along, double across) {
                return base(coast.x + along * coast.dx - across * coast.dz,
                    coast.z + along * coast.dz + across * coast.dx) - in.seaLevel;
            }

            double crossing(double start, double across, double limit) {
                double a = start, h = ground(a, across);
                double move = Math.copySign(step * 0.5, h);
                for (int k = 0; k < 4; k++) {
                    double b = Math.clamp(a + move, -limit, limit);
                    if (a == b) return a;
                    double next = ground(b, across);
                    if (!Double.isFinite(h) || !Double.isFinite(next)) return start;
                    if ((h < 0) != (next < 0)) return a + (b - a) * h / (h - next);
                    a = b;
                    h = next;
                }
                return start + move;
            }

            void bar(double seaward) {
                for (int i = 0; i < old.length; i++) {
                    double across = (i - STEPS) * step;
                    double d = Math.copySign(1.0, drift) * across / bay;
                    double wind = ShoreCurve.noise(in.network.seed + 31, coast.x - across * coast.dz,
                        coast.z + across * coast.dx, 0.91 * bay);
                    main[i] = MouthSpit.crest(d, old[i], bay, wind);
                    main[i] += Math.max(0, seaward - main[i]) * ShoreCurve.fade(d - 1.35, 0.72);
                }
            }

            void creeks() {
                double depth = marshDepth(width);
                for (int i = 0; i < old.length; i++) {
                    double across = (i - STEPS) * step, side = Math.abs(across) / extent.side;
                    double n = ShoreCurve.noise(in.network.seed + 23, coast.x - across * coast.dz,
                        coast.z + across * coast.dx, 0.35 * depth);
                    double bend = StrictMath.sin(17 * side + (across < 0 ? 1.6 : 2.8) + 0.6 * drift) * ease(side / 0.1);
                    double inland = 0.025 + 0.57 * ease(side / 0.51) + 0.115 * bend + 0.075 * n;
                    main[i] = old[i] - depth * inland;
                    double branch = 0.23 + 0.10 * StrictMath.sin(21 * side + drift) - 0.06 * n;
                    spur[i] = main[i] + depth * (inland - branch) * ease((side - 0.29) / 0.19);
                }
            }

            double position(double[] line, double across) {
                double p = Math.clamp(STEPS + across / step, 0, 2 * STEPS);
                int i = Math.min((int) p, 2 * STEPS - 1);
                return line[i] + (p - i) * (line[i + 1] - line[i]);
            }

            double distance(double[] line, double along, double across) {
                int k = (int) (STEPS + across / step);
                double closest = Double.POSITIVE_INFINITY;
                int reach = shape == Shape.LAGOON ? 2 : 1;
                for (int i = Math.max(0, k - reach); i <= Math.min(2 * STEPS - 1, k + reach); i++) {
                    double a = (i - STEPS) * step;
                    closest = Math.min(closest, ShoreCurve.distance(along, across, line[i], a, line[i + 1], a + step));
                }
                return closest;
            }
        }

        void join() {
            if (!hasSea) return;
            for (int at = 0; at < size; at++) {
                if ((flags[at] & KEEP) != 0) proposed[at] = 0;
            }
            if (shape == Shape.LAGOON) {
                attachSpit();
                flood(BEFORE);
            }
            flood(AFTER);
            if (shape == Shape.LAGOON && !safeLagoon()) {
                shape = trace == null ? Shape.BEACH : Shape.FUNNEL;
                for (int at = 0; at < size; at++) {
                    int kind = DeltaColumns.kind(proposed[at]);
                    if (kind == DeltaColumns.LAND || kind == DeltaColumns.OPEN) proposed[at] = 0;
                    flags[at] &= ~AFTER;
                }
                flood(AFTER);
            }
        }

        /** A spit must be reachable on foot from the bank that supplied it. */
        void attachSpit() {
            int tail = 0;
            for (int at = 0; at < size; at++) {
                if (DeltaColumns.kind(proposed[at]) != DeltaColumns.LAND) continue;
                if (fromBank(at) < 1.5 * bay) continue;
                if (bank(at - 1) || bank(at + 1) || bank(at - stride) || bank(at + stride)) {
                    queue[tail++] = at;
                    flags[at] |= ATTACHED;
                }
            }
            spread(ATTACHED, tail);
            for (int at = 0; at < size; at++) {
                if (DeltaColumns.kind(proposed[at]) == DeltaColumns.LAND && (flags[at] & ATTACHED) == 0) proposed[at] = 0;
            }
        }

        double fromBank(int at) {
            double across = (z0 + at / stride - coast.z) * coast.dx - (x0 + at % stride - coast.x) * coast.dz;
            return Math.copySign(1.0, drift) * across;
        }

        boolean bank(int at) {
            return (flags[at] & DRY) != 0 && !newWater(at);
        }

        boolean newWater(int at) {
            int kind = DeltaColumns.kind(proposed[at]);
            return kind == DeltaColumns.ARM || kind == DeltaColumns.OPEN;
        }

        boolean safeLagoon() {
            int spit = 0, pool = 0;
            boolean across = false;
            for (int at = 0; at < size; at++) {
                int kind = DeltaColumns.kind(proposed[at]);
                if (kind == DeltaColumns.LAND) {
                    spit++;
                    if (fromBank(at) <= 0) across = true;
                } else if ((flags[at] & AFTER) == 0) {
                    if ((flags[at] & BEFORE) != 0) return false;
                } else if (kind == DeltaColumns.OPEN) pool++;
            }
            if (!across || spit < bay || pool < bay) return false;
            for (int d = 0; d <= bay / 2; d++) {
                int x = coast.x + (int) Math.round(coast.dx * d), z = coast.z + (int) Math.round(coast.dz * d);
                int at = (z - z0) * stride + x - x0;
                if ((flags[at] & (BEFORE | AFTER)) == (BEFORE | AFTER)) return true;
            }
            return false;
        }

        /** Only water connected by sides to the sea may be opened. A spit may not cut off any of the old water. */
        void flood(int mark) {
            int tail = 0;
            for (int at = 0; at < size; at++) {
                if ((flags[at] & SEA_EDGE) != 0 && (mark == BEFORE || DeltaColumns.kind(proposed[at]) != DeltaColumns.LAND)) {
                    queue[tail++] = at;
                    flags[at] |= mark;
                }
            }
            spread(mark, tail);
        }

        void spread(int mark, int tail) {
            for (int head = 0; head < tail; head++) {
                int at = queue[head];
                tail = visit(at - 1, mark, tail);
                tail = visit(at + 1, mark, tail);
                tail = visit(at - stride, mark, tail);
                tail = visit(at + stride, mark, tail);
            }
        }

        int visit(int at, int mark, int tail) {
            if ((flags[at] & mark) != 0) return tail;
            boolean land = DeltaColumns.kind(proposed[at]) == DeltaColumns.LAND;
            boolean wet = (flags[at] & WET) != 0;
            if (mark == ATTACHED ? !land : mark == BEFORE ? !wet : land || !wet && !newWater(at)) return tail;
            flags[at] |= mark;
            queue[tail++] = at;
            return tail;
        }

        void write() {
            var made = new DeltaColumns.Builder();
            int changed = 0, lowered = 0, channels = 0, land = 0, open = 0;
            for (int at = 0; at < size; at++) {
                if (proposed[at] == 0 || newWater(at) && (flags[at] & AFTER) == 0) continue;
                made.put(x0 + at % stride, z0 + at / stride, proposed[at], armWidth[at] & 0xff);
                changed++;
                int kind = DeltaColumns.kind(proposed[at]);
                if (kind == DeltaColumns.LOWERED) lowered++;
                if (kind == DeltaColumns.ARM) channels++;
                if (kind == DeltaColumns.LAND || kind == DeltaColumns.RAISED) land++;
                if (kind == DeltaColumns.OPEN) open++;
            }
            if (made.isEmpty()) return;
            deltas.lay(made.from(coast.x, coast.z, width >= ESTUARY ? width : 0, false, stream));
            if (METRICS) counts.add(shape, coast, width, made, changed, lowered, channels, land, open);
        }
    }

    private static final class Counts {
        final int[] amounts = new int[Shape.values().length], largest = new int[amounts.length];
        final String[] examples = new String[amounts.length];
        int cells, columns, cuts, arms, second, suitable, chosen;
        long samples;
        String otherLagoon;

        void add(Shape shape, Coast coast, double width, DeltaColumns.Builder made, int changed, int lowered, int channels,
                 int land, int open) {
            made.forCells((x, z) -> cells++);
            columns += changed;
            cuts += lowered;
            arms += channels;
            int k = shape.ordinal();
            amounts[k]++;
            String example = "(" + coast.x + "," + coast.z + ",W=" + Math.round(width * 10) / 10.0
                + ",columns=" + changed + ",lowered=" + lowered + ",arms=" + channels + ",land=" + land + ",open=" + open + ")";
            if (changed > largest[k]) {
                if (shape == Shape.LAGOON) {
                    second = largest[k];
                    otherLagoon = examples[k];
                }
                largest[k] = changed;
                examples[k] = example;
            } else if (shape == Shape.LAGOON && changed > second) {
                second = changed;
                otherLagoon = example;
            }
        }

        void report() {
            StringBuilder out = new StringBuilder("RTF_MOUTHS");
            for (Shape shape : Shape.values()) {
                int k = shape.ordinal();
                out.append(' ').append(shape).append('=').append(amounts[k]);
                if (examples[k] != null) out.append(examples[k]);
            }
            if (otherLagoon != null) out.append(" LAGOON2=").append(otherLagoon);
            System.err.println(out + " cells=" + cells + " columns=" + columns + " lowered=" + cuts + " arms=" + arms + " samples=" + samples);
            System.err.println("RTF_SPITS suitable=" + suitable + " chosen=" + chosen + " withheld=" + (chosen - amounts[Shape.LAGOON.ordinal()]));
        }
    }
}
