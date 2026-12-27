package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongConsumer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverKindRules.Stations;

/** Looks at the land along every river of a network and gives the rivers their {@link RiverKinds}, the same way in both modes. */
final class RiverKindSurvey {
    private static final boolean METRICS = Boolean.getBoolean("rtf.fluvial.memoryMetrics");
    private static final double VALLEY_MOST_BLOCKS = 400.0;

    private final ChannelNetwork network;
    private final ErosionState state;
    private final float[] terrain;
    private final double gridX, gridZ;
    private final RiverKinds.Land land;
    private final Stations[] rivers;

    private RiverKindSurvey(ChannelNetwork network, ErosionState state, float[] terrain, double gridX, double gridZ, RiverKinds.Land land) {
        this.network = network;
        this.state = state;
        this.terrain = terrain;
        this.gridX = gridX;
        this.gridZ = gridZ;
        this.land = land;
        this.rivers = new Stations[network.streams.size()];
    }

    /**
     * The kinds of every river of the network, null for one that has no nodes of its own. For the coordinator, which owns the workers.
     *
     * @param terrain final ground of every node in blocks, and the ground without rivers at those that are not active
     * @param scratch told the heap bytes that this needs before any of them exists, and 0 at the end
     */
    static RiverKinds[] run(ChannelNetwork network, ErosionState state, float[] terrain, double gridX, double gridZ, RiverKinds.Land land,
                            RowParallel workers, LongConsumer scratch, BlockCompositionAssembly.Lease lease) {
        int size = network.streams.size();
        if (size == 0) return new RiverKinds[0];
        long held = 0, stations = 0, all = 0, rules = 0;
        for (var stream : network.streams) if (stream.nodes.length > 0) {
            int n = stream.mouthVertex + 1;
            all += n;
            held += RiverKinds.mostBytes(n);
            stations += Stations.bytes(n);
            // Concurrent means, their prefixes, pale masks, width sort, rules and both short-piece passes.
            rules += 8 * AdaptiveLeaves.arrayBytes(8L * (n + 1)) + 2 * AdaptiveLeaves.arrayBytes(4L * (n + 1))
                + 3 * AdaptiveLeaves.arrayBytes(n);
        }
        long column = land.column() == null ? state.regions.array((long) Float.BYTES * state.lattice.size) : 0;
        long sorted = 2 * state.regions.array(8L * all);
        long sea = AdaptiveLeaves.arrayBytes(size) + AdaptiveLeaves.arrayBytes(4L * size);
        long bytes = stations + 2 * AdaptiveLeaves.arrayBytes(8L * size) + Math.max(Math.max(column, sorted), Math.max(sea, rules));
        lease.reserveRequired(RiverTable.PART, held);
        try {
            scratch.accept(bytes);
            long before = System.nanoTime();
            var working = new LongAdder();
            var survey = new RiverKindSurvey(network, state, terrain, gridX, gridZ, land);
            var kinds = new RiverKinds[size];
            survey.look(workers, working);
            survey.sumDrainage(workers);
            survey.rankSediment();
            survey.goSeaward();
            workers.forTasks(kinds.length, r -> {
                long from = System.nanoTime();
                if (survey.rivers[r] != null) {
                    kinds[r] = RiverKindRules.decide(survey.rivers[r], land.climate() == null ? null : land.paleRock(), state.gorges);
                }
                working.add(System.nanoTime() - from);
            });
            if (METRICS) survey.report(kinds, System.nanoTime() - before, working.sum());
            long live = 0;
            for (var kind : kinds) if (kind != null) live += kind.bytes();
            lease.allocated(RiverTable.PART, live);
            held -= live;
            return kinds;
        } finally {
            scratch.accept(0);
            lease.releaseReserved(RiverTable.PART, held);
        }
    }

    private void look(RowParallel workers, LongAdder working) {
        workers.forTasks(rivers.length, r -> {
            long from = System.nanoTime();
            var stream = network.streams.get(r);
            if (stream.nodes.length > 0) rivers[r] = stations(stream);
            working.add(System.nanoTime() - from);
        });
    }

