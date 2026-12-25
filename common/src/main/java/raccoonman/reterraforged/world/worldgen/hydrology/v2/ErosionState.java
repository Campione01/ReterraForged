package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * All per-node solver arrays. A node is active when it is island land and not on the lattice border; every other node is a
 * BASE outlet whose elevation is {@code max(z0, seaLevel)} for non-land and {@code z0} for border land. Active nodes therefore
 * never touch the border and the inner loops need no bounds checks.
 */
public final class ErosionState {
    public final Lattice lattice;
    public final float[] z0;
    /** Starting surface when the solve continues from a coarser level (multi-resolution); null means z0. */
    public float[] initialSurface;
    /** Working elevation. Lake nodes hold the epsilon routing surface while solving; see {@link #finalElevation()}. */
    public final float[] z;
    public final byte[] flags;
    public final float[] kRock;
    public final float[] rain;
    /** Critical hillslope gradient per node from its rock (hard rock stands steeper). */
    public final float[] criticalSlope;
    /** Steepest-descent slope of z0, the slope RTF made. */
    public final float[] baseSlope;
    public final int[] lakeId;
    /** Drop of each node in the latest incision pass; planation uses it to tell graded channels from knickpoints. */
    public final float[] lastDrop;
    public float[] lakeLevel = new float[0];
    public int[] lakeOutlet = new int[0];
    public int lakeCount;
    /** Incision floor per node (lake outlets and lake beds), or null when there are no lakes. */
    public float[] minElevation;
    public final double seaLevel;
    public int activeCount;
    /** 5b: alluvium thickness per node in blocks (the top of z that is alluvium), or null when 5b's layer is off. */
    public float[] alluvium;
    /** 5b: sediment set loose at each node in the current step (node heights), or null when sediment transport is off. */
    public float[] supply;
    /** 5b: fill of each lake node's bed (the bed is bed() + lakeBedFill), or null. */
    public float[] lakeBedFill;
    /** 5b: shoal laid on each sea node's floor, blocks, or null. */
    public float[] seaFill;
    /** 5b: everything the sediment pass laid on each node, blocks, or null. */
    public float[] deposited;
    /** 5b: cliff share 0 .. 1 of each node (the rock value), for the critical slope of the hillslope flux, or null. */
    public float[] cliff;
    /** 5b: set when lakes may have changed (start, every lake update that re-floods); the sediment pass re-measures them. */
    public boolean lakesChanged = true;
    /** 5e: 1 on nodes a committed capture cut (the corridor, zone by record), or null when no capture was committed. */
    public byte[] corridor;
    /** 5e: base nodes that are foreign, unowned or frozen-band land (not sea outlets), or null without a partition. */
    public boolean[] bandBase;
    /** 5d: the last floor paid for by the solve, or null with terraces off. */
    public FloorRecord floorRecord;

    public ErosionState(Lattice lattice, float[] z0, byte[] land, float[] kRock, float[] rain, double seaLevel) {
        int n = lattice.size;
        if (z0.length != n || land.length != n || kRock.length != n || rain.length != n) {
            throw new IllegalArgumentException("array sizes do not match the lattice");
        }
        this.lattice = lattice;
        this.z0 = z0;
        this.z = new float[n];
        this.flags = new byte[n];
        this.kRock = kRock;
        this.rain = rain;
        this.criticalSlope = new float[n];
        this.baseSlope = new float[n];
        this.lakeId = new int[n];
        this.lastDrop = new float[n];
        this.seaLevel = seaLevel;
        float sea = (float) seaLevel;
        int active = 0;
        for (int i = 0; i < n; i++) {
            lakeId[i] = -1;
            boolean isLand = land[i] != 0;
            if (!isLand || lattice.onBorder(i)) {
                flags[i] = NodeFlags.BASE;
                z[i] = isLand ? z0[i] : Math.max(z0[i], sea);
            } else {
                if (!(rain[i] > 0f) || Float.isInfinite(rain[i]) || !(kRock[i] > 0f) || Float.isInfinite(kRock[i]) || Float.isNaN(z0[i])) {
                    throw new IllegalArgumentException("node " + i + ": rain and kRock must be positive and finite, z0 finite");
                }
                z[i] = z0[i];
                active++;
            }
        }
        activeCount = active;
    }

    public boolean active(int i) {
        return (flags[i] & NodeFlags.BASE) == 0;
    }

