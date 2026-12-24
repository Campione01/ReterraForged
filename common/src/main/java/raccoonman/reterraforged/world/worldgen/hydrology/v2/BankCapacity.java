package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;

/** Two-sided rock-slope and cross-sectional work limits for the next incision proposal. */
final class BankCapacity {
    private static final int PROTECTED = NodeFlags.FIXED | NodeFlags.LAKE_OUTLET | NodeFlags.FILLED;
    // Work is split by the stack or the lattice, never by the worker count.
    private static final int BAND_NODES = 4096, MAX_BANDS = 256;
    // About one KiB of sections, rock column and counters, the rest for confluences or bank contacts of up to 48 bytes.
    private static final long BAND_BYTES = 8192;

    /** Lease for the scratch of all bands of one incision, in bytes. Only confluences and undercut banks add entries. */
    static long scratchBytes(int nodes) { return bands(nodes) * BAND_BYTES; }
    private final ErosionState state;
    private final FlowRouting flow;
    private final ErosionParameters p;
    private final double minimumBankSlope;
    private final Lattice grid;
    private final float[] raw;
    // Borrow the lake height column between passes. Keep the node queue free for passage IDs.
    private final float[] minimum;
    private final RowParallel parallel;
    private final boolean metrics;
    private long cpuNs;
    private int backwater, constrained;
    private double avoided;

    private enum Stop {
        OUTSIDE, DIVIDE, WATER, CORRIDOR, CLIFF, CREST, NEIGHBOUR, JOINT, FULL
    }

    static final boolean WEAK_RETREAT = Boolean.parseBoolean(System.getProperty("rtf.fluvial.weakRetreat", "true"));
    static final class Side {
        double width, relief, depth, toe;
        double spent, affordable, weakThickness;
        Stop stop;

        void reset() {
            width = relief = depth = toe = spent = weakThickness = 0;
            affordable = Double.POSITIVE_INFINITY;
            stop = Stop.FULL;
        }

        void section(double h, double slope, boolean hard, double budget) {
            if (WEAK_RETREAT) {
                advance(h, slope, hard, budget);
                return;
            }
            // The original L2 section includes both weak and competent rock.
            double cost = h * slope * (width + 0.5 * h);
            if (spent < budget && spent + cost >= budget) {
                double run = Math.sqrt(width * width + 2.0 * (budget - spent) / slope) - width;
                affordable = depth + slope * run;
            }
            spent += cost;
            depth += slope * h;
            width += h;
        }

        // A further run h requires retreating every overlying weak layer by h.
        // Only a weak new wedge adds its own triangular section. Incision still
        // debits the full accepted cut (including hard rock) to the sediment ledger.
        void advance(double h, double slope, boolean hard, double budget) {
            double addedWeak = hard ? 0.0 : slope * h;
            double cost = h * (weakThickness + 0.5 * addedWeak);
            if (spent < budget && spent + cost >= budget) {
                double available = budget - spent;
                double run = hard ? available / weakThickness
                    : 2.0 * available / (weakThickness + Math.sqrt(weakThickness * weakThickness + 2.0 * slope * available));
                affordable = depth + slope * run;
            }
            spent += cost;
            weakThickness += addedWeak;
            depth += slope * h;
            width += h;
        }
    }

    /** A site at this stack position whose section ends at a confluence. {@code depth} is the depth without the shared receiver's. */
    private record Joint(int at, double depth, int sides) {}

    /** One band's scratch sections, rock column and counters. */
    private static final class Work {
        final Side left = new Side(), right = new Side();
        final StreamPowerIncision.Profile rock = new StreamPowerIncision.Profile();
        final List<Joint> joints = new ArrayList<>();
        final double[] need = new double[8];
        final int[] reasons = new int[Stop.values().length];
        final int[] zero = new int[Stop.values().length];
        int sites, inherited, noCapacity, budgetStops, narrower, bedSteps, dryHistory;
        double wetLoss;
        float lowest = Float.POSITIVE_INFINITY, highest = Float.NEGATIVE_INFINITY;

        void count(Work other) {
            sites += other.sites;
            inherited += other.inherited;
            noCapacity += other.noCapacity;
            budgetStops += other.budgetStops;
            narrower += other.narrower;
            bedSteps += other.bedSteps;
            dryHistory += other.dryHistory;
            wetLoss += other.wetLoss;
            lowest = Math.min(lowest, other.lowest);
            highest = Math.max(highest, other.highest);
            for (int i = 0; i < reasons.length; i++) {
                reasons[i] += other.reasons[i];
                zero[i] += other.zero[i];
            }
        }
    }

