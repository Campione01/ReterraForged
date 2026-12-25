package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Stage 3.2. One explicit (Jacobi) step of isotropic 9-point diffusion of the correction {@code dz = z - z0} on hillslope
 * nodes, applied lowering-only: it rounds the shoulders of new valleys without filling gullies or raising any node, which
 * keeps every receiver link valid for the repair pass. RTF's own relief (z0) is never diffused.
 * <p>
 * 5b (hillslopeRhoMax > 0): the nonlinear hillslope flux. Each pair's weight is divided by 1 - rho^2, rho = S / Sc
 * (S the slope of the working surface between the two, Sc the critical slope of the node being lowered, raised toward
 * hillslopeCliffSlope by its cliff share), capped at hillslopeRhoMax: where a cut stands near its critical slope it spreads
 * fast and the wall retreats, on gentle ground it hardly moves, and around a node with no correction nothing moves. Still
 * lowering only; with sediment transport the lowered volume is set loose at the node and routed by the sediment pass.
 * The amplification acts only within hillslopeZoneMargin nodes of the valley zone (every river node, area at least
 * areaHillslopeMax, the incision stage has cut); farther out the flux is the linear diffusion, so it does not carry the wall
 * up RTF's steep relief.
 */
public final class CorrectionDiffusion {
    // Filled basins carry dz > 0 that is fill, not fluvial correction: diffusing it would lower every filled node below its
    // epsilon-graded receiver on every step.
    private static final int EXCLUDED = NodeFlags.FIXED | NodeFlags.LAKE_OUTLET | NodeFlags.FLOODPLAIN | NodeFlags.FILLED;
    private static final int ZERO_CORRECTION = NodeFlags.BASE | NodeFlags.LAKE | NodeFlags.FILLED;

    private final Lattice lattice;
    private final float[] next;
    /** 5b: 1 / Sc of the hillslope flux per node (active nodes; +inf elsewhere), filled on first use. */
    private float[] inverseCritical;
    /** 5b: bit 1 node in the valley zone (a river node the incision stage cut), bit 2 within the margin of it. */
    private byte[] zone;

    public CorrectionDiffusion(Lattice lattice) {
        this.lattice = lattice;
        this.next = new float[lattice.size];
    }

    private static boolean eligible(byte flag, float area, double areaMax) {
        return (flag & EXCLUDED) == 0 && area < areaMax;
    }

    private static double correction(ErosionState st, int j) {
        return (st.flags[j] & ZERO_CORRECTION) != 0 ? 0.0 : (double) st.z[j] - st.z0[j];
    }

    /** Phase one for rows [rowFrom, rowTo): reads z only. */
    public void proposeRows(ErosionState st, FlowRouting routing, ErosionParameters p, int rowFrom, int rowTo) {
        if (p.hillslopeRhoMax > 0.0) {
            proposeNonlinear(st, routing, p, rowFrom, rowTo);
            return;
        }
        int[] off = lattice.offset;
        double c = p.diffusion / 6.0;
        double areaMax = p.areaHillslopeMax;
        float[] area = routing.area;
        byte[] flags = st.flags;
        for (int i = rowFrom * lattice.width, e = rowTo * lattice.width; i < e; i++) {
            if (!eligible(flags[i], area[i], areaMax)) continue;
            double center = correction(st, i);
            double axis = correction(st, i + off[0]) + correction(st, i + off[2])
                + correction(st, i + off[4]) + correction(st, i + off[6]);
            double diag = correction(st, i + off[1]) + correction(st, i + off[3])
                + correction(st, i + off[5]) + correction(st, i + off[7]);
            next[i] = (float) (center + c * (4.0 * axis + diag - 20.0 * center));
        }
    }

    /** 5b: critical slope of node j for the hillslope flux (its rock's, raised toward the cliff slope by its cliff share). */
    private static double fluxCritical(ErosionState st, ErosionParameters p, int j) {
        double sc = st.criticalSlope[j];
        float[] cliff = st.cliff;
        if (cliff != null && cliff[j] > 0f && p.hillslopeCliffSlope > sc) sc += cliff[j] * (p.hillslopeCliffSlope - sc);
        return sc;
    }

