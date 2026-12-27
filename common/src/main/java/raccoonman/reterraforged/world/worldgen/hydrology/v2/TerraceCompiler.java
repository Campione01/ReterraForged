package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

/** Compile sparse committed floor stamps with checked live basin and station lineage. */
final class TerraceCompiler {
    private TerraceCompiler() {}

    interface Floors {
        int size();
        int node(int at);
        int epoch(int at);
        long sourceBasin(int at);
        long sourceReach(int at);
        int bank(int at);
        double height(int at);
        double datum(int at);
    }

    interface Present {
        boolean reached(int floor);
        long basin(int floor);
        long reach(int floor);
        int station(int floor);
        double channelWidth(int floor);
        double bankGround(int floor);
        double floodplainGround(int floor);
        boolean reconciles(long oldBasin, long oldReach, long liveBasin, long liveReach);
    }

    static final class Tread {
        final long surface, basin, reach;
        final int bank, epoch, level;
        private final int[] nodes, stations;
        private final double[] profile;

        private Tread(long surface, long basin, long reach, int bank, int epoch, int level,
              int[] nodes, int[] stations, double[] profile) {
            this.surface = surface;
            this.basin = basin;
            this.reach = reach;
            this.bank = bank;
            this.epoch = epoch;
            this.level = level;
            this.nodes = nodes;
            this.stations = stations;
            this.profile = profile;
        }

        int size() { return nodes.length; }
        int node(int i) { return nodes[i]; }
        int station(int i) { return stations[i]; }
        double height(int i) { return profile[i]; }
    }

    private record Station(long basin, long reach, int station) {}

    private static final class Order {
        int young, old;
        double highYoung = Double.NEGATIVE_INFINITY, lowYoung = Double.POSITIVE_INFINITY, lowOld = Double.POSITIVE_INFINITY;
        boolean youngRemains;

        void observe(int epoch, double height) {
            if (epoch > young) {
                old = young;
                lowOld = lowYoung;
                young = epoch;
                highYoung = lowYoung = height;
            } else if (epoch == young) {
                highYoung = Math.max(highYoung, height);
                lowYoung = Math.min(lowYoung, height);
            } else if (epoch > old) {
                old = epoch;
                lowOld = height;
            } else if (epoch == old) {
                lowOld = Math.min(lowOld, height);
            }
        }

        byte level(int epoch) {
            if (epoch == young) return 1;
            return (byte) (epoch == old && lowOld > highYoung ? 2 : 0);
        }
    }

    static List<Tread> compile(Lattice lattice, Floors floors, Present live, Round6Contracts.EpochKey key,
            Round6Contracts.Settings settings, Round6Contracts.ReliefHistory history, double sea) {
        return compile(lattice, floors, live, key, settings, history, sea, false);
    }