    private Stations stations(ChannelNetwork.Stream stream) {
        var s = new Stations(stream.mouthVertex + 1, state.seaLevel);
        float[] area = land.routing().area;
        double widest = 0;
        for (int i = 0; i < s.count; i++) {
            int node = stream.nodes[Math.clamp(Math.round(stream.param[i]), 0, stream.nodes.length - 1)];
            s.node[i] = node;
            s.param[i] = stream.param[i];
            s.along[i] = i == 0 ? 0 : s.along[i - 1] + Math.hypot(stream.x[i] - stream.x[i - 1], stream.z[i] - stream.z[i - 1]);
            s.profile(stream, i);
            s.catchment[i] = area[node] / 1e6;
            s.width[i] = WidthLaw.hydraulicWidth(area[node]);
            s.erodibility[i] = state.kRock[node];
            s.cliff[i] = land.rock() == null ? 0 : (land.rock()[node] & 0xff) / 255.0;
            if (land.climate() != null) {
                s.runoff[i] = land.climate().weightAt(s.blockX[i], s.blockZ[i]);
                s.biome[i] = land.climate().biomeAt(s.blockX[i], s.blockZ[i]);
            }
            widest = Math.max(widest, s.width[i]);
        }
        double most = Math.min(VALLEY_MOST_BLOCKS, 4 * widest + 40);
        for (int i = 0; i < s.count; i++) s.valley[i] = openBlocks(stream, s, i, most) / s.width[i];
        return s;
    }

    /** Blocks of ground on both sides of a river that lie no higher than its flood would reach, up to the first that does. */
    private double openBlocks(ChannelNetwork.Stream stream, Stations s, int i, double most) {
        double width = s.width[i], half = Math.max(1.5 * width, state.lattice.spacing), step = 0.5 * state.lattice.spacing;
        double back = Math.max(0, s.along[i] - half), on = Math.min(s.along[s.count - 1], s.along[i] + half);
        double dx = ChannelNetwork.valueAt(stream.x, s.along, on) - ChannelNetwork.valueAt(stream.x, s.along, back);
        double dz = ChannelNetwork.valueAt(stream.z, s.along, on) - ChannelNetwork.valueAt(stream.z, s.along, back);
        double length = Math.hypot(dx, dz);
        if (!(length > 0)) return width;
        double top = stream.water[i] + Math.max(4.0, 0.35 * width), open = 0;
        for (int side = -1; side <= 1; side += 2) {
            for (double d = step; d < most; d += step) {
                if (d > 0.5 * width && !open(stream.x[i] - side * d * dz / length, stream.z[i] + side * d * dx / length, top)) break;
                open += step;
            }
        }
        return open;
    }

    private boolean open(double x, double z, double top) {
        var lattice = state.lattice;
        int column = (int) Math.round((x - gridX) / lattice.spacing), row = (int) Math.round((z - gridZ) / lattice.spacing);
        if (column < 0 || column >= lattice.width || row < 0 || row >= lattice.height) return false;
        int node = row * lattice.width + column;
        return state.active(node) && !state.wall(node) && terrain[node] <= top;
    }

    /** Three sums down the drainage in one column, each read at the rivers before the next one takes its place. */
    private void sumDrainage(RowParallel workers) {
        var lattice = state.lattice;
        float[] column = land.column() == null ? new float[lattice.size] : land.column();
        RiverLoad.sum(state, land.routing(), node -> terrain[node] - state.z0[node], column, workers);
        for (var s : rivers) if (s != null) for (int i = 0; i < s.count; i++) s.sediment[i] = Math.max(0f, column[s.node[i]]);

        count(column, workers, false);
        boolean dry = false;
        for (int r = 0; r < rivers.length; r++) {
            var s = rivers[r];
            if (s == null) continue;
            for (int i = 0; i < s.count; i++) {
                s.wetShare[i] = Math.max(1f, column[s.node[i]]);
                s.sediment[i] /= s.wetShare[i];
                dry |= s.dry(i);
            }
        }
        if (!dry) {
            for (var s : rivers) if (s != null) Arrays.fill(s.wetShare, 1.0);
            return;
        }
        count(column, workers, true);
        for (int r = 0; r < rivers.length; r++) {
            var s = rivers[r];
            if (s != null) for (int i = 0; i < s.count; i++) s.wetShare[i] = column[s.node[i]] / s.wetShare[i];
        }
    }