    private final StreamPowerIncision.Geology geology;
    private final Work total = new Work();

    private BankCapacity(ErosionState state, FlowRouting flow, ErosionParameters p, float[] raw, float[] minimum,
                         StreamPowerIncision.Geology geology, RowParallel parallel) {
        this.parallel = parallel;
        this.geology = geology;
        this.state = state;
        this.flow = flow;
        this.p = p;
        // Stone grades interpolate between the three configured slopes and are stored as floats.
        double stone = Math.min(p.criticalSlopeSoft, Math.min(p.criticalSlope, p.criticalSlopeHard));
        this.minimumBankSlope = Math.min(StreamPowerIncision.Geology.LOOSE_SLOPE, Math.min(stone, (float) stone));
        this.grid = state.lattice;
        this.raw = raw;
        this.minimum = minimum;
        this.metrics = Boolean.getBoolean("rtf.fluvial.publicationMetrics");
    }

    static BankCapacity prepare(ErosionState state, FlowRouting flow, ErosionParameters p, float[] raw,
                                float[] scratch, SolveControl control, boolean terminal) {
        return prepare(state, flow, p, raw, scratch, control, terminal, null);
    }

    static BankCapacity prepare(ErosionState state, FlowRouting flow, ErosionParameters p, float[] raw,
                                float[] scratch, SolveControl control, boolean terminal, StreamPowerIncision.Geology geology) {
        return prepare(state, flow, p, raw, scratch, new int[flow.stackSize], control, terminal, geology, new RowParallel(1));
    }

    /**
     * Lowest bed (blocks) every stream node of the stack may reach in the next incision. Coordinator only.
     * Borrows {@code scratch} (per node) until the incision and {@link #retreat} are done and {@code order} (at least
     * one entry per stack node) until this returns. A null {@code geology} uses the uniform critical slope.
     */
    static BankCapacity prepare(ErosionState state, FlowRouting flow, ErosionParameters p, float[] raw,
                                float[] scratch, int[] order, SolveControl control, boolean terminal,
                                StreamPowerIncision.Geology geology, RowParallel parallel) {
        long start = EvolutionMetrics.threadCpu();
        var capacity = new BankCapacity(state, flow, p, raw, scratch, geology, parallel);
        capacity.compute(order, control, terminal);
        capacity.cpuNs = start < 0 ? -1 : EvolutionMetrics.threadCpu() - start;
        return capacity;
    }

    float minimum(int i) {
        return minimum[i];
    }

    /**
     * Whether sums of up to one cut per stack node are exact in any order. A cut is the difference of two heights that lie
     * between the lowest and the highest of the stack, so it is a multiple of the last place of the lowest one.
     */
    boolean exactSums() {
        return total.lowest > 0 && flow.stackSize * ((double) total.highest - total.lowest) <= 0x1p53 * Math.ulp(total.lowest);
    }

    private void require(int i, double height) {
        float value = (float) height;
        if (value < height) value = Math.nextUp(value);
        // A later capture or uplift can reduce capacity. Never add unearned fill.
        minimum[i] = Math.min(value, state.z[i]);
    }

    private Stop barrier(int i, int j) {
        return barrier(i, j, PROTECTED);
    }

    // Fill only raised a closed depression to its spill. Once a lower
    // neighbour has opened it, it fails like the bank around it, unless it
    // still borders the lake it holds.
    private Stop yielding(int i, int j) {
        Stop stop = barrier(i, j, PROTECTED & ~NodeFlags.FILLED);
        if (stop != null || (state.flags[j] & NodeFlags.FILLED) == 0) return stop;
        if (grid.onBorder(j)) return Stop.OUTSIDE;
        for (int dir = 0; dir < 8; dir++) if (state.lakeId.get(j + grid.offset[dir]) >= 0) return Stop.WATER;
        return null;
    }

    private Stop barrier(int i, int j, int held) {
        if (!state.active(j) || state.epochOwned[j] == 0) return Stop.OUTSIDE;
        if (!state.sameEpochBasin(i, j)) return Stop.DIVIDE;
        if ((state.flags[j] & held) != 0 || state.lakeId.get(j) >= 0
            || state.minElevation != null && Float.isFinite(state.minElevation.get(j))) return Stop.WATER;
        if (state.corridor != null && state.corridor[j] != 0) return Stop.CORRIDOR;
        return null;
    }

