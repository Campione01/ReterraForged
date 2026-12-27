package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.LinkedHashMap;
import java.util.Map;

/** Post-network planing of the alluvial sweep; the active network keeps its heights and levels. */
final class BeltPlaning {
    private BeltPlaning() {}

    static final class Report {
        int lowered;
        double cut;
        double cover;
        double laid;
        double bed;
        double exported;
        double largestCut;
        int site = -1;

        Map<String, Object> asMap(double area, Lattice lattice, double ox, double oz) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("loweredNodes", lowered);
            out.put("maxLoweredBlocks", largestCut);
            out.put("setLoose", cut * area);
            out.put("exported", exported * area);
            out.put("alluviumRemoved", cover * area);
            out.put("bedRemoved", bed * area);
            out.put("laidRemoved", laid * area);
            out.put("massResidual", (cut - exported) * area);
            if (site >= 0) {
                out.put("maxCutX", ox + (site % lattice.width) * lattice.spacing);
                out.put("maxCutZ", oz + (site / lattice.width) * lattice.spacing);
            }
            return out;
        }
    }

    static Report apply(ErosionState st, ErosionSolver.Result solved, ChannelNetwork net, ErosionParameters p,
                        double originX, double originZ, SolveControl control) {
        Report report = new Report();
        Planform.Run drawing = net.planformRun;
        if (drawing == null) return report;
        Lattice grid = st.lattice;
        FlowRouting routing = solved.routing;
        var writeMask = st.epochWriteMask;
        // In downstream-first order, each cut retains a descent on its pre-existing receiver.
        for (int at = 0; at < routing.stackSize; at++) {
            int i = routing.stack[at];
            if (drawing.swept[i] == 0 || net.nodeOrder[i] != 0 || !movable(st, i)) continue;
            if (writeMask != null && !writeMask.containsCommittedLand(i)) continue;
            if (net.terraces != null && net.terraces.leftFloors != null && net.terraces.leftFloors.get(i)) continue;
            int river = drawing.owner[i];
            if (river < 0) continue;
            int to = routing.receiver[i];
            if (to < 0) continue;
            double x = originX + (i % grid.width) * grid.spacing, z = originZ + (i / grid.width) * grid.spacing;
            double floor = target(net.streams.get(river), x, z, net.params.freeboard, p.floodplainRise);
            float before = st.z[i];
            float descent = Math.max(st.z[to] + p.epsilon, Math.nextUp(st.z[to]));
            double limit = (double) before - p.beltPlaneMax;
            float cutTo = (float) Math.max(Math.max(limit, descent), floor);
            if (cutTo < limit) cutTo = Math.nextUp(cutTo);
            if (!(cutTo < before)) continue;
            double drop = (double) before - cutTo;
            bookCut(st, i, drop, report);
            st.z[i] = cutTo;
            st.flags[i] |= NodeFlags.FLOODPLAIN;
            drawing.terrain[i] = cutTo;
            if (st.floorRecord != null) {
                ChannelNetwork.Stream stream = net.streams.get(river);
                st.floorRecord.put(i, cutTo, stream.nodes[0], p.steps + 1);
            }
            if (solved.upliftTouched != null) solved.upliftTouched[i] = true;
            report.lowered++;
            if (drop > report.largestCut) {
                report.largestCut = drop;
                report.site = i;
            }
            if ((at & 65535) == 0) control.check();
        }
        if (!Double.isFinite(report.exported) || Math.abs(report.cut - report.exported) > p.sedimentTolerance * report.cut) {
            throw new IllegalStateException("Unbalanced belt planing sediment ledger");
        }
        return report;
    }

    // The belt and the bank can occupy the same node. Collect both before changing any height.
    static void swept(ErosionState st, FlowRouting flow, ChannelNetwork net, HydrologyInput in, LeveePatch patch) {
        try (var rows = new RowParallel(1)) {
            swept(st, flow, net, in, patch, rows);
        }
    }

    static void swept(ErosionState st, FlowRouting flow, ChannelNetwork net, HydrologyInput in, LeveePatch patch, RowParallel rows) {
        if (net.sweptNodes == null || in.erosion.beltPlaneMax == 0) return;
        int count = net.sweptNodes.length, bands = 0;
        long bytes = AdaptiveLeaves.arrayBytes(8L * count);
        for (int[] nodes : net.sweptNodes) if (nodes != null) {
            bands += Math.ceilDiv(nodes.length, 32);
            bytes += AdaptiveLeaves.arrayBytes(8L * nodes.length);
        }
        bytes += 2 * AdaptiveLeaves.arrayBytes(4L * bands) + RiverWork.bytes(bands);
        var lease = in.control.riverLease();
        lease.reserveRequired(RiverLevees.PART, bytes);
        try {
            double[][] floors = new double[count][];
            int[] stream = new int[bands], first = new int[bands];
            for (int k = 0, task = 0; k < count; k++) {
                int[] nodes = net.sweptNodes[k];
                if (nodes == null) continue;
                floors[k] = new double[nodes.length];
                for (int i = 0; i < nodes.length; i += 32) {
                    stream[task] = k;
                    first[task++] = i;
                }
            }
            RiverWork.longest(rows, rows.threads(), bands, i -> net.streams.get(stream[i]).x.length, (lane, task) -> {
                int k = stream[task];
                var river = net.streams.get(k);
                int[] nodes = net.sweptNodes[k];
                for (int q = first[task]; q < Math.min(nodes.length, first[task] + 32); q++) {
                    int i = nodes[q];
                    floors[k][q] = !st.active(i) || !movable(st, i) ? Double.POSITIVE_INFINITY
                        : target(river, in.originX + i % in.width * in.spacing, in.originZ + i / in.width * in.spacing,
                            net.params.freeboard, in.erosion.floodplainRise);
                }
            });
            lower(st, flow, net, in, patch, floors);
        } finally {
            lease.releaseReserved(RiverLevees.PART, bytes);
        }
    }

    private static void lower(ErosionState st, FlowRouting flow, ChannelNetwork net, HydrologyInput in, LeveePatch patch, double[][] floors) {
        var grid = st.lattice;
        for (int k = 0; k < net.sweptNodes.length; k++) {
            int[] nodes = net.sweptNodes[k];
            if (nodes == null) continue;
            in.control.check();
            for (int q = 0; q < nodes.length; q++) {
                int i = nodes[q];
                double floor = floors[k][q];
                if (floor >= st.z[i]) continue;
                double x = in.originX + i % grid.width * grid.spacing, z = in.originZ + i / grid.width * grid.spacing;
                double cut = Math.min(st.z[i] - floor, in.erosion.beltPlaneMax);
                for (int r = -4; r <= 4; r++) for (int c = -4; c <= 4; c++) {
                    int d2 = c * c + r * r;
                    if (d2 >= 16 || i % grid.width + c <= 0 || i % grid.width + c >= grid.width - 1) continue;
                    int j = i + c + r * grid.width;
                    if (j < grid.width || j >= grid.size - grid.width || !st.active(j) || net.nodeOrder[j] != 0
                        || !movable(st, j) || flow.receiver[j] < 0 || !st.epochLandAllowed(j)
                        || st.fans != null && st.fans.raised(j) || st.gorges != null && st.gorges.index(j) >= 0) continue;
                    if (net.terraces != null && net.terraces.leftFloors != null && net.terraces.leftFloors.get(j)) continue;
                    double wave = LeveeEdge.nodes(in.network.seed, x + c * grid.spacing, z + r * grid.spacing, grid.spacing);
                    double d = Math.sqrt(d2);
                    double blend = 1 - Planform.smooth(d / wave);
                    double limit = floor + in.erosion.floodplainRise * grid.spacing * d;
                    double lower = Math.min(cut, st.z[j] - limit) * blend;
                    if (lower > 0) patch.sweep(j, k, st.z[j] - lower);
                }
            }
        }
    }

    static void record(ErosionState state, int node, double drop, Report book) {
        bookCut(state, node, drop, book);
        book.lowered++;
        if (drop > book.largestCut) {
            book.largestCut = drop;
            book.site = node;
        }
    }

    static boolean movable(ErosionState st, int i) {
        if ((st.flags[i] & (NodeFlags.FIXED | NodeFlags.LAKE_OUTLET)) != 0) return false;
        for (int offset : st.lattice.offset) {
            if ((st.flags[i + offset] & NodeFlags.LAKE) != 0) return false;
        }
        return true;
    }

    private static void bookCut(ErosionState st, int i, double drop, Report book) {
        double cover = st.alluvium == null ? 0 : st.alluvium[i];
        double laid = st.deposited == null ? 0 : st.deposited.get(i);
        st.takeAlluvium(i, drop);
        book.cut += drop;
        double coverRemoved = st.alluvium == null ? 0 : cover - st.alluvium[i];
        double bedRemoved = drop - coverRemoved;
        book.cover += coverRemoved;
        book.bed += bedRemoved;
        book.exported += coverRemoved + bedRemoved;
        if (st.deposited != null) book.laid += laid - st.deposited.get(i);
    }

    static double target(ChannelNetwork.Stream stream, double x, double z, double freeboard, double rise) {
        double distance = Double.POSITIVE_INFINITY, bank = Double.NaN, width = 0.0;
        for (int i = 0; i < stream.x.length - 1; i++) {
            double dx = stream.x[i + 1] - stream.x[i], dz = stream.z[i + 1] - stream.z[i];
            double span = dx * dx + dz * dz;
            if (!(span > 0.0)) continue;
            double u = x - stream.x[i], v = z - stream.z[i];
            double t = Math.max(0.0, Math.min(1.0, (dx * u + dz * v) / span));
            double a = u - t * dx, b = v - t * dz;
            double squared = a * a + b * b;
            if (squared >= distance) continue;
            distance = squared;
            bank = stream.water[i] + t * (stream.water[i + 1] - stream.water[i]) + freeboard;
            width = stream.baseWidth[i] + t * (stream.baseWidth[i + 1] - stream.baseWidth[i]);
        }
        return bank + rise * Math.max(0.0, Math.sqrt(distance) - 0.5 * width);
    }
}
