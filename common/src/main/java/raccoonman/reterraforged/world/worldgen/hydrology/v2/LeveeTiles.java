package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/** Every node belongs to one tile. Its strips arrive in river, bank and station order, including ties. */
final class LeveeTiles {
    static final int SIDE = 64;
    private static final int AREA = SIDE * SIDE;

    private LeveeTiles() {}

    static void draw(RiverLevees run, BitSet[] dry, RowParallel rows) {
        int rivers = run.net.streams.size();
        int across = Math.ceilDiv(run.in.width, SIDE), tiles = across * Math.ceilDiv(run.in.height, SIDE);
        long bytes = 3 * AdaptiveLeaves.arrayBytes(4L * (tiles + 1)) + AdaptiveLeaves.arrayBytes(8L * rivers)
            + RiverWork.bytes(rivers);
        // Seven double columns, two strip references and up to two records per vertex.
        for (var s : run.net.streams) if (eligible(s)) bytes += 512L + 240L * s.x.length;
        var lease = run.in.control.riverLease();
        lease.reserveRequired(RiverLevees.PART, bytes);
        try {
            var banks = new LeveeBank[rivers];
            RiverWork.longest(rows, rows.threads(), rivers, k -> run.net.streams.get(k).mouthVertex, (lane, k) -> {
                if (!eligible(run.net.streams.get(k))) return;
                banks[k] = new LeveeBank(run, k);
                banks[k].draw(dry == null ? null : dry[k]);
            });
            int[] start = new int[tiles + 1], used = new int[tiles];
            index(banks, across, start, null);
            int count = 0;
            for (int t = 0; t < tiles; t++) {
                if (start[t + 1] != 0) used[count++] = t;
                start[t + 1] = Math.addExact(start[t], start[t + 1]);
            }
            if (count == 0) return;
            int lanes = Math.min(count, rows.threads()), intervals = run.lengths.intervals();
            long extra = AdaptiveLeaves.arrayBytes(8L * start[tiles]) + RiverWork.bytes(lanes)
                + lanes * (1024L + 21L * AREA + AdaptiveLeaves.arrayBytes(2L * intervals));
            lease.reserveRequired(RiverLevees.PART, extra);
            bytes += extra;
            var strips = new LeveeBank.Strip[start[tiles]];
            index(banks, across, start.clone(), strips);
            var output = new Tile[lanes];
            Arrays.setAll(output, i -> new Tile(run.in.width, intervals));
            for (int first = 0; first < count; first += lanes) {
                int base = first, n = Math.min(count - first, lanes);
                RiverWork.longest(rows, n, n, i -> start[used[base + i] + 1] - start[used[base + i]], (lane, i) -> {
                    int t = used[base + i];
                    output[i].project(t % across * SIDE, t / across * SIDE, strips, start[t], start[t + 1]);
                });
                for (int i = 0; i < n; i++) output[i].commit(run.patch);
            }
            for (var tile : output) run.lengths.merge(tile.lengths);
        } finally {
            lease.releaseReserved(RiverLevees.PART, bytes);
        }
    }

    private static boolean eligible(ChannelNetwork.Stream s) {
        return s.nodes.length > 0 && s.kinds != null && s.forkStation < 0 && s.mouthVertex > 0;
    }

    private static void index(LeveeBank[] banks, int across, int[] offsets, LeveeBank.Strip[] strips) {
        for (var bank : banks) {
            if (bank == null) continue;
            for (int i = 0; i < bank.count; i++) {
                var strip = bank.strips[i];
                for (int z = strip.z0() / SIDE; z <= strip.z1() / SIDE; z++) {
                    for (int x = strip.x0() / SIDE; x <= strip.x1() / SIDE; x++) {
                        int tile = z * across + x;
                        if (strips == null) offsets[tile + 1]++;
                        else strips[offsets[tile]++] = strip;
                    }
                }
            }
        }
    }

    static final class Tile {
        private final int width;
        private final LeveeLength lengths;
        private final int[] owners = new int[AREA], stations = new int[AREA];
        private final float[] distances = new float[AREA], levels = new float[AREA], heights = new float[AREA];
        private final byte[] shapes = new byte[AREA];
        int x, z;

        Tile(int width, int intervals) {
            this.width = width;
            lengths = new LeveeLength(intervals);
        }

        void project(int x, int z, LeveeBank.Strip[] strips, int first, int end) {
            this.x = x;
            this.z = z;
            Arrays.fill(distances, Float.POSITIVE_INFINITY);
            for (int i = first; i < end; i++) strips[i].bank().project(strips[i], this, lengths);
        }

        void offer(int key, int river, int interval, double d, double level, double elevation, byte shape, double prior) {
            int i = (key / width - z) * SIDE + (key % width - x);
            float height = (float) Math.max(level, elevation);
            if (height == prior || (float) d >= distances[i]) return;
            distances[i] = (float) d;
            owners[i] = river;
            stations[i] = interval;
            levels[i] = (float) level;
            heights[i] = height;
            shapes[i] = shape;
        }

        void commit(LeveePatch patch) {
            for (int i = 0; i < AREA; i++) {
                if (distances[i] == Float.POSITIVE_INFINITY) continue;
                int key = (z + i / SIDE) * width + x + i % SIDE;
                patch.offer(key, owners[i], stations[i], distances[i], levels[i], heights[i], shapes[i]);
            }
        }
    }
}