    private boolean stream(int i) {
        return flow.area[i] >= p.channelHeadArea || (state.flags[i] & NodeFlags.CHANNEL) != 0;
    }

    // A floor stamp is provenance, not an obstacle. Only a low, continuous surface
    // attached to this reach can move the toe. A different stream still terminates it.
    private boolean bed(int i, int j, double distance, boolean planed) {
        if (Math.abs((double) state.z[j] - state.z[i]) > p.reachHeight) return false;
        if (distance <= 0.5 * p.channelWidth(flow.area[i])) return true;
        if (!planed) return false;
        int source = state.floorRecord.source(j);
        return source == i || source == flow.receiver[i] || source >= 0 && flow.receiver[source] == i;
    }

    static double occupiedRun(double halfWidth, double spacing) {
        // The last admissible control owns a half cell beyond its centre.
        return Math.max(0.0, halfWidth - 0.5 * spacing);
    }

    private void bank(int i, int direction, double maxDepth, double work, Side side, Work tally) {
        side.reset();
        double length = grid.distance[direction];
        int delta = grid.offset[direction];
        int previous = i;
        double reserve = DryBankCut.MODE == DryBankCut.SECTION ? occupiedRun(wetRadius(i), grid.spacing) : 0.0;
        while (side.depth < maxDepth) {
            int j = previous + delta;
            Stop reason = barrier(i, j);
            if (reason == null && (direction & 1) != 0) {
                reason = barrier(i, previous + grid.offset[direction - 1]);
                if (reason == null) reason = barrier(i, previous + grid.offset[(direction + 1) & 7]);
            }
            if (reason != null) {
                side.stop = reason;
                break;
            }
            double rise = (double) raw[j] - raw[previous];
            if (Math.abs(rise) > p.cliffSlope * length) {
                side.stop = Stop.CLIFF;
                break;
            }
            if (rise < 0 && raw[previous] > raw[i]) {
                side.stop = Stop.CREST;
                break;
            }
            if (stream(j)) {
                int r = flow.receiver[i];
                if (side.width == 0 && (flow.receiver[j] == i || flow.receiver[j] == r)
                    && state.active(r) && state.epochLandAllowed(r) && stream(r) && state.sameEpochBasin(i, r)) {
                    // The receiver's bound can still be open in another band. confluence() lowers this depth.
                    side.depth = maxDepth;
                    side.stop = Stop.JOINT;
                } else {
                    side.stop = Stop.NEIGHBOUR;
                }
                break;
            }
            int outlet = flow.receiver[j];
            if (outlet < 0 || !state.sameEpochBasin(i, outlet)) {
                side.stop = Stop.DIVIDE;
                break;
            }
            boolean planed = state.floorRecord != null && state.floorRecord.step(j) != 0;
            if (side.width == 0 && bed(i, j, side.toe + length, planed)) {
                side.toe += length;
                reserve = Math.max(0.0, reserve - length);
                tally.bedSteps++;
                previous = j;
                continue;
            }
            // A negative transverse component before the first crest can simply
            // be the fall of this same valley. Stop at an actual competing channel.
            if (planed) tally.dryHistory++;
            if (geology == null) {
                double slope = Math.min(state.criticalSlopeAt(previous), state.criticalSlopeAt(j));
                side.section(length, Math.max(slope, rise / length), false, work * 0.5);
            } else {
                double remaining = length - Math.min(reserve, length);
                if (remaining < length) {
                    tally.narrower++;
                    tally.wetLoss += length - remaining;
                }
                reserve = Math.max(0.0, reserve - length);
                if (remaining == 0) {
                    side.toe += length;
                    previous = j;
                    continue;
                }
                var rock = tally.rock;
                rock.load(geology, state, j);
                while (remaining > 0) {
                    rock.at(side.depth);
                    double slope = Math.max(rock.slope, rise / length);
                    double span = (rock.bottom - side.depth) / slope;
                    if (span >= remaining) {
                        side.section(remaining, slope, rock.hard, work * 0.5);
                        break;
                    }
                    side.section(span, slope, rock.hard, work * 0.5);
                    side.depth = rock.bottom;
                    remaining -= span;
                }
            }
            side.relief = Math.max(side.relief, (double) raw[j] - raw[i]);
            previous = j;
        }
        if (side.relief + side.affordable < Math.min(maxDepth, side.depth)) tally.budgetStops++;
        side.depth = Math.min(maxDepth, Math.min(side.depth, side.relief + side.affordable));
        tally.reasons[side.stop.ordinal()]++;
        if (side.depth == 0) tally.zero[side.stop.ordinal()]++;
    }

