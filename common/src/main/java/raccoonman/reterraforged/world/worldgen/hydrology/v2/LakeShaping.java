package raccoonman.reterraforged.world.worldgen.hydrology.v2;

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
        public float[] allowance;
        public int reshaped;
        public int drained;
    }

    private LakeShaping() {
    }

    /** Breach allowances per node (0 where none) for many-armed lakes; {@code allowance} stays null when there are none. */
    public static Result allowances(ErosionState st, ErosionParameters p, float[] bed) {
        Lattice lat = st.lattice;
        int n = lat.size;
        int lakes = st.lakeCount;
        int[] count = new int[lakes];
        int[] pit = new int[lakes];
        java.util.Arrays.fill(pit, -1);
        for (int i = 0; i < n; i++) {
            int id = st.lakeId[i];
            if (id < 0) continue;
            count[id]++;
            if (pit[id] < 0 || bed[i] < bed[pit[id]]) pit[id] = i;
        }
        LakeShape.Scratch scratch = new LakeShape.Scratch(n);
        float[] depthAllowance = new float[lakes];
        Result r = new Result();
        for (int k = 0; k < lakes; k++) {
            if (count[k] == 0 || pit[k] < 0) continue;
            float level = st.lakeLevel[k];
            LakeShape s = LakeShape.measure(lat, bed, pit[k], level, st.lakeId, k, scratch);
            if (s.arms <= p.lakeMaxArms) continue;
            float pitBed = bed[pit[k]];
            float shapedLevel = Float.NaN;
            for (float l = level - 1f; l > pitBed + 0.5f; l -= 1f) {
                if (LakeShape.measure(lat, bed, pit[k], l, st.lakeId, k, scratch).arms <= 2) {
                    shapedLevel = l;
                    break;
                }
            }
            // The level already reflects a breach of up to breachMaxDepth at the sill; lowering it further by D needs a cut of
            // about breachMaxDepth + D there; twice the breach depth leaves room for sills the first pass cut with a straight grade.
            double base = 2.0 * p.breachMaxDepth;
            if (Float.isNaN(shapedLevel) || shapedLevel - pitBed < p.lakeMinDepth * 0.5) {
                depthAllowance[k] = (float) (base + level - pitBed + 2f);
                r.drained++;
            } else {
                depthAllowance[k] = (float) (base + level - shapedLevel);
                r.reshaped++;
            }
        }
        if (r.reshaped + r.drained == 0) return r;
        r.allowance = new float[n];
        for (int i = 0; i < n; i++) {
            int id = st.lakeId[i];
            if (id >= 0) r.allowance[i] = depthAllowance[id];
        }
        return r;
    }
}
