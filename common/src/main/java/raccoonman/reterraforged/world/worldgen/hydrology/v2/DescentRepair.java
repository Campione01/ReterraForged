package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Stage 5. Walks the step's stack downstream-first and raises any node that is not at least epsilon above its receiver,
 * lake nodes included: their z is only the routing surface across the lake (the bed is z0, the water is the lake level), so
 * lifting it costs nothing, and after this pass the whole receiver tree is strictly descending by construction.
 * Each stack chunk holds whole drainage basins, so chunks are repaired as independent tasks.
 */
public final class DescentRepair {
    private DescentRepair() {
    }

    /** Returns the number of raised nodes. */
    public static long apply(ErosionState st, FlowRouting routing, ErosionParameters p, RowParallel parallel) {
        int chunks = routing.chunkCount;
        int[] raised = new int[chunks];
        parallel.forTasks(chunks, c -> raised[c] = applyRange(st, routing, p, c));
        long total = 0;
        for (int r : raised) total += r;
        return total;
    }

    private static int applyRange(ErosionState st, FlowRouting routing, ErosionParameters p, int chunk) {
        float[] z = st.z;
        byte[] flags = st.flags;
        int[] recv = routing.receiver;
        int[] stack = routing.stack;
        float eps = p.epsilon;
        int raised = 0;
        for (int q = routing.chunkStart[chunk], e = routing.chunkStart[chunk + 1]; q < e; q++) {
            int i = stack[q];
            if ((flags[i] & NodeFlags.BASE) != 0) continue;
            float minimum = z[recv[i]] + eps;
            if (z[i] < minimum) {
                z[i] = minimum;
                raised++;
            }
        }
        return raised;
    }
}