    private double wetRadius(int i) {
        if (flow.area[i] < p.areaChannel) return 0.0;
        var channels = state.placedChannelParameters;
        return 0.5 * (channels == null ? p.channelWidth(flow.area[i]) : channels.baseWidth(flow.area[i]));
    }

    private double demand(int i, int dir, double radius, StreamPowerIncision.Profile rock) {
        int j = i + grid.offset[dir];
        if (barrier(i, j) != null || stream(j) || flow.receiver[j] < 0
            || !state.sameEpochBasin(i, flow.receiver[j])
            || (state.floorRecord != null && state.floorRecord.step(j) != 0)) return 0;
        if ((dir & 1) != 0 && (barrier(i, i + grid.offset[dir - 1]) != null
                || barrier(i, i + grid.offset[(dir + 1) & 7]) != null)) return 0;
        double length = grid.distance[dir];
        double nativeRise = (double) raw[j] - raw[i];
        if (Math.abs(nativeRise) > p.cliffSlope * length) return 0;
        double run = Math.max(0, length - radius);
        // The control height already includes the water's freeboard.
        double anchor = state.z[i];
        double high = state.z[j];
        if (high <= anchor + Math.max(nativeRise, run * minimumBankSlope)) return 0;
        rock.load(geology, state, j);
        double rise = rock.bankRise(state.z0[j] - anchor, run);
        double floor = Math.max(anchor + Math.max(nativeRise, rise),
            (double) state.z[flow.receiver[j]] + p.epsilon);
        return Math.max(0, high - Math.max(state.seaLevel, floor));
    }

    // A previously opened gorge can be deeper than both its new allowance and
    // the stable face. The new-incision budget is zero there: the source of a
    // failure is the exposed scarp itself. Do not excavate the bed again.
    // Each shoulder stands on its own; a low opposite bank does not hold it up.
    // Only the relief gained over the inherited native face counts, so a steep
    // hillside does not retreat as a thin skin on every small undercut.
    static boolean fails(double base, double bed, double shoulder, double shoulderBase, double rise) {
        return shoulder - bed - Math.max(0, shoulderBase - base) > rise;
    }

    private int failures;
    private int affected;
    private int touched;
    private double failedVolume;
    private long failureNs;

    // The test reads only heights, drainage and flags, and spreading changes none of them.
    private List<int[]> openScarps(SolveControl control) {
        var land = state.epochWriteMask.land();
        int n = grid.size, bands = bands(n);
        int[][] found = new int[bands][];
        var poll = new RegularPoll(control);
        parallel.forTasks(bands, b -> {
            int[] nodes = new int[16];
            int size = 0, visits = 0, to = LakeEvolution.edge(n, b + 1, bands);
            for (int i = land.nextSetBit(LakeEvolution.edge(n, b, bands)); i >= 0 && i < to; i = land.nextSetBit(i + 1)) {
                if ((visits++ & 4095) == 0) poll.check();
                if (state.z[i] >= state.z0[i] || flow.receiver[i] < 0
                    || NodeFlags.fixed(state.flags[i]) || state.lakeId.get(i) >= 0 || !unstable(i, wetRadius(i))) continue;
                if (size == nodes.length) nodes = java.util.Arrays.copyOf(nodes, 2 * size);
                nodes[size++] = i;
            }
            found[b] = java.util.Arrays.copyOf(nodes, size);
        });
        return List.of(found);
    }

    // Queue entries before first are accepted channel sites. They are never marked.
    private int scarps(int[] queue, byte[] marks, int first, int end, SolveControl control) {
        if (state.epochRead == null || !(state.epochRead.sideWallSlope > 0)) return end;
        long start = EvolutionMetrics.threadCpu();
        int from = end;
        touched = end;
        // Keyed lookup only. Keep only improvements that the current receiver
        // blocks, including those that have not put their bank on the queue.
        var waiting = new java.util.HashMap<Integer, Float>();
        for (int[] nodes : openScarps(control)) {
            control.check();
            for (int i : nodes) {
                failures++;
                end = spread(i, state.z[i], wetRadius(i), waiting, queue, marks, end);
            }
        }
        // Simultaneously settle competing scarps to the lowest reachable
        // profile, in any order the same: every bank keeps its best offer,
        // and a drain that settles lower releases the banks waiting on it.
        // An updated target is revisited, never debited twice.
        boolean again = failures > 0;
        while (again) {
            control.check();
            again = false;
            for (int k = first; k < end; k++) {
                if (k != first && (k & 4095) == 0) control.check();
                int i = queue[k];
                if (marks[i] != 2) continue;
                marks[i] = 3;
                end = spread(i, minimum[i], 0, waiting, queue, marks, end);
                again = true;
            }
        }
        affected = end - from;
        if (start >= 0) failureNs = EvolutionMetrics.threadCpu() - start;
        return end;
    }

