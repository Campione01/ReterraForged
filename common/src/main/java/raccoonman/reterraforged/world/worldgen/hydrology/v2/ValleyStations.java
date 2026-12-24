package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;

/**
 * Measures the cross sections of valley walks. Every lane has its own terrain sampler and the walks keep their sections in
 * order, so the result is the same for any worker count. Calls and closure belong to one coordinator.
 */
final class ValleyStations implements AutoCloseable {
    /** Successive stations of one task, a few milliseconds of work. */
    private static final int TURN = 64;

    record Section(ValleyClassification.Station station, double left, double right, double nx, double nz) {}

    /** The part of a reach between two cuts. Its stations lie at equal steps along the arc, both ends included. */
    static final class Walk {
        final ChannelNetwork.Stream stream;
        final int streamId, reach, outlet;
        final double[] arc;
        final double from, to;
        final List<ValleyClassification.LineageSpan> lineage;
        private final int steps;
        /** One per station after {@link #measure}, null where the walk leaves the owned ground. */
        Section[] sections;

        Walk(ChannelNetwork.Stream stream, int streamId, int reach, int outlet, double[] arc, double from, double to,
             List<ValleyClassification.LineageSpan> lineage, double spacing) {
            this.stream = stream;
            this.streamId = streamId;
            this.reach = reach;
            this.outlet = outlet;
            this.arc = arc;
            this.from = from;
            this.to = to;
            this.lineage = lineage;
            steps = Math.max(2, (int) Math.ceil((to - from) / Math.max(4.0, spacing * 0.5)));
        }

        int stations() { return steps + 1; }

        private double at(int station) {
            return station == steps ? to : from + (double) station / steps * (to - from);
        }
    }

    private record Lane(TerraceDrainage.HeightSource terrain, BlockSample sample, BlockSample probe) {
        Lane(TerraceDrainage.HeightSource terrain) { this(terrain, new BlockSample(), new BlockSample()); }
    }

    private final HydrologyInput in;
    private final ErosionState state;
    private final FluvialReader reader;
    private final SolveControl control;
    private final Lane[] lanes;
    private final RowParallel rows;

    ValleyStations(HydrologyInput in, ErosionState state, FluvialReader reader, SolveControl control) {
        this.in = in;
        this.state = state;
        this.reader = reader;
        this.control = control;
        var source = in.blockBase == null ? null : in.blockBase.source();
        var parallel = in.erosion.threads > 1 && source instanceof TerraceDrainage.ParallelHeightSource p ? p : null;
        lanes = new Lane[parallel == null ? 1 : Math.min(16, in.erosion.threads)];
        for (int i = 0; i < lanes.length; i++) lanes[i] = new Lane(parallel == null ? source : parallel.pointSampler());
        rows = parallel == null ? null : new RowParallel(lanes.length, in.threadFactory, control);
    }

    /** Fills the sections of all walks. After an exception none of them may be used. */
    void measure(List<Walk> walks) {
        int[] first = new int[walks.size() + 1];
        for (int i = 0; i < walks.size(); i++) {
            var walk = walks.get(i);
            walk.sections = new Section[walk.stations()];
            first[i + 1] = Math.addExact(first[i], walk.stations());
        }
        int count = first[walks.size()], turns = Math.ceilDiv(count, TURN);
        if (rows != null) {
            rows.forLanes(lanes.length, turns, (lane, turn) -> turn(walks, first, lanes[lane], turn));
            return;
        }
        for (int turn = 0; turn < turns; turn++) {
            control.check();
            turn(walks, first, lanes[0], turn);
        }
    }

    private void turn(List<Walk> walks, int[] first, Lane lane, int turn) {
        int at = turn * TURN, end = Math.min(first[first.length - 1], at + TURN);
        int found = java.util.Arrays.binarySearch(first, at);
        for (int w = found < 0 ? -found - 2 : found; at < end; w++) {
            var walk = walks.get(w);
            for (int stop = Math.min(end, first[w + 1]); at < stop; at++) {
                walk.sections[at - first[w]] = section(walk, walk.at(at - first[w]), lane);
            }
        }
    }

    private Section section(Walk walk, double at, Lane lane) {
        var stream = walk.stream;
        double[] arc = walk.arc;
        double x = ChannelNetwork.valueAt(stream.x, arc, at), z = ChannelNetwork.valueAt(stream.z, arc, at);
        int ix = (int) Math.round(x), iz = (int) Math.round(z);
        double raw = lane.terrain.height(ix, iz);
        if (!Double.isFinite(raw)) return null;
        var sample = lane.sample;
        reader.sample(ix, iz, raw, sample);
        if (!sample.owned) return null;
        int q = Math.min(arc.length - 2, ChannelNetwork.atOrBefore(arc, at));
        double dx = stream.x[q + 1] - stream.x[q], dz = stream.z[q + 1] - stream.z[q];
        double len = Math.hypot(dx, dz);
        if (!(len > 0)) return null;
        double nx = -dz / len, nz = dx / len;
        double width = ChannelNetwork.valueAt(stream.width, arc, at);
        double bed = ChannelNetwork.valueAt(stream.bed, arc, at);
        double bank = ChannelNetwork.valueAt(stream.water, arc, at) + in.network.freeboard;
        int node = stream.nodes[Math.max(0, Math.min(stream.nodes.length - 1,
            (int) Math.round(ChannelNetwork.valueAt(stream.param, arc, at))))];
        double cover = state.alluvium == null ? 0 : state.alluvium[node];
        // Native cover never exceeds alluviumMax. Use the exact opening balance when the solve retained it.
        double opening = state.openingNativeCover == null ? in.erosion.alluviumMax : state.openingNativeCover[node];
        double incision = Math.max(0, raw - opening - (sample.height - cover));
        double left = floor(walk.streamId, x, z, nx, nz, width, bank, lane);
        double right = floor(walk.streamId, x, z, -nx, -nz, width, bank, lane);
        return new Section(new ValleyClassification.Station(at, x, z, bed, incision, cover,
            ChannelNetwork.clamp01(reader.sideHardness(ix, iz)), state.epochDrivers.bankResistance(node), width, left + right),
            left, right, nx, nz);
    }

    private double floor(int streamId, double x, double z, double nx, double nz, double width, double bank, Lane lane) {
        var probe = lane.probe;
        double last = 0;
        double step = Math.max(1.0, width * 0.5);
        for (double d = Math.min(step, width * 2); d <= width * 2; d += step) {
            int ix = (int) Math.round(x + nx * d), iz = (int) Math.round(z + nz * d);
            double raw = lane.terrain.height(ix, iz);
            if (!Double.isFinite(raw)) break;
            reader.sample(ix, iz, raw, probe);
            if (!probe.owned || probe.height > bank + 0.5
                    || Double.isFinite(probe.water) && (probe.landform != BlockSample.CHANNEL || probe.stream != streamId)) break;
            last = d;
        }
        return last;
    }

    @Override public void close() {
        if (rows != null) rows.close();
    }
}
