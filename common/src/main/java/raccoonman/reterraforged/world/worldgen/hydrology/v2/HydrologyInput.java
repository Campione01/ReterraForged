package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Input of a solve on a regular lattice: node (i, j) is block (originX + i * spacing, originZ + j * spacing), arrays row-major
 * ({@code n = j * width + i}). The arrays are read, never written; the caller must not change them during the solve.
 * {@link #lendingDrivers()} makes the one exception.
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
    /** Raw R18 controls, with the canonical producer and ownership fingerprint. */
    public final DriverControlSource driverControls;
    public final Q4Placement q4Placement;
    /** Optional runoff-only weather field. The legacy material drivers remain independent. */
    public final ClimateRunoffControls climateRunoff;
    /** Exact native preparation data for the optional adaptive epoch representation. */
    public final AdaptiveEpochInput adaptiveEpoch;
    /** Whose the sea is beyond the nodes that are owned, or null: then a delta keeps to those. */
    public final SeaOwner seaOwner;
    /** Where the rock of the world is pale, or null: nobody needs to know it, or the world has no layers. */
    public final PaleRock paleRock;
    /** Live craters in the terrain before rivers, or null when the world has none. */
    public final CraterReserve craters;
    /** The ground that the height filters of the world leave, or null: then no lake asks for it. */
    public final WornGround wornGround;
    /** True while a solve works in the lent drivers. Null when the caller does not lend them. */
    final java.util.concurrent.atomic.AtomicBoolean driverLending;

    /** Tells whose a block of sea is, from the raw terrain alone. Only the thread that solves may ask. */
    @FunctionalInterface
    public interface SeaOwner {
        /** Whether the sea at this block belongs to the landmass that is being solved. */
        boolean owns(int blockX, int blockZ);
    }

    /** Finds diorite and calcite in the rock as the world generates it. Any thread may ask. */
    @FunctionalInterface
    public interface PaleRock {
        /** Blocks of a column that one answer tells about. */
        int BLOCKS = 16;

        /**
         * @param surfaceY the highest block of the column that is ground or water: older worlds hang their layers from it
         * @param topY     the highest block asked for
         * @return a bit for each of {@link #BLOCKS} blocks, set where it is pale: the lowest for topY, the next ones for the blocks below
         */
        int below(int blockX, int blockZ, int surfaceY, int topY);
    }

    /** The bare ground after the height filters of the world, as if it had no water. Any thread may open a lane. */
    public interface WornGround {
        /** Reads for one thread at a time. */
        @FunctionalInterface
        interface Lane {
            /** Height of the column in blocks. */
            double height(int blockX, int blockZ);
        }

        /** @param check the cancellation probe of the caller, asked while the ground is made */
        Lane lane(Runnable check);

        /** Heap bytes of one lane at most. */
        long laneBytes();
    }

    /** {@link #run()} releases rejected material while keeping the adaptive graph and its arc pages readable.
     * {@link #close()} retires the backing when the whole solve ends, including cancellation and failure. */
    public interface Q4Retry extends Runnable, AutoCloseable {
        @Override void close();
    }

    public record Q4Placement(Q4PlacementGate gate, TerraceDrainage.BlockBase exactBase,
                              Q4PlacementGate.FilteredBaseFactory filteredBase, int filterApron, Runnable releaseForRetry) {
        public Q4Placement(Q4PlacementGate gate, TerraceDrainage.BlockBase exactBase) {
            this(gate, java.util.Objects.requireNonNull(exactBase, "post-filter base"), null, 0, null);
        }

        public Q4Placement {
            java.util.Objects.requireNonNull(gate, "gate");
            if ((exactBase == null) == (filteredBase == null) || filterApron < 0
                || (filteredBase == null) != (releaseForRetry == null)) {
                throw new IllegalArgumentException("Q4 needs one exact post-filter placement source and a native retry release");
            }
        }
    }

    public record DriverControlSource(Drivers.Controls grid, String sha256) {
        public DriverControlSource {
            java.util.Objects.requireNonNull(grid, "grid");
            if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Raw driver controls require a canonical SHA-256");
            }
        }
    }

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
            erosion, network, read, control, threadFactory, boundaryMode, null, null, null, null, null, null, null, null, null, null, false);
    }

    private HydrologyInput(double originX, double originZ, double spacing, int width, int height, double seaLevel,
                           float[] baseElevation, byte[] nodeKind, byte[] owned, float[] erodibility, float[] rain,
                           ErosionParameters erosion, ChannelNetwork.Parameters network, ReadParameters read, SolveControl control,
                           java.util.concurrent.ThreadFactory threadFactory, BoundaryMode boundaryMode,
                           TerraceDrainage.BlockBase blockBase, DriverControlSource driverControls, Q4Placement q4Placement,
                           ClimateRunoffControls climateRunoff, AdaptiveEpochInput adaptiveEpoch,
                           java.util.concurrent.atomic.AtomicBoolean driverLending, SeaOwner seaOwner, PaleRock paleRock,
                           CraterReserve craters, WornGround wornGround, boolean checkedGrid) {
        java.util.Objects.requireNonNull(boundaryMode, "boundaryMode");
        if (!checkedGrid) checkGrid(width, height, spacing, baseElevation, nodeKind, owned, erodibility, rain, boundaryMode);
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
        this.driverControls = driverControls;
        this.q4Placement = q4Placement;
        this.climateRunoff = climateRunoff;
        this.adaptiveEpoch = adaptiveEpoch;
        this.driverLending = driverLending;
        this.seaOwner = seaOwner;
        this.paleRock = paleRock;
        this.craters = craters;
        this.wornGround = wornGround;
        if (adaptiveEpoch != null && !erosion.epochFlow) {
            throw new IllegalArgumentException("Adaptive epochs require the validated epoch-flow profile");
        }
        if (q4Placement != null && (!erosion.epochFlow || !erosion.sediment)) {
            throw new IllegalArgumentException("Q4 placement needs validated epochs with sediment");
        }
        if (driverControls != null && !erosion.epochFlow) {
            throw new IllegalArgumentException("Raw driver controls require the validated epoch profile");
        }
    }

    private static void checkGrid(int width, int height, double spacing, float[] baseElevation, byte[] nodeKind, byte[] owned,
                                  float[] erodibility, float[] rain, BoundaryMode boundaryMode) {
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
    }

    /** The same grid with other options. */
    private HydrologyInput with(TerraceDrainage.BlockBase blockBase, DriverControlSource driverControls, Q4Placement q4Placement,
                                ClimateRunoffControls climateRunoff, AdaptiveEpochInput adaptiveEpoch,
                                java.util.concurrent.atomic.AtomicBoolean driverLending) {
        return new HydrologyInput(originX, originZ, spacing, width, height, seaLevel, baseElevation, nodeKind, owned, erodibility, rain,
            erosion, network, read, control, threadFactory, boundaryMode, blockBase, driverControls, q4Placement, climateRunoff,
            adaptiveEpoch, driverLending, seaOwner, paleRock, craters, wornGround, true);
    }

    /** With the owner of the sea around the landmass, for {@link RiverDeltas}. */
    public HydrologyInput withSeaOwner(SeaOwner owner) {
        return new HydrologyInput(originX, originZ, spacing, width, height, seaLevel, baseElevation, nodeKind, owned, erodibility, rain,
            erosion, network, read, control, threadFactory, boundaryMode, blockBase, driverControls, q4Placement, climateRunoff,
            adaptiveEpoch, driverLending, owner, paleRock, craters, wornGround, true);
    }

    /** With the rock below the rivers, for {@link RiverKinds}. */
    public HydrologyInput withPaleRock(PaleRock rock) {
        return new HydrologyInput(originX, originZ, spacing, width, height, seaLevel, baseElevation, nodeKind, owned, erodibility, rain,
            erosion, network, read, control, threadFactory, boundaryMode, blockBase, driverControls, q4Placement, climateRunoff,
            adaptiveEpoch, driverLending, seaOwner, rock, craters, wornGround, true);
    }

    public HydrologyInput withCraters(CraterReserve reserve) {
        if (reserve == craters) return this;
        return new HydrologyInput(originX, originZ, spacing, width, height, seaLevel, baseElevation, nodeKind, owned, erodibility, rain,
            erosion, network, read, control, threadFactory, boundaryMode, blockBase, driverControls, q4Placement, climateRunoff,
            adaptiveEpoch, driverLending, seaOwner, paleRock, reserve, wornGround, true);
    }

    /** With the ground that the filters of the world leave, for {@link LakeRims}. */
    public HydrologyInput withWornGround(WornGround ground) {
        return new HydrologyInput(originX, originZ, spacing, width, height, seaLevel, baseElevation, nodeKind, owned, erodibility, rain,
            erosion, network, read, control, threadFactory, boundaryMode, blockBase, driverControls, q4Placement, climateRunoff,
            adaptiveEpoch, driverLending, seaOwner, paleRock, craters, ground, true);
    }

    /**
     * Lets one publication solve at a time work in {@link #erodibility} and {@link #rain} instead of in copies of them. What
     * they hold is undefined while it runs, and every sampled bit is back when it returns or throws. The caller makes sure
     * that nobody reads them in between, through whatever input.
     */
    public HydrologyInput lendingDrivers() {
        if (driverLending != null) return this;
        return with(blockBase, driverControls, q4Placement, climateRunoff, adaptiveEpoch, new java.util.concurrent.atomic.AtomicBoolean());
    }

    public HydrologyInput withBlockBase(TerraceDrainage.BlockBase base) {
        return with(base, driverControls, q4Placement, climateRunoff, adaptiveEpoch, driverLending);
    }

    public HydrologyInput withAdaptiveEpoch(AdaptiveEpochInput source) {
        if (source == adaptiveEpoch) return this;
        return with(blockBase, driverControls, q4Placement, climateRunoff, source, driverLending);
    }

    public HydrologyInput withClimateRunoff(ClimateRunoffControls source) {
        if (source == climateRunoff) return this;
        return with(blockBase, driverControls, q4Placement, source, adaptiveEpoch, driverLending);
    }

    public HydrologyInput withDriverControls(DriverControlSource source) {
        return with(blockBase, source, q4Placement, climateRunoff, adaptiveEpoch, driverLending);
    }

    public HydrologyInput withQ4Placement(Q4PlacementGate gate, TerraceDrainage.BlockBase exactBase) {
        return withQ4Placement(new Q4Placement(gate, exactBase));
    }

    /** A plain callback can release the arc pages, so the retry builds a fresh graph.
     * Only a {@link Q4Retry} allows the two attempts of one solve to share the graph. */
    public HydrologyInput withQ4Placement(Q4PlacementGate gate, Q4PlacementGate.FilteredBaseFactory filteredBase,
                                         int filterApron, Runnable releaseForRetry) {
        return withQ4Placement(new Q4Placement(gate, null, filteredBase, filterApron, releaseForRetry));
    }

    HydrologyInput withoutQ4Placement() { return withQ4Placement(null); }

    private HydrologyInput withQ4Placement(Q4Placement placement) {
        return with(blockBase, driverControls, placement, climateRunoff, adaptiveEpoch, driverLending);
    }
}