    private int spread(int i, double toe, double radius, java.util.Map<Integer, Float> waiting,
                       int[] queue, byte[] marks, int end) {
        for (int dir = 0; dir < 8; dir++) {
            int j = i + grid.offset[dir];
            // Drainage and geometric eligibility are different relations. An
            // already eligible offer need not pass the i-to-j scarp tests.
            if (flow.receiver[j] == i && !waiting.isEmpty()) {
                Float blocked = waiting.get(j);
                if (blocked != null) end = settle(j, blocked, waiting, queue, marks, end);
            }
            if (yielding(i, j) != null || stream(j) || flow.receiver[j] < 0
                || !state.sameEpochBasin(i, flow.receiver[j])
                || state.floorRecord != null && state.floorRecord.step(j) != 0) continue;
            if ((dir & 1) != 0 && (yielding(i, i + grid.offset[dir - 1]) != null
                || yielding(i, i + grid.offset[(dir + 1) & 7]) != null)) continue;
            double length = grid.distance[dir];
            double nativeRise = (double) raw[j] - raw[i];
            if (Math.abs(nativeRise) > p.cliffSlope * length) continue;
            double rise = Math.max(nativeRise, state.epochRead.sideWallSlope * Math.max(0, length - radius));
            float geometric = up(Math.max(state.seaLevel, toe + rise));
            if (geometric >= (marks[j] == 0 ? state.z[j] : minimum[j])) continue;
            if (!waiting.isEmpty()) {
                Float blocked = waiting.get(j);
                if (blocked != null && blocked <= geometric) continue;
            }
            end = settle(j, geometric, waiting, queue, marks, end);
        }
        return end;
    }

    // The best offer to j, no lower than just above its drain as it stands now.
    private int settle(int j, float geometric, java.util.Map<Integer, Float> waiting,
                       int[] queue, byte[] marks, int end) {
        int r = flow.receiver[j];
        double exit = marks[r] == 0 ? state.z[r] : minimum[r];
        float stored = Math.max(geometric, up(exit + p.epsilon));
        if (stored > geometric) waiting.put(j, geometric);
        else if (!waiting.isEmpty()) waiting.remove(j);
        if (!(stored < state.z[j]) || marks[j] != 0 && stored >= minimum[j]) return end;
        if (marks[j] == 0) {
            queue[end++] = j;
            touched = end;
        }
        marks[j] = 2;
        minimum[j] = stored;
        return end;
    }

    private static float up(double value) {
        float stored = (float) value;
        return stored < value ? Math.nextUp(stored) : stored;
    }

    /** One dry node's proposed height. The first contact of a bank carries the demand of the whole bank. */
    private record Contact(int node, float target, double demand) {}

    // All demands read the accepted incision. Nothing moves before the ordered debits.
    private void undercut(int i, List<Contact> contacts, Work work) {
        if (flow.area[i] < p.areaChannel || flow.receiver[i] < 0 || !state.epochLandAllowed(i)
            || barrier(i, i) != null || !(state.lastDrop.get(i) > 0)) return;
        double radius = wetRadius(i);
        double allowance = 0.5 * state.lastDrop.get(i) * Math.min(1, p.channelWidth(flow.area[i]) / grid.spacing);
        double[] need = work.need;
        for (int side = 2; side <= 6; side += 4) {
            int normal = (flow.direction[i] + side) & 7;
            double sum = 0;
            for (int a = -1; a <= 1; a++) {
                int dir = (normal + a) & 7;
                need[dir] = demand(i, dir, radius, work.rock);
                sum += need[dir];
            }
            if (!(sum > 0)) continue;
            double scale = Math.min(1, allowance / sum), demand = sum;
            for (int a = -1; a <= 1; a++) {
                int dir = (normal + a) & 7;
                if (need[dir] <= 0) continue;
                int j = i + grid.offset[dir];
                contacts.add(new Contact(j, up(state.z[j] - scale * need[dir]), demand));
                demand = 0;
            }
        }
    }