    /** 5b: fills the per-node 1 / Sc of the hillslope flux; the coordinator calls it before the first row pass. */
    public void prepare(ErosionState st, ErosionParameters p) {
        if (p.hillslopeRhoMax <= 0.0 || inverseCritical != null) return;
        float[] inv = new float[lattice.size];
        for (int i = 0; i < inv.length; i++) {
            double sc = st.active(i) ? fluxCritical(st, p, i) : 0.0;
            inv[i] = sc > 0.0 ? (float) (1.0 / sc) : Float.POSITIVE_INFINITY;
        }
        inverseCritical = inv;
    }

    /**
     * 5b: adds the river nodes this step's incision stage cut to the valley zone and marks the margin around them;
     * serial, before the row passes of the step.
     */
    public void markZone(ErosionState st, FlowRouting routing, ErosionParameters p) {
        if (p.hillslopeRhoMax <= 0.0) return;
        if (zone == null) zone = new byte[lattice.size];
        float[] drop = st.lastDrop;
        float[] area = routing.area;
        double head = p.areaHillslopeMax;
        int w = lattice.width;
        int h = lattice.height;
        int m = p.hillslopeZoneMargin;
        for (int i = 0; i < zone.length; i++) {
            if ((zone[i] & 1) != 0 || !(drop[i] > 0f) || area[i] < head) continue;
            zone[i] |= 1;
            int x = i % w;
            int z = i / w;
            for (int zz = Math.max(0, z - m); zz <= Math.min(h - 1, z + m); zz++) {
                for (int xx = Math.max(0, x - m); xx <= Math.min(w - 1, x + m); xx++) zone[zz * w + xx] |= 2;
            }
        }
    }

    private void proposeNonlinear(ErosionState st, FlowRouting routing, ErosionParameters p, int rowFrom, int rowTo) {
        float[] invSc = inverseCritical;
        int[] off = lattice.offset;
        double[] inv = lattice.inverseDistance;
        double c = p.diffusion / 6.0;
        double rhoMax = p.hillslopeRhoMax;
        double areaMax = p.areaHillslopeMax;
        float[] area = routing.area;
        byte[] flags = st.flags;
        float[] z = st.z;
        double[] cn = new double[8];
        for (int i = rowFrom * lattice.width, e = rowTo * lattice.width; i < e; i++) {
            if (!eligible(flags[i], area[i], areaMax)) continue;
            double ci = correction(st, i);
            boolean differs = false;
            for (int k = 0; k < 8; k++) {
                double cj = correction(st, i + off[k]);
                cn[k] = cj;
                differs |= cj != ci;
            }
            if (!differs) {
                next[i] = (float) ci;
                continue;
            }
            // Node i is the one lowered, so its own rock's critical slope sets the factor of all its pairs; outside the valley
            // zone's margin the pairs keep their linear weight.
            double scale = zone != null && (zone[i] & 2) != 0 ? invSc[i] : 0.0;
            double zi = z[i];
            double sum = 0.0;
            for (int k = 0; k < 8; k++) {
                double rho = Math.min(Math.abs(zi - z[i + off[k]]) * inv[k] * scale, rhoMax);
                sum += ((k & 1) == 0 ? 4.0 : 1.0) * (cn[k] - ci) / (1.0 - rho * rho);
            }
            next[i] = (float) (ci + c * sum);
        }
    }

    /** Phase two for rows [rowFrom, rowTo): lowers eligible nodes to z0 + proposed correction. */
    public void applyRows(ErosionState st, FlowRouting routing, ErosionParameters p, int rowFrom, int rowTo) {
        double areaMax = p.areaHillslopeMax;
        float[] area = routing.area;
        byte[] flags = st.flags;
        float[] z = st.z;
        float[] z0 = st.z0;
        float[] supply = st.supply;
        for (int i = rowFrom * lattice.width, e = rowTo * lattice.width; i < e; i++) {
            if (!eligible(flags[i], area[i], areaMax)) continue;
            float proposed = (float) ((double) z0[i] + next[i]);
            if (proposed < z[i]) {
                float zn = st.floorAt(i, proposed, z[i]);
                if (supply != null && zn < z[i]) {
                    supply[i] += z[i] - zn;
                    st.takeAlluvium(i, (double) z[i] - zn);
                }
                z[i] = zn;
            }
        }
    }
}