    static List<Tread> compile(Lattice lattice, Floors floors, Present live, Round6Contracts.EpochKey key,
            Round6Contracts.Settings settings, Round6Contracts.ReliefHistory history, double sea, boolean normalized) {
        int n = floors.size();
        int[] nodes = new int[n];
        double[] height = new double[n];
        byte[] levels = new byte[n];
        Order[] order = new Order[n];
        var stations = new HashMap<Station, Order>();
        double leastWidth = RiverPieces.LEVEES.on() ? 8 : TerraceClasses.MIN_WIDTH;
        int prior = -1;
        for (int i = 0; i < n; i++) {
            int node = nodes[i] = floors.node(i);
            int epoch = floors.epoch(i);
            if (node <= prior || node >= lattice.size || epoch <= 0 || epoch > key.epoch() ||
                floors.bank(i) != -1 && floors.bank(i) != 1 || floors.sourceBasin(i) < 0 || floors.sourceReach(i) < 0 ||
                !Double.isFinite(floors.height(i)) || !Double.isFinite(floors.datum(i))) {
                throw new IllegalArgumentException("Invalid committed floor stamp");
            }
            prior = node;
            if (key.epoch() - epoch < settings.terraceAbandonmentSteps() || !live.reached(i) ||
                !(live.channelWidth(i) >= leastWidth) || live.station(i) < 0 ||
                live.basin(i) < 0 || live.reach(i) < 0 ||
                !live.reconciles(floors.sourceBasin(i), floors.sourceReach(i), live.basin(i), live.reach(i))) continue;
            double oldScale = history.scaleAt(epoch);
            double now = history.scaleAt(key.epoch());
            height[i] = normalized ? floors.height(i)
                : floors.height(i) + (now - oldScale) * Math.max(0, floors.datum(i) - sea);
            double base = Math.max(live.bankGround(i), live.floodplainGround(i));
            if (!(height[i] - base >= TerraceClasses.MIN_HEIGHT)) continue;
            Station station = new Station(live.basin(i), live.reach(i), live.station(i));
            order[i] = stations.computeIfAbsent(station, ignored -> new Order());
            order[i].observe(epoch, height[i]);
        }
        for (int i = 0; i < n; i++) if (order[i] != null) levels[i] = order[i].level(floors.epoch(i));

        // Remove isolated or two-cell remnants first, then use level one where its older neighbour is solitary.
        for (int i = 0; i < n; i++) {
            if (levels[i] != 1) continue;
            int found = soleNeighbour(lattice, floors, live, nodes, levels, i);
            if (found == -2 || (found >= 0 && soleNeighbour(lattice, floors, live, nodes, levels, found) == -2)) {
                order[i].youngRemains = true;
            } else {
                levels[i] = 0;
                if (found >= 0) levels[found] = 0;
            }
        }
        for (int i = 0; i < n; i++) if (levels[i] == 2 && !order[i].youngRemains) levels[i] = 1;

        int[] queue = new int[n];
        boolean[] seen = new boolean[n];
        var result = new ArrayList<Tread>();
        for (int start = 0; start < n; start++) {
            if (levels[start] == 0 || seen[start]) continue;
            int tail = 1;
            seen[start] = true;
            queue[0] = start;
            for (int head = 0; head < tail; head++) {
                int at = queue[head];
                for (int dir = 0; dir < 8; dir += 2) {
                    int next = neighbour(lattice, floors, live, nodes, levels, at, dir);
                    if (next >= 0 && !seen[next]) {
                        seen[next] = true;
                        queue[tail++] = next;
                    }
                }
            }
            if (tail < 3) continue;
            Arrays.sort(queue, 0, tail);
            int[] supports = new int[tail], references = new int[tail];
            double[] profile = new double[tail];
            for (int i = 0; i < tail; i++) {
                int at = queue[i];
                supports[i] = nodes[at];
                references[i] = live.station(at);
                profile[i] = height[at];
            }
            result.add(new Tread(nodes[start], live.basin(start), live.reach(start), floors.bank(start),
                floors.epoch(start), levels[start], supports, references, profile));
        }
        return List.copyOf(result);
    }

    private static int soleNeighbour(Lattice lattice, Floors floors, Present live, int[] nodes, byte[] levels, int at) {
        int only = -1;
        for (int dir = 0; dir < 8; dir += 2) {
            int next = neighbour(lattice, floors, live, nodes, levels, at, dir);
            if (next < 0) continue;
            if (only >= 0) return -2;
            only = next;
        }
        return only;
    }

    private static int neighbour(Lattice lattice, Floors floors, Present live, int[] nodes, byte[] levels, int at, int dir) {
        int node = nodes[at];
        int x = node % lattice.width + Lattice.DX[dir], z = node / lattice.width + Lattice.DZ[dir];
        if (x < 0 || z < 0 || x >= lattice.width || z >= lattice.height) return -1;
        int next = Arrays.binarySearch(nodes, node + lattice.offset[dir]);
        if (next < 0 || levels[at] != levels[next] || floors.epoch(at) != floors.epoch(next) ||
            floors.bank(at) != floors.bank(next) || live.basin(at) != live.basin(next) || live.reach(at) != live.reach(next)) return -1;
        return next;
    }
}