    private List<List<Contact>> undercuts(int[] sites, int count, SolveControl control) {
        int bands = bands(count);
        List<List<Contact>> result = new ArrayList<>(bands);
        for (int b = 0; b < bands; b++) result.add(new ArrayList<>());
        var poll = new RegularPoll(control);
        parallel.forTasks(bands, b -> {
            var work = new Work();
            var contacts = result.get(b);
            for (int k = LakeEvolution.edge(count, b, bands), to = LakeEvolution.edge(count, b + 1, bands); k < to; k++) {
                if ((k & 1023) == 0) poll.check();
                undercut(sites[k], contacts, work);
            }
        });
        return result;
    }

    // This operation starts after all incision workers have joined and before TRANSPORT
    // takes the ordered lowering sum. Each dry cell is in the tail at most once and
    // cannot be a channel donor. Float scratch is no longer needed for bed minima.
    void retreat(LakeEvolution lakes, int count, SolveControl control, int epoch) {
        if (state.supply == null || geology == null) return;
        long start = EvolutionMetrics.threadCpu();
        int[] queue = lakes.scratchNodes();
        byte[] marks = lakes.scratchMarks();
        int end = count;
        int contacts = 0, paid = 0;
        double released = 0.0, demandSum = 0.0;
        double castTotal = 0.0, supplyTotal = 0.0, rounding = 0.0;
        try {
            for (List<Contact> band : undercuts(queue, count, control)) {
                control.check();
                for (Contact contact : band) {
                    int j = contact.node;
                    contacts++;
                    demandSum += contact.demand;
                    if (marks[j] == 0) {
                        marks[j] = 1;
                        queue[end++] = j;
                        minimum[j] = contact.target;
                    } else {
                        minimum[j] = Math.min(minimum[j], contact.target);
                    }
                }
            }
            end = scarps(queue, marks, count, end, control);
            for (int k = count; k < end; k++) {
                if (((k - count) & 4095) == 0) control.check();
                int i = queue[k];
                float target = minimum[i];
                double drop = (double) state.z[i] - target;
                if (!(drop > 0)) continue;
                state.epochWriteMask.admitCollapse(i);
                state.z[i] = target;
                state.takeAlluvium(i, drop);
                float before = state.supply.get(i);
                state.supply.add(i, (float) drop);
                if (metrics) {
                    double added = (double) state.supply.get(i) - before;
                    castTotal += (float) drop;
                    supplyTotal += added;
                    rounding += added - drop;
                }
                if (marks[i] == 3) failedVolume += drop;
                released += drop;
                paid++;
            }
        } finally {
            for (int k = count; k < Math.max(end, touched); k++) marks[queue[k]] = 0;
        }
        if (metrics) DiagnosticLine.print("RTF_SECTION epoch=", epoch, " contacts=", contacts, " paid=", paid,
            " volume=", released * grid.cellArea(), " demand=", demandSum * grid.cellArea(),
            " scarps=", failures, " extra=", affected, " scarpVolume=", failedVolume * grid.cellArea(),
            " failureNs=", failureNs, " castVolume=", castTotal * grid.cellArea(), " supplyVolume=", supplyTotal * grid.cellArea(),
            " roundingVolume=", rounding * grid.cellArea(),
            " narrower=", total.narrower, " reserved=", total.wetLoss, " cpuNs=", start < 0 ? -1L : EvolutionMetrics.threadCpu() - start);
    }

    // An unloaded column only gives an upper bound. It is returned where that already leaves r alone.
    private double linkFloor(int i, int r, double distance, StreamPowerIncision.Profile rock) {
        if (geology == null) return minimum(i) - state.slopeLimit(i, r, distance, p) * distance;
        double inheritedRise = StreamPowerIncision.Geology.inherited(state, p, i, r, distance);
        double depth = (double) state.z0[i] - minimum(i);
        double highest = minimum(i) - Math.max(StreamPowerIncision.Profile.gentlest(state, i, depth), inheritedRise) * distance;
        if (highest <= minimum(r)) return highest;
        rock.load(geology, state, i);
        rock.at(depth);
        return minimum(i) - Math.max(rock.slope, inheritedRise) * distance;
    }

