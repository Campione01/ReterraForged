package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Failure of dry rock above an incised toe, independent of the mobile-cover diffusion pass. */
final class ValleyWallRetreat {
    private static final int FIXED = NodeFlags.FIXED | NodeFlags.FILLED | NodeFlags.LAKE_OUTLET;

    record Report(int cells, int outside, double volume, double cover, double fill, double deposited, long cpu) {
        void publish(int epoch, double transport, double balance) {
            if (Boolean.getBoolean("rtf.fluvial.publicationMetrics")) {
                System.err.println("RTF_VALLEY epoch=" + epoch + " cells=" + cells + " outside=" + outside
                    + " volume=" + volume + " cover=" + cover + " rock=" + (volume - cover) + " fill=" + fill
                    + " deposited=" + deposited + " rounding=" + (volume - deposited) + " transport=" + transport + " balance=" + balance + " cpuNs=" + cpu);
            }
        }
    }

    private final ErosionState s;
    private final FlowRouting flow;
    private final ErosionParameters p;
    private final EpochWriteMask writes;
    private final Lattice grid;
    private final float[] nativeBase;
    private final float[] surface;
    private final int[] queue;
    private final byte[] queued;
    private final double channel;
    private int front, end, size;

    private ValleyWallRetreat(ErosionState state, FlowRouting flow, ErosionParameters parameters, float[] nativeBase,
                              LakeEvolution scratch) {
        this.s = state;
        this.flow = flow;
        p = parameters;
        writes = s.epochWriteMask;
        grid = s.lattice;
        this.nativeBase = nativeBase;
        surface = scratch.scratchHeights();
        queue = scratch.scratchNodes();
        queued = scratch.scratchMarks();
        channel = s.placedChannelParameters == null ? p.areaChannel
            : Math.min(p.areaChannel, s.placedChannelParameters.areaChannel);
    }

    static Report apply(ErosionState state, FlowRouting flow, ErosionParameters parameters, float[] nativeBase,
                        LakeEvolution scratch, SolveControl control) {
        long start = EvolutionMetrics.threadCpu();
        var wall = new ValleyWallRetreat(state, flow, parameters, nativeBase, scratch);
        try {
            wall.relax(control);
            return wall.release(start, control);
        } finally {
            // Lake evolution and planation share the marks, even on cancellation.
            while (wall.size != 0) wall.pop();
        }
    }

    private void enqueue(int node) {
        if (queued[node] != 0) return;
        queue[end++] = node;
        if (end == queue.length) end = 0;
        queued[node] = 1;
        size++;
    }

    private int pop() {
        int i = queue[front++];
        if (front == queue.length) front = 0;
        queued[i] = 0;
        size--;
        return i;
    }

    private boolean dry(int i) {
        return (s.flags[i] & FIXED) == 0 && s.lakeId.get(i) < 0 && (s.epochOwned == null || s.epochOwned[i] != 0);
    }

    private boolean toe(int i) {
        return surface[i] < s.z0[i] && dry(i) && (s.epochLandAllowed(i) || writes.containsCommittedLand(i)
            || writes.collapse(i) || surface[i] < s.z[i]);
    }

    private double rise(int i, int j, int dir) {
        return grid.distance[dir] * Math.min(s.criticalSlopeAt(i), s.criticalSlopeAt(j));
    }

    private boolean allowed(int i) {
        if (!dry(i) || flow.area[i] >= channel || (s.flags[i] & (NodeFlags.FLOODPLAIN | NodeFlags.CHANNEL)) != 0
            || s.corridor != null && s.corridor[i] != 0 || s.floorRecord != null && s.floorRecord.step(i) != 0
            || s.minElevation != null && Float.isFinite(s.minElevation.get(i))) return false;
        if (flow.receiver[i] < 0) return false;
        for (int dir = 0; dir < 8; dir++) {
            int j = i + grid.offset[dir];
            if (!dry(j) || Math.abs((double) nativeBase[i] - nativeBase[j]) > rise(i, j, dir)) return false;
        }
        return true;
    }

    private void relax(SolveControl control) {
        System.arraycopy(s.z, 0, surface, 0, surface.length);
        for (int at = 0; at < flow.stackSize; at++) {
            if ((at & 0x3fff) == 0) control.check();
            int i = flow.stack[at];
            if (toe(i) && allowed(i)) enqueue(i);
        }
        int visits = 0;
        while (size != 0) {
            if ((visits++ & 0x3fff) == 0) control.check();
            int i = pop();
            for (int dir = 0; dir < 8; dir++) {
                int j = i + grid.offset[dir];
                double limit = rise(i, j, dir);
                if (Math.abs((double) surface[i] - surface[j]) <= limit) continue;
                if (!allowed(j) || !s.sameEpochBasin(i, j)) continue;
                if ((dir & 1) != 0 && (!s.sameEpochBasin(i, i + grid.offset[dir - 1])
                    || !s.sameEpochBasin(i, i + grid.offset[(dir + 1) & 7]))) continue;
                if (surface[i] < surface[j]) transfer(j, i, limit);
                else transfer(i, j, limit);
            }
        }
    }

    // Both cells have the same horizontal area. A transfer lowers the pair's
    // gravitational potential, never exceeds the void and cannot reverse the face.
    private void transfer(int high, int low, double rise) {
        if (!toe(low)) return;
        double room = (double) s.z0[low] - surface[low];
        double available = surface[high] - Math.max(s.seaLevel, s.z0[high] - p.maxIncision);
        double excess = (double) surface[high] - surface[low] - rise;
        double step = StoredForm.DZ_QUANTUM;
        double amount = step * Math.floor(Math.min(Math.min(room, available), 0.5 * excess) / step);
        if (!(amount > 0.0)) return;
        float upper = (float) (surface[high] - amount);
        float lower = (float) (surface[low] + amount);
        if ((double) surface[high] - upper != amount || (double) lower - surface[low] != amount) return;
        writes.admitCollapse(high);
        writes.admitCollapse(low);
        surface[high] = upper;
        surface[low] = lower;
        enqueue(high);
        enqueue(low);
    }

    private Report release(long start, SolveControl control) {
        int count = 0, outside = 0;
        double loss = 0, cover = 0, fill = 0, credit = 0;
        for (int i = writes.nextCollapse(0); i >= 0; i = writes.nextCollapse(i + 1)) {
            if ((count & 0x3fff) == 0) control.check();
            double drop = (double) s.z[i] - surface[i];
            if (drop == 0) {
                writes.cancelCollapse(i);
                continue;
            }
            count++;
            if (!s.epochLandAllowed(i)) outside++;
            float before = s.alluvium[i];
            s.z[i] = surface[i];
            if (drop > 0) {
                s.takeAlluvium(i, drop);
                loss += drop;
                cover += (double) before - s.alluvium[i];
            } else {
                float settled = (float) (before - drop);
                s.alluvium[i] = settled;
                if (s.deposited != null) s.deposited.set(i, Math.min(settled, (float) (s.deposited.get(i) - drop)));
                fill -= drop;
                credit += (double) settled - before;
            }
        }
        if (loss != fill) throw new IllegalStateException("unbalanced wall and toe volumes");
        double area = grid.cellArea();
        return new Report(count, outside, loss * area, cover * area, fill * area, credit * area,
            start < 0 ? -1 : EvolutionMetrics.threadCpu() - start);
    }
}
