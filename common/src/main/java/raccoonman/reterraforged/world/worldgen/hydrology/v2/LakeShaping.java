package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.IntConsumer;
import java.util.function.IntUnaryOperator;

/**
 * Lakes that betray the generator: on RTF terrain a closed basin whose arms are radial valleys (the starburst massifs) fills
 * into a star. A lake with more than {@code lakeMaxArms} arms (see {@link LakeShape}) gets a breach allowance: the highest
 * lower level at which the lake grown from its deepest node has at most two arms is found, and conditioning is repeated with
 * breaches that start inside this lake allowed to cut deeper by the difference, so the lake ends at about that level. The arms drain through a notch in the sill and the
 * core stays a lake; if no such level leaves a lake at least half the minimum lake depth deep, the basin is drained. Lakes
 * with few arms, including long valley lakes, are left alone.
 */
public final class LakeShaping {
    public static final class Result {
        /** Depth in blocks that a breach from inside a lake may cut deeper, per lake. 0 leaves the lake as it is. */
        public float[] allowance;
        public int reshaped;
        public int drained;
    }

    // Largest window that a worker copies for one lake. All windows at once hold no more nodes than the lattice.
    private static final int WINDOW_NODES = 1 << 18;

    private LakeShaping() {
    }

    /**
     * Breach allowances of the many-armed lakes. The nodes of lake k are {@code nodes[starts[k]]} to before {@code nodes[starts[k + 1]]}.
     * {@code workers} may be null, then the calling thread does all the work.
     */
    static Result allowances(ErosionState st, ErosionParameters p, float[] bed, int[] nodes, int[] starts, RowParallel workers,
                             RegularPoll poll) {
        int lakes = st.lakeCount;
        Result r = new Result();
        r.allowance = new float[lakes];
        var drained = new boolean[lakes];
        var wide = new boolean[lakes];
        int most = Math.min(WINDOW_NODES, st.lattice.size / (workers == null ? 1 : workers.threads()));
        IntConsumer task = k -> {
            var window = Window.around(st.lattice, nodes, starts[k], starts[k + 1]);
            if (window.lattice.size > most) {
                wide[k] = true;
                return;
            }
            int size = window.lattice.size;
            float[] beds = new float[size];
            int[] mask = new int[size];
            for (int z = 0; z < window.lattice.height; z++) {
                System.arraycopy(bed, window.first + z * st.lattice.width, beds, z * window.lattice.width, window.lattice.width);
                for (int x = 0; x < window.lattice.width; x++) {
                    mask[z * window.lattice.width + x] = st.lakeId.get(window.first + z * st.lattice.width + x);
                }
            }
            int pit = deepest(bed, nodes, starts[k], starts[k + 1]) - window.first;
            pit = pit / st.lattice.width * window.lattice.width + pit % st.lattice.width;
            drained[k] = measure(r, k, st, p, window.lattice, beds, node -> mask[node], pit, new LakeShape.Scratch(size), poll);
        };
        if (workers == null) for (int k = 0; k < lakes; k++) task.accept(k);
        else workers.forTasks(lakes, task);
        LakeShape.Scratch full = null;
        for (int k = 0; k < lakes; k++) {
            if (wide[k]) {
                if (full == null) full = new LakeShape.Scratch(st.lattice.size);
                drained[k] = measure(r, k, st, p, st.lattice, bed, st.lakeId::get, deepest(bed, nodes, starts[k], starts[k + 1]), full, poll);
            }
            if (drained[k]) r.drained++;
            else if (r.allowance[k] > 0f) r.reshaped++;
        }
        return r;
    }

    /** The lowest bed of the lake, of equal ones the first node. */
    private static int deepest(float[] bed, int[] nodes, int from, int end) {
        int pit = nodes[from];
        for (int q = from + 1; q < end; q++) {
            int i = nodes[q];
            if (bed[i] < bed[pit] || bed[i] == bed[pit] && i < pit) pit = i;
        }
        return pit;
    }

    /** Sets the allowance of lake k. True if no lower level leaves a lake. */
    private static boolean measure(Result r, int k, ErosionState st, ErosionParameters p, Lattice lat, float[] bed, IntUnaryOperator mask, int pit,
                                   LakeShape.Scratch scratch, RegularPoll poll) {
        poll.check();
        float level = st.lakeLevel[k];
        if (LakeShape.measure(lat, node -> bed[node], pit, level, mask, k, scratch).shapingArms <= p.lakeMaxArms) return false;
        float pitBed = bed[pit];
        float shapedLevel = Float.NaN;
        for (float l = level - 1f; l > pitBed + 0.5f; l -= 1f) {
            poll.check();
            if (LakeShape.measure(lat, node -> bed[node], pit, l, mask, k, scratch).shapingArms <= 2) {
                shapedLevel = l;
                break;
            }
        }
        // The level already reflects a breach of up to breachMaxDepth at the sill; lowering it further by D needs a cut of
        // about breachMaxDepth + D there; twice the breach depth leaves room for sills the first pass cut with a straight grade.
        double base = 2.0 * p.breachMaxDepth;
        if (Float.isNaN(shapedLevel) || shapedLevel - pitBed < p.lakeMinDepth * 0.5) {
            r.allowance[k] = (float) (base + level - pitBed + 2f);
            return true;
        }
        r.allowance[k] = (float) (base + level - shapedLevel);
        return false;
    }

    /** The nodes around one lake with a margin of one. Lakes never touch the border of the lattice. */
    private record Window(Lattice lattice, int first) {
        static Window around(Lattice of, int[] nodes, int from, int end) {
            int x0 = of.width, x1 = 0, z0 = of.height, z1 = 0;
            for (int q = from; q < end; q++) {
                int x = nodes[q] % of.width, z = nodes[q] / of.width;
                x0 = Math.min(x0, x);
                x1 = Math.max(x1, x);
                z0 = Math.min(z0, z);
                z1 = Math.max(z1, z);
            }
            return new Window(new Lattice(x1 - x0 + 3, z1 - z0 + 3, of.spacing), (z0 - 1) * of.width + x0 - 1);
        }
    }
}