    // The read side cut ramps a bank at the side-wall slope over at least
    // sideReach blocks. A shoulder that gained more relief than that ramp, or
    // than the side wall across a wider cell, cannot be drawn as a bank. It
    // fails back to the side wall.
    private boolean unstable(int i, double radius) {
        int dir = (flow.direction[i] + 2) & 7;
        var read = state.epochRead;
        double rise = read.sideWallSlope * Math.max(grid.distance[dir] - radius, read.sideReach);
        return face(i, i + grid.offset[dir], rise) || face(i, i - grid.offset[dir], rise);
    }

    private boolean face(int i, int j, double rise) {
        return state.active(j) && fails(state.z0[i], state.z[i], state.z[j], state.z0[j], rise);
    }

    private static int bands(int n) {
        return Math.min(MAX_BANDS, Math.ceilDiv(n, BAND_NODES));
    }

    private void compute(int[] order, SolveControl control, boolean terminal) {
        int bands = bands(flow.stackSize);
        int[] lengths = new int[bands];
        Work[] parts = new Work[bands];
        var poll = new RegularPoll(control);
        parallel.forTasks(bands, b -> parts[b] = survey(b, bands, order, lengths, poll));
        control.check();
        for (Work part : parts) total.count(part);
        // A receiver's own confluence is settled before its donors read it.
        flow.cuts.downstreamFirst(flow, parallel, (chunk, from, to) -> join(parts, from, to, poll));
        control.check();
        if (metrics && terminal) {
            var work = new Work();
            for (int b = 0; b < bands; b++) {
                control.check();
                int from = LakeEvolution.edge(flow.stackSize, b, bands);
                for (int k = from; k < from + lengths[b]; k++) {
                    int i = flow.stack[order[k]];
                    if (!(flow.area[i] >= p.areaChannel)) continue;
                    double depth = section(i, work);
                    if (joints(work) != 0) depth = Math.min(depth, confluence(i));
                    profile(i, (flow.direction[i] + 2) & 7, depth, work.left, work.right);
                }
            }
        }
        // All tributaries constrain the same downstream bed before any material moves.
        flow.cuts.upstreamFirst(flow, parallel, (chunk, from, to) -> holdBack(order, lengths, from, to, poll));
        control.check();
    }

    // The band of a stack position, the inverse of LakeEvolution.edge().
    private int band(int at, int bands) { return (int) (((at + 1L) * bands - 1) / flow.stackSize); }

    private void join(Work[] parts, int from, int to, RegularPoll poll) {
        Work work = null;
        for (int at = from; at < to; ) {
            poll.check();
            int band = band(at, parts.length);
            List<Joint> joints = parts[band].joints;
            int k = 0;
            for (int end = joints.size(); k < end; ) {
                int middle = (k + end) >>> 1;
                if (joints.get(middle).at < at) k = middle + 1;
                else end = middle;
            }
            at = LakeEvolution.edge(flow.stackSize, band + 1, parts.length);
            for (; k < joints.size() && joints.get(k).at < to; k++) {
                var joint = joints.get(k);
                int i = flow.stack[joint.at];
                double shared = confluence(i);
                if (work == null) work = new Work();
                if (shared == 0) work.zero[Stop.JOINT.ordinal()] += joint.sides;
                accept(i, Math.min(joint.depth, shared), work);
            }
        }
        if (work != null) synchronized (total) { total.count(work); }
    }

    private void holdBack(int[] order, int[] lengths, int from, int to, RegularPoll poll) {
        var rock = new StreamPowerIncision.Profile();
        int held = 0;
        for (int at = to; at > from; ) {
            poll.check();
            int band = band(at - 1, lengths.length), first = LakeEvolution.edge(flow.stackSize, band, lengths.length);
            int k = java.util.Arrays.binarySearch(order, first, first + lengths[band], at);
            for (k = k < 0 ? ~k : k; k > first && order[k - 1] >= from; ) {
                int i = flow.stack[order[--k]], r = flow.receiver[i];
                if (!stream(r) || !state.epochLandAllowed(r) || NodeFlags.fixed(state.flags[r])
                    || !state.sameEpochBasin(i, r)) continue;
                double floor = linkFloor(i, r, grid.distance[flow.direction[i]], rock);
                if (floor > minimum(r)) {
                    require(r, floor);
                    held++;
                }
            }
            at = first;
        }
        if (held != 0) synchronized (total) { backwater += held; }
    }