    /** How many nodes drain through every node, itself included, or how many of them are not dry. */
    private void count(float[] column, RowParallel workers, boolean wetOnly) {
        int width = state.lattice.width;
        workers.forRows(state.lattice.height, (from, to) -> {
            for (int i = from * width, end = to * width; i < end; i++) {
                column[i] = state.active(i) && (!wetOnly || state.runoff[i] >= RiverKindRules.WET_RUNOFF) ? 1f : 0f;
            }
        });
        RiverLoad.passOn(land.routing(), column, workers);
    }

    private void rankSediment() {
        int all = 0;
        for (var s : rivers) if (s != null) all += s.count;
        double[] sorted = new double[all];
        int filled = 0;
        for (var s : rivers) {
            if (s == null) continue;
            System.arraycopy(s.sediment, 0, sorted, filled, s.count);
            filled += s.count;
        }
        Arrays.sort(sorted);
        for (var s : rivers) if (s != null) for (int i = 0; i < s.count; i++) s.sediment[i] = lower(sorted, s.sediment[i]) / (double) all;
    }

    /** How many of the sorted values are less. */
    private static int lower(double[] sorted, double value) {
        int from = 0, to = sorted.length;
        while (from < to) {
            int middle = (from + to) >>> 1;
            if (sorted[middle] < value) from = middle + 1;
            else to = middle;
        }
        return from;
    }

    /** Follows every river to the sea. A river is asked for only after the one it flows into. */
    private void goSeaward() {
        boolean[] done = new boolean[rivers.length];
        int[] way = new int[rivers.length];
        for (int r = 0; r < rivers.length; r++) {
            int length = 0;
            for (int at = r; at >= 0 && !done[at]; at = network.streams.get(at).receivingStream) {
                done[at] = true;
                way[length++] = at;
            }
            while (length > 0) seaward(way[--length]);
        }
    }

    private void seaward(int river) {
        var s = rivers[river];
        if (s == null) return;
        var stream = network.streams.get(river);
        double rest, width;
        int last = s.count - 1;
        if (stream.receivingStream >= 0) {
            var receiver = rivers[stream.receivingStream];
            if (receiver == null) return;
            int join = stream.joinStation >= 0 ? Math.min(stream.joinStation, receiver.count - 1)
                : nearest(network.streams.get(stream.receivingStream), receiver.count, stream.x[last], stream.z[last]);
            rest = receiver.toSea[join];
            width = receiver.seaWidth[join];
        } else {
            boolean sea = network.reaches.get(stream.reaches[stream.reaches.length - 1]).oceanMouth;
            if (!sea || s.water[last] - s.seaLevel > RiverKindRules.MOUTH_LEVEL_BLOCKS) return;
            rest = 0;
            width = s.width[last];
        }
        for (int i = 0; i < s.count; i++) {
            s.toSea[i] = rest + s.along[last] - s.along[i];
            s.seaWidth[i] = width;
        }
    }

    private static int nearest(ChannelNetwork.Stream stream, int count, double x, double z) {
        int found = 0;
        double least = Double.POSITIVE_INFINITY;
        for (int i = 0; i < count; i++) {
            double dx = stream.x[i] - x, dz = stream.z[i] - z, distance = dx * dx + dz * dz;
            if (distance >= least) continue;
            least = distance;
            found = i;
        }
        return found;
    }

    private void report(RiverKinds[] kinds, long wallNanos, long workingNanos) {
        int pieces = 0, changes = 0;
        double blocks = 0;
        for (int r = 0; r < rivers.length; r++) {
            if (rivers[r] == null) continue;
            pieces += kinds[r].pieces();
            changes += kinds[r].changes();
            blocks += rivers[r].along[rivers[r].count - 1];
        }
        System.err.println("RTF_KINDS rivers=" + rivers.length + " blocks=" + Math.round(blocks) + " pieces=" + pieces + " changes=" + changes
            + " wallMillis=" + wallNanos / 1_000_000 + " riverMillis=" + workingNanos / 1_000_000);
    }
}
