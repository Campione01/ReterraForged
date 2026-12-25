package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Input of a solve on a regular lattice: node (i, j) is block (originX + i * spacing, originZ + j * spacing), arrays row-major
 * ({@code n = j * width + i}). The arrays are read, never written; the caller must not change them during the solve.
 */
public final class HydrologyInput {
    public enum BoundaryMode {
        /** Legacy/editor cuts exclude land whose drainage leaves through OUTSIDE. */
        LEGACY_CUT,
        /** Canonical land remains owned at the lattice edge, which becomes a fixed receiving divide. */
        OWNED_DIVIDE
    }

    /** Sea-level outlet. */
    public static final byte OCEAN = 0;
    /** Land to solve. */
    public static final byte LAND = 1;
    /** Land beyond the cut of the domain: never changed, correction exactly zero, not owned. */
    public static final byte OUTSIDE = 2;
    /** Another landmass's land: a fixed base-elevation divide, not a cut and never owned by this solve. */
    public static final byte FOREIGN_LAND = 3;
    /**
     * Land not contiguous with this landmass (OWNED_DIVIDE only): land of no landmass, or another landmass's land in a different
     * land region. An inactive base at its own elevation that may receive flow, never eroded, never owned, with no frozen band
     * and no exclusion.
     */
    public static final byte UNOWNED_LAND = 4;

    public final double originX;
    public final double originZ;
    public final double spacing;
    public final int width;
    public final int height;
    public final double seaLevel;
    /** Base terrain elevation in blocks (RTF's height before rivers and tile filters). */
    public final float[] baseElevation;
    /** OCEAN, LAND, OUTSIDE, FOREIGN_LAND or UNOWNED_LAND. Only LEGACY_CUT relabels border LAND as OUTSIDE. */
    public final byte[] nodeKind;
    /** Ownership from the pipeline (non-zero = owned: the overlay decides here); carried into the stored form unchanged,
     * except that OUTSIDE nodes (given or excluded) are never owned. */
    public final byte[] owned;
    /** Driver 1: relative erodibility, positive (1 = hills; see {@link Drivers}). */
    public final float[] erodibility;
    /** Driver 2: relative rain, positive (1 = average; see {@link Drivers}). */
    public final float[] rain;
    public final ErosionParameters erosion;
    public final ChannelNetwork.Parameters network;
    public final ReadParameters read;
    public final SolveControl control;
    /** Makes the solve's worker threads (priority, name, daemon state belong to the caller); null: default daemon threads. */
    public final java.util.concurrent.ThreadFactory threadFactory;
    public final BoundaryMode boundaryMode;
    /** Exact pre-overlay block base for certifying dry terrace joins, or null for dry classification only. */
    public final TerraceDrainage.BlockBase blockBase;

    public HydrologyInput(double originX, double originZ, double spacing, int width, int height, double seaLevel,
                          float[] baseElevation, byte[] nodeKind, byte[] owned, float[] erodibility, float[] rain,
                          ErosionParameters erosion, ChannelNetwork.Parameters network, ReadParameters read, SolveControl control) {
        this(originX, originZ, spacing, width, height, seaLevel, baseElevation, nodeKind, owned, erodibility, rain, erosion, network,
            read, control, null);
    }

    public HydrologyInput(double originX, double originZ, double spacing, int width, int height, double seaLevel,
                          float[] baseElevation, byte[] nodeKind, byte[] owned, float[] erodibility, float[] rain,
                          ErosionParameters erosion, ChannelNetwork.Parameters network, ReadParameters read, SolveControl control,
                          java.util.concurrent.ThreadFactory threadFactory) {
        this(originX, originZ, spacing, width, height, seaLevel, baseElevation, nodeKind, owned, erodibility, rain, erosion, network,
            read, control, threadFactory, BoundaryMode.LEGACY_CUT);
    }

    public HydrologyInput(double originX, double originZ, double spacing, int width, int height, double seaLevel,
                          float[] baseElevation, byte[] nodeKind, byte[] owned, float[] erodibility, float[] rain,
                          ErosionParameters erosion, ChannelNetwork.Parameters network, ReadParameters read, SolveControl control,
                          java.util.concurrent.ThreadFactory threadFactory, BoundaryMode boundaryMode) {
        this(originX, originZ, spacing, width, height, seaLevel, baseElevation, nodeKind, owned, erodibility, rain,
            erosion, network, read, control, threadFactory, boundaryMode, null);
    }

    private HydrologyInput(double originX, double originZ, double spacing, int width, int height, double seaLevel,
                           float[] baseElevation, byte[] nodeKind, byte[] owned, float[] erodibility, float[] rain,
                           ErosionParameters erosion, ChannelNetwork.Parameters network, ReadParameters read, SolveControl control,
                           java.util.concurrent.ThreadFactory threadFactory, BoundaryMode boundaryMode, TerraceDrainage.BlockBase blockBase) {
        java.util.Objects.requireNonNull(boundaryMode, "boundaryMode");
        int n = Math.multiplyExact(width, height);
        if (baseElevation.length != n || nodeKind.length != n || owned.length != n || erodibility.length != n || rain.length != n) {
            throw new IllegalArgumentException("array sizes do not match " + width + " x " + height);
        }
        if (!(spacing > 0.0)) throw new IllegalArgumentException("spacing must be positive");
        for (int i = 0; i < n; i++) {
            byte k = nodeKind[i];
            if (k != OCEAN && k != LAND && k != OUTSIDE && k != FOREIGN_LAND && k != UNOWNED_LAND) {
                throw new IllegalArgumentException("node " + i + ": unknown kind " + k);
            }
            if (k == FOREIGN_LAND && owned[i] != 0) throw new IllegalArgumentException("node " + i + ": foreign land cannot be owned");
            if (k == UNOWNED_LAND && owned[i] != 0) throw new IllegalArgumentException("node " + i + ": unowned land cannot be owned");
            if (boundaryMode == BoundaryMode.OWNED_DIVIDE && k == OUTSIDE) {
                throw new IllegalArgumentException("node " + i + ": OWNED_DIVIDE does not accept OUTSIDE cuts");
            }
            if (boundaryMode == BoundaryMode.LEGACY_CUT && k == UNOWNED_LAND) {
                throw new IllegalArgumentException("node " + i + ": LEGACY_CUT does not accept UNOWNED_LAND");
            }
        }
        this.originX = originX;
        this.originZ = originZ;
        this.spacing = spacing;
        this.width = width;
        this.height = height;
        this.seaLevel = seaLevel;
        this.baseElevation = baseElevation;
        this.nodeKind = nodeKind;
        this.owned = owned;
        this.erodibility = erodibility;
        this.rain = rain;
        this.erosion = erosion;
        this.network = network;
        this.read = read;
        this.control = control == null ? SolveControl.NONE : control;
        this.threadFactory = threadFactory;
        this.boundaryMode = boundaryMode;
        this.blockBase = blockBase;
    }

    public HydrologyInput withBlockBase(TerraceDrainage.BlockBase base) {
        return new HydrologyInput(originX, originZ, spacing, width, height, seaLevel, baseElevation, nodeKind, owned,
            erodibility, rain, erosion, network, read, control, threadFactory, boundaryMode, base);
    }
}