    // Lists the stack positions of the band's stream sites at the start of its own range of the borrowed column.
    private Work survey(int band, int bands, int[] order, int[] lengths, RegularPoll poll) {
        var work = new Work();
        int from = LakeEvolution.edge(flow.stackSize, band, bands), to = LakeEvolution.edge(flow.stackSize, band + 1, bands);
        int put = from;
        for (int at = from; at < to; at++) {
            if ((at & 4095) == 0) poll.check();
            int i = flow.stack[at];
            minimum[i] = state.z[i];
            work.lowest = Math.min(work.lowest, state.z[i]);
            work.highest = Math.max(work.highest, state.z[i]);
            if (NodeFlags.fixed(state.flags[i]) || !state.epochLandAllowed(i) || flow.receiver[i] < 0) continue;
            if (!stream(i)) {
                // Dry flanks use their local slope law, not a second river floor.
                minimum[i] = Float.NEGATIVE_INFINITY;
                continue;
            }
            order[put++] = at;
            double depth = section(i, work);
            int joints = joints(work);
            if (joints == 0) accept(i, depth, work);
            else work.joints.add(new Joint(at, depth, joints));
        }
        lengths[band] = put - from;
        return work;
    }

    private double maxDepth(int i) {
        return Math.min(p.maxIncision, Math.max(0, raw[i] - state.seaLevel));
    }

    private double section(int i, Work work) {
        double maxDepth = maxDepth(i);
        double budget = maxDepth * Math.max(grid.spacing, p.channelWidth(flow.area[i]));
        int direction = (flow.direction[i] + 2) & 7;
        bank(i, direction, maxDepth, budget, work.left, work);
        bank(i, direction ^ 4, maxDepth, budget, work.right, work);
        return Math.min(work.left.depth, work.right.depth);
    }

    private static int joints(Work work) {
        return (work.left.stop == Stop.JOINT ? 1 : 0) + (work.right.stop == Stop.JOINT ? 1 : 0);
    }

    private double confluence(int i) {
        int r = flow.receiver[i];
        return Math.min(maxDepth(i), Math.max(0, state.z0[r] - minimum(r)));
    }

    private void accept(int i, double depth, Work work) {
        if (depth == 0) work.noCapacity++;
        if (state.z0[i] - state.z[i] > depth) work.inherited++;
        require(i, state.z0[i] - depth);
        work.sites++;
    }

    private void profile(int i, int dir, double depth, Side left, Side right) {
        double min = raw[i], max = raw[i];
        int radius = (int) Math.round(64.0 / grid.distance[dir]);
        for (int sign : new int[]{-1, 1}) {
            int j = i;
            for (int n = 0; n < radius; n++) {
                j += sign * grid.offset[dir];
                if (!state.active(j) || state.epochOwned[j] == 0) {
                    max = Double.NaN;
                    break;
                }
                min = Math.min(min, raw[j]);
                max = Math.max(max, raw[j]);
            }
        }
        DiagnosticLine.print("RTF_BANK x=", state.epochOriginX + i % grid.width * grid.spacing,
            " z=", state.epochOriginZ + i / grid.width * grid.spacing, " base=", raw[i],
            " slope=", state.criticalSlopeAt(i), " left=", left.width, " right=", right.width,
            " heightL=", left.relief, " heightR=", right.relief, " area=", flow.area[i],
            " relief=", max - min, " depth=", depth, " toeL=", left.toe, " toeR=", right.toe,
            " stopL=", left.stop, " stopR=", right.stop);
    }

    void count(int n, double recovered) {
        constrained += n;
        avoided += recovered * grid.cellArea();
    }

    void publish(int epoch, double transport, double balance) {
        if (!metrics) return;
        var stops = new StringBuilder("RTF_TOE epoch=").append(epoch).append(" sites=").append(total.sites)
            .append(" blocked=").append(total.noCapacity).append(" bedSteps=").append(total.bedSteps)
            .append(" dryHistory=").append(total.dryHistory).append(" budget=").append(total.budgetStops);
        for (Stop stop : Stop.values()) {
            stops.append(" ").append(stop).append("=").append(total.reasons[stop.ordinal()]);
            stops.append(" zero").append(stop).append("=").append(total.zero[stop.ordinal()]);
        }
        System.err.println(stops);
        System.err.println("RTF_CAPACITY epoch=" + epoch + " sites=" + total.sites + " inherited=" + total.inherited
            + " backwater=" + backwater + " constrained=" + constrained + " avoided=" + avoided
            + " transport=" + transport + " balance=" + balance + " cpuNs=" + cpuNs);
    }
}
