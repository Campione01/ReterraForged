package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

/**
 * Bounds the bed queries of RillPlanner before the bed-dependent fitting starts.
 * Includes alternatives rejected by the original fit: a changed rejection could move a creek.
 * Called only between the end of the epoch transaction and publication.
 */
final class RillProjectionGuard {
    private final BitSet blocked;
    private final ErosionState state;
    private final FlowRouting flow;
    private final int width, height;
    private final double ox, oz, h;
    private double minX, minZ, maxX, maxZ;
    private double donorArea;

    RillProjectionGuard(BitSet blocked, ErosionState state, FlowRouting flow, double ox, double oz) {
        this.blocked = blocked;
        this.state = state;
        this.flow = flow;
        width = state.lattice.width;
        height = state.lattice.height;
        h = state.lattice.spacing;
        this.ox = ox;
        this.oz = oz;
    }

    void collect(ChannelNetwork net, SolveControl control) {
        for (var channel : net.streams) {
            control.check();
            if (channel.nodes.length == 0 || channel.x.length == 0
                    || net.reaches.get(channel.reaches[0]).fromLake >= 0) continue;
            int head = channel.nodes[0];
            if (!state.active(head)) continue;
            donorArea = ChannelStarts.donorArea(net, channel);
            if (RiverPieces.CREEKS.on()) {
                start(channel.x[0], channel.z[0]);
                protect(raccoonman.reterraforged.world.worldgen.hydrology.rill.CreekBranches.REACH);
            }
            for (int offset : state.lattice.offset) {
                int donor = head + offset;
                if (donates(net, donor, head)) {
                    source(net, head, donor, channel.x[0], channel.z[0], channel.water[0]);
                }
            }
        }
        // Ordinary spillways, chained retries and tarn routes share the same maximum length.
        // Include all adjacent lake donors, and keep following beyond a possible stream join.
        for (int lake = 0; lake < state.lakeCount; lake++) {
            control.check();
            int outlet = state.lakeOutlet[lake];
            if (outlet < 0 || !state.active(outlet)) continue;
            for (int offset : state.lattice.offset) {
                int donor = outlet + offset;
                if (state.active(donor) && state.lakeId.get(donor) == lake) spill(donor, outlet);
            }
        }
    }

    private boolean donates(ChannelNetwork net, int i, int r) {
        return state.active(i) && (state.epochOwned == null || state.epochOwned[i] != 0)
            && flow.receiver[i] == r && state.lakeId.get(i) < 0 && net.nodeOrder[i] == 0
            && flow.area[i] >= donorArea;
    }

    private double length(int a, int b) {
        return h * Math.hypot(a % width - b % width, a / width - b / width);
    }

    private void source(ChannelNetwork net, int head, int donor, double x, double z, double water) {
        start(x, z);
        double distance = 0, first = 0;
        int i = head;
        while (donor >= 0) {
            distance += length(i, donor);
            if (distance > 112) break;
            include(donor);
            if (first == 0 && distance >= 12 && state.z[donor] - water >= 4) first = distance;
            if (first > 0 && distance >= first + 24) break;
            i = donor;
            donor = -1;
            for (int offset : state.lattice.offset) {
                int next = i + offset;
                if (donates(net, next, i) && (donor < 0 || flow.area[next] > flow.area[donor]
                        || flow.area[next] == flow.area[donor] && next < donor)) donor = next;
            }
        }
        // The guide lies in its waypoint box. Join radius <=12, search <=11, plus bank contacts.
        if (first > 0) protect(14);
    }

    void spill(int donor, int outlet) {
        start(ox + donor % width * h, oz + donor / width * h);
        double distance = length(donor, outlet);
        int i = outlet;
        while (state.active(i) && distance <= 256) {
            include(i);
            int next = flow.receiver[i];
            if (state.lakeId.get(i) >= 0 || next < 0 || next == i) break;
            distance += length(i, next);
            i = next;
        }
        // TarnSpillway.radius <=32. Ordinary and retry searches <=15. Include two side contacts.
        protect(34);
    }

    private void start(double x, double z) {
        minX = maxX = x;
        minZ = maxZ = z;
    }

    private void include(int i) {
        double x = ox + i % width * h, z = oz + i / width * h;
        minX = Math.min(minX, x);
        maxX = Math.max(maxX, x);
        minZ = Math.min(minZ, z);
        maxZ = Math.max(maxZ, z);
    }

    private void protect(int pad) {
        // Same floor and four taps as FluvialReader, including negative origins and half-cell ties.
        double inv = 1.0 / h;
        int x0 = Math.max(0, (int) Math.floor((Math.floor(minX) - pad - ox) * inv) - 1);
        int x1 = Math.min(width - 1, (int) Math.floor((Math.ceil(maxX) + pad - ox) * inv) + 2);
        int z0 = Math.max(0, (int) Math.floor((Math.floor(minZ) - pad - oz) * inv) - 1);
        int z1 = Math.min(height - 1, (int) Math.floor((Math.ceil(maxZ) + pad - oz) * inv) + 2);
        for (int z = z0; z <= z1; z++) blocked.set(z * width + x0, z * width + x1 + 1);
    }
}