    /** Fixed receiving boundary: upstream flow may end here, but the node itself has no receiver and never erodes. */
    public void makeFixedOutlet(int i, float elevation) {
        if (active(i)) activeCount--;
        flags[i] = NodeFlags.BASE;
        z[i] = elevation;
    }

    /** Makes node i a wall: not solved, no flow enters or leaves it, its correction is zero. */
    public void makeWall(int i) {
        if (active(i)) activeCount--;
        flags[i] = (byte) (NodeFlags.BASE | NodeFlags.WALL);
        z[i] = Float.MAX_VALUE;
    }

    public boolean wall(int i) {
        return (flags[i] & NodeFlags.WALL) != 0;
    }

    /** Computes the steepest base slope (for reports) and the per-node critical slope from rock. */
    public void initSlopeLimits(ErosionParameters p) {
        float[] baseElevation = new float[lattice.size];
        for (int i = 0; i < lattice.size; i++) baseElevation[i] = active(i) ? z0[i] : z[i];
        for (int i = 0; i < lattice.size; i++) {
            if (!active(i)) continue;
            double best = 0.0;
            for (int k = 0; k < 8; k++) {
                double s = (baseElevation[i] - baseElevation[i + lattice.offset[k]]) * lattice.inverseDistance[k];
                if (s > best) best = s;
            }
            baseSlope[i] = (float) best;
            criticalSlope[i] = (float) p.criticalSlopeFor(kRock[i]);
        }
    }

    /**
     * Threshold slope of the link from node i to node r of length d: {@code max(Sc_i, min(f * s0_link, Scliff), s0_link)},
     * where s0_link is the base slope along this same link. RTF's own steep links may stay as steep as they are; walls that
     * incision cuts across RTF's slope are held to the rock's critical slope.
     */
    public double slopeLimit(int i, int r, double d, ErosionParameters p) {
        double zr = (flags[r] & NodeFlags.BASE) != 0 ? z[r] : z0[r];
        double own = (z0[i] - zr) / d;
        double inherited = Math.min(p.inheritedSlopeFactor * own, p.cliffSlope);
        // A link may always keep the slope RTF gave it: Scliff bounds the allowance, it never planes an existing cliff.
        return Math.max(criticalSlope[i], Math.max(inherited, own));
    }

    /** Appends a lake and returns its id. */
    public int addLake(float level, int outlet) {
        if (lakeCount == lakeLevel.length) {
            int cap = Math.max(8, lakeCount * 2);
            lakeLevel = java.util.Arrays.copyOf(lakeLevel, cap);
            lakeOutlet = java.util.Arrays.copyOf(lakeOutlet, cap);
        }
        lakeLevel[lakeCount] = level;
        lakeOutlet[lakeCount] = outlet;
        return lakeCount++;
    }

    /** Applies the incision floor: never below the floor, never above the current value. */
    public float floorAt(int i, float proposed, float current) {
        if (minElevation == null) return proposed;
        float floor = minElevation[i];
        return proposed >= floor ? proposed : Math.max(proposed, Math.min(current, floor));
    }

    /** Lake bed reference: the surface the solve started from (z0, or the prolonged surface of a multi-resolution level). */
    public float[] bed() {
        return initialSurface != null ? initialSurface : z0;
    }

    /** 5b: removes up to {@code amount} of node i's alluvium (a lowering takes the cover first, the youngest deposit first). */
    public void takeAlluvium(int i, double amount) {
        if (alluvium == null || !(amount > 0.0)) return;
        float h = alluvium[i];
        if (h <= 0f) return;
        alluvium[i] = amount >= h ? 0f : (float) (h - amount);
        // The deposit is part of the alluvium (never more), so it can only be there where alluvium is.
        if (deposited != null) {
            float d = deposited[i];
            if (d > 0f) deposited[i] = amount >= d ? 0f : (float) (d - amount);
        }
    }

    /** Elevation of the eroded terrain: lake beds return to their bed (5b: plus its fill), everything else is the working elevation. */
    public float[] finalElevation() {
        float[] out = z.clone();
        for (int i = 0; i < out.length; i++) {
            if ((flags[i] & NodeFlags.LAKE) != 0) out[i] = lakeBedFill == null ? bed()[i] : bed()[i] + lakeBedFill[i];
            else if ((flags[i] & NodeFlags.WALL) != 0) out[i] = z0[i];
        }
        return out;
    }
}
