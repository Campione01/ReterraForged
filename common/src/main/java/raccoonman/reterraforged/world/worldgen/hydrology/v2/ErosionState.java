package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * All per-node solver arrays. A node is active when it is island land and not on the lattice border; every other node is a
 * BASE outlet whose elevation is {@code max(z0, seaLevel)} for non-land and {@code z0} for border land. Active nodes therefore
 * never touch the border and the inner loops need no bounds checks.
 */
public final class ErosionState {
    public final Lattice lattice;
    /** Base level under the relief of the moment, in blocks. Only the uplift writes it, and never while it is the borrowed terrain. */
    public float[] z0;
    /** Heights before erosion, in blocks, that belong to the input and are never written. Null when the solve copied them. */
    private float[] terrain;
    /** Starting surface when the solve continues from a coarser level (multi-resolution); null means z0. */
    public float[] initialSurface;
    /** Working elevation. Lake nodes hold the epsilon routing surface while solving; see {@link #finalElevation()}. */
    public final float[] z;
    public final byte[] flags;
    /** Relative erodibility. Null once a solve on lent drivers has ended. */
    public float[] kRock;
    /** Moisture-derived rain for rock and cliff materials. Null once a solve on lent drivers has stored the rock. */
    public float[] rain;
    /** Local contribution to routing, aliased to rain for the legacy profile. Null once a publication has its landforms. */
    public float[] runoff;
    /** The parameters of {@link #criticalSlopeAt}, or null before the solve has set its slope limits. */
    private ErosionParameters slopeRule;
    /** Steepest descent of the base level at the start, blocks per block, for the first alluvium. Null once a solve has laid it. */
    public float[] baseSlope;
    /** Lake of each node, -1 on land. */
    public final SparseIds lakeId;
    /** Drop of each node in the latest incision pass in blocks; planation uses it to tell graded channels from knickpoints. Null
     * once a publication has routed for the last time. */
    public SparseColumn lastDrop;
    public float[] lakeLevel = new float[0];
    public int[] lakeOutlet = new int[0];
    public int lakeCount;
    /** Incision floor per node in blocks (lake outlets and lake beds), negative infinity without one, or null when there are no lakes. */
    public SparseColumn minElevation;
    public final double seaLevel;
    public int activeCount;
    /** The regions of the heap that the solve is admitted to. Every figure of its columns counts what they leave empty there. */
    HeapRegions regions = HeapRegions.NONE;
    boolean regularEvolution;
    // One solve owns the Q5 memo lease between the two pack passes.
    ValleyGradeProjection.Pending pendingValley;
    /** 5b: alluvium thickness per node in blocks (the top of z that is alluvium), or null when 5b's layer is off. */
    public float[] alluvium;
    /** Opening rock datum, retained through valley classification only. */
    float[] openingNativeCover;
    /** The cover already exists, all zero, in a column that belongs to the input. */
    boolean openingCoverLent;
    /** Rock and rain are copies that the solve made for itself, not columns of its input. */
    boolean ownsDrivers;
    boolean retainFinalSlopeMaterial;
    int safetyShortfalls, safetyFallbackGroups, safetyFallbackColumns;
    java.util.Map<Integer, SlopeCover> finalSlopeCover = java.util.Map.of();

    public record SlopeCover(Round6Contracts.Material material, float thickness, float ground, float cover) { }

    /** An exact material node whose final paired credit still owns the same solid layer. */
    public SlopeCover retainedSlopeMaterial(int x, int z) {
        double col = (x - epochOriginX) / lattice.spacing, row = (z - epochOriginZ) / lattice.spacing;
        if (col < 0 || col >= lattice.width || row < 0 || row >= lattice.height
                || col != (int) col || row != (int) row || alluvium == null) return null;
        int node = (int) row * lattice.width + (int) col;
        var material = finalSlopeCover.get(node);
        return material != null && this.z[node] == material.ground() && alluvium[node] == material.cover() ? material : null;
    }

    /** 5b: sediment set loose at each node in the current step (node heights), or null when sediment transport is off. */
    public SparseColumn supply;
    /** 5b: fill of each lake node's bed (the bed is bed() + lakeBedFill), or null. */
    public SparseColumn lakeBedFill;
    /** 5b: shoal laid on each sea node's floor, blocks, or null. */
    public SparseColumn seaFill;
    /** 5b: everything the sediment pass laid on each node, blocks, or null. */
    public SparseColumn deposited;
    /** 5b: cliff share 0 .. 1 of each node (the rock value), for the critical slope of the hillslope flux, or null. */
    public float[] cliff;
    /** 5b: set when lakes may have changed (start, every lake update that re-floods); the sediment pass re-measures them. */
    public boolean lakesChanged = true;
    /** 5e: 1 on nodes a committed capture cut (the corridor, zone by record), or null when no capture was committed. */
    public byte[] corridor;
    /** 5e: band outlets of a direct caller of the erosion, or null; {@link #inBand} is the one reader. */
    public boolean[] bandBase;
    private java.util.BitSet band;
    /** 5d: the last floor paid for by the solve, or null with terraces off. */
    public FloorRecord floorRecord;
    Round6Contracts.DriverFields epochDrivers;
    EpochWriteMask epochWriteMask;
    GlacierBasins glaciers;
    double iceScale = 1;
    ChannelNetwork.Parameters placedChannelParameters;
    /** Gives the valley floors sides of their own. Null when they have the solver's own width on both sides. */
    public FloorShape.Rule floorRule;
    /** Fans of the final routing, held through the packs, null without a raised node. */
    public RiverFans.Report fans;
    LeveeMarks levees;
    /** Final channel mask, after all erosion and rerouting. */
    public ChannelStarts starts;
    public it.unimi.dsi.fastutil.ints.Int2FloatOpenHashMap retreatedDischarge;
    /** Sparse profiles from the gorge pass through the last course drawing. */
    GorgeTrace gorges;
    boolean joinWetFringe;
    boolean fringeChanged;
    /** Beds of nodes that a lake took in later, in blocks. NaN, which is no bed, stands for the datum. Null before the first. */
    private SparseColumn ownBeds;
    private int ownBedCount;
    double epochOriginX;
    double epochOriginZ;
    double adaptiveDatumScale = 1.0;
    private byte[] epochKinds;
    byte[] mouthKinds;
    boolean tallFalls;
    /** Blocks beside a lower river over which its reader takes the water out of a lake. */
    double lakeStrip;

    // Quick releases the mouth mask before drawing the courses and has no epoch reader.
    public void beginCourses(byte[] kinds, ReadParameters read) {
        mouthKinds = kinds;
        tallFalls = FallRules.tall(read);
        lakeStrip = read.lakeStrip;
    }

    /** Borrow the same node classifications the delta writer uses, only while drawing the network. */
    public void mouthKinds(byte[] kinds) { mouthKinds = kinds; }
    HydrologyInput.Q4Placement q4Placement;
    ReadParameters epochRead;
    byte[] epochOwned;
    /** The shared step columns while the fixed epochs run, null before and after them and without them. */
    EpochColumns epochColumns;
    /** Those columns again, from the last epoch to the stored form. Null before, afterwards and without the fixed epochs. */
    PackColumns packColumns;
    private float[] optionalShapeReference;
    private final java.util.concurrent.atomic.LongAdder boundedShapeCuts = new java.util.concurrent.atomic.LongAdder();

    public ErosionState(Lattice lattice, float[] z0, byte[] land, float[] kRock, float[] rain, double seaLevel) {
        this(lattice, z0, land, kRock, rain, rain, seaLevel);
    }

    public ErosionState(Lattice lattice, float[] z0, byte[] land, float[] kRock, float[] rain, float[] runoff, double seaLevel) {
        int n = lattice.size;
        if (z0.length != n || land.length != n || kRock.length != n || rain.length != n || runoff.length != n) {
            throw new IllegalArgumentException("array sizes do not match the lattice");
        }
        this.lattice = lattice;
        this.z0 = z0;
        this.z = new float[n];
        this.flags = new byte[n];
        this.kRock = kRock;
        this.rain = rain;
        this.runoff = runoff;
        this.baseSlope = new float[n];
        this.lakeId = new SparseIds(n, -1);
        this.lastDrop = new SparseColumn(n, 0f);
        this.seaLevel = seaLevel;
        float sea = (float) seaLevel;
        int active = 0;
        for (int i = 0; i < n; i++) {
            boolean isLand = land[i] != 0;
            if (!isLand || lattice.onBorder(i)) {
                flags[i] = NodeFlags.BASE;
                z[i] = isLand ? z0[i] : Math.max(z0[i], sea);
            } else {
                if (!(rain[i] > 0f) || Float.isInfinite(rain[i]) || !(kRock[i] > 0f) || Float.isInfinite(kRock[i]) || Float.isNaN(z0[i])) {
                    throw new IllegalArgumentException("node " + i + ": rain and kRock must be positive and finite, z0 finite");
                }
                if (runoff != rain && (!(runoff[i] >= 0f) || !Float.isFinite(runoff[i]))) {
                    throw new IllegalArgumentException("node " + i + ": local runoff must be nonnegative and finite");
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

    double lakeFillDepthAt(int node, double minimumDepth) {
        return epochWriteMask == null ? minimumDepth : epochWriteMask.lakeFillDepthAt(node, minimumDepth);
    }

    boolean epochLandAllowed(int node) {
        return epochWriteMask == null || epochWriteMask.land().get(node);
    }

    boolean sameEpochBasin(int first, int second) {
        return epochWriteMask == null || epochWriteMask.sameBasin(this, first, second);
    }

    void admitDrainageWrite(int node) {
        if (epochWriteMask != null) epochWriteMask.admitDrainage(node);
    }

    /**
     * Makes z0 the borrowed terrain of an uplift: from now on it is only read. Call it once the fixed outlets are set and before
     * any relief is scaled. Returns false and changes nothing when an outlet has another height than {@link #outletDatum} derives.
     */
    boolean borrowTerrain() {
        terrain = z0;
        for (int i = 0; i < lattice.size; i++) {
            if (!active(i) && Float.floatToRawIntBits(prescribed(i)) != Float.floatToRawIntBits(z[i])) {
                terrain = null;
                return false;
            }
        }
        return true;
    }

    /** The borrowed heights before erosion, read only, or null. */
    float[] borrowedTerrain() { return terrain; }

    /** With the full relief the base level is the borrowed terrain again and gives up its own column. */
    void completeRelief() {
        if (terrain != null && z0 != terrain && java.util.Arrays.equals(z0, terrain)) z0 = terrain;
    }

    /** Full-relief height of a fixed outlet, in blocks. A copy of the terrain holds it at the node, the borrowed terrain has the
     * sea floor there. */
    float outletDatum(float[] heights, int node) { return heights == terrain ? prescribed(node) : heights[node]; }

    private float prescribed(int node) {
        if (wall(node)) return z[node];
        return terminal(node) == Round6Contracts.Terminal.SEA ? (float) seaLevel : terrain[node];
    }

    /** Fixed receiving boundary: upstream flow may end here, but the node itself has no receiver and never erodes. */
    public void makeFixedOutlet(int i, float elevation) {
        if (active(i)) activeCount--;
        flags[i] = NodeFlags.BASE;
        z[i] = elevation;
    }

    /** 5e: a fixed boundary on foreign, unowned or frozen-band land. It receives like a sea outlet but is none. */
    void makeBandOutlet(int i, float elevation) {
        makeFixedOutlet(i, elevation);
        if (band == null) band = new java.util.BitSet(lattice.size);
        band.set(i);
    }

    boolean inBand(int i) { return bandBase == null ? band != null && band.get(i) : bandBase[i]; }

    /** Whether the solve has band outlets at all; never without a partition. */
    public boolean hasBand() { return bandBase != null || band != null; }

    /** Makes node i a wall: not solved, no flow enters or leaves it, its correction is zero. */
    public void makeWall(int i) {
        if (active(i)) activeCount--;
        flags[i] = (byte) (NodeFlags.BASE | NodeFlags.WALL);
        z[i] = Float.MAX_VALUE;
    }

    public boolean wall(int i) {
        return (flags[i] & NodeFlags.WALL) != 0;
    }

    void configureEpoch(HydrologyInput in, byte[] kind) {
        epochOriginX = in.originX;
        epochOriginZ = in.originZ;
        epochKinds = kind;
        q4Placement = in.q4Placement;
        if (q4Placement != null) {
            epochRead = in.read;
            epochOwned = in.owned;
        }
    }

    Round6Contracts.Terminal terminal(int i) {
        if (active(i) || wall(i)) return Round6Contracts.Terminal.NONE;
        if (epochKinds != null) {
            return switch (epochKinds[i]) {
                case HydrologyInput.OCEAN -> Round6Contracts.Terminal.SEA;
                case HydrologyInput.FOREIGN_LAND -> Round6Contracts.Terminal.FOREIGN_FIXED;
                case HydrologyInput.UNOWNED_LAND -> Round6Contracts.Terminal.UNOWNED_FIXED;
                case HydrologyInput.LAND -> inBand(i) ? Round6Contracts.Terminal.AUTHORIZED_PARTITION
                    : Round6Contracts.Terminal.NONE;
                default -> Round6Contracts.Terminal.NONE;
            };
        }
        // Direct solver fixtures declare receiving nodes through the non-land mask or makeFixedOutlet.
        return Round6Contracts.Terminal.AUTHORIZED_PARTITION;
    }

    float groundAt(int i) {
        if ((flags[i] & NodeFlags.LAKE) != 0) return bedAt(i) + (lakeBedFill == null ? 0f : lakeBedFill.get(i));
        return wall(i) ? z0[i] : z[i];
    }

    /** Computes the steepest base slope (for reports) and fixes the rule that gives each node its critical slope from its rock. */
    public void initSlopeLimits(ErosionParameters p) {
        initSlopeLimits(p, null);
    }

    /** {@code workers} may be null, then the calling thread does all the work. */
    void initSlopeLimits(ErosionParameters p, RowParallel workers) {
        slopeRule = p;
        RowParallel.RowTask task = (from, to) -> {
            for (int i = from * lattice.width, end = to * lattice.width; i < end; i++) {
                if (!active(i)) continue;
                double best = 0.0;
                for (int k = 0; k < 8; k++) {
                    int j = i + lattice.offset[k];
                    double s = (z0[i] - (active(j) ? z0[j] : z[j])) * lattice.inverseDistance[k];
                    if (s > best) best = s;
                }
                baseSlope[i] = (float) best;
            }
        };
        if (workers == null) task.run(0, lattice.height);
        else workers.forRows(lattice.height, task);
    }

    /** Critical hillslope gradient (blocks per block) of an active node from its rock, hard rock stands steeper. Zero at all other nodes. */
    float criticalSlopeAt(int node) {
        return slopeRule == null || !active(node) ? 0f : (float) slopeRule.criticalSlopeFor(kRock[node]);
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
        return Math.max(criticalSlopeAt(i), Math.max(inherited, own));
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
        float floor = minElevation == null ? Float.NEGATIVE_INFINITY : minElevation.get(i);
        if (optionalShapeReference != null && proposed < current) {
            float old = optionalShapeReference[i];
            float lowest = old;
            for (int offset : lattice.offset) {
                int j = i + offset;
                if (!wall(j)) lowest = Math.min(lowest, optionalShapeReference[j]);
            }
            float descentFloor = lowest < old ? Math.nextUp(lowest) : old;
            if (proposed < Math.min(current, descentFloor)) boundedShapeCuts.increment();
            floor = Math.max(floor, descentFloor);
        }
        return proposed >= floor ? proposed : Math.max(proposed, Math.min(current, floor));
    }

    void beginOptionalShape(float[] reference) {
        optionalShapeReference = reference;
        boundedShapeCuts.reset();
    }

    long endOptionalShape() {
        optionalShapeReference = null;
        return boundedShapeCuts.sum();
    }

    private float[] terrainDatum() { return initialSurface != null ? initialSurface : z0; }

    /** Lake substrate of a node in blocks, without its mobile cover. Newly submerged ground keeps its actual substrate. */
    float bedAt(int node) {
        if (ownBedCount != 0) {
            float own = ownBeds.get(node);
            if (!Float.isNaN(own)) return own;
        }
        return terrainDatum()[node];
    }

    /** {@link #bedAt} of every node, to read only: the base level itself while no node has a bed of its own, else a new array. */
    public float[] bed() {
        if (ownBedCount == 0) return terrainDatum();
        float[] beds = terrainDatum().clone();
        for (int node = ownBeds.next(0); node < beds.length; node = ownBeds.next(node + 1)) beds[node] = ownBeds.get(node);
        return beds;
    }

    /** Nodes with a bed of their own. */
    int ownBeds() { return ownBedCount; }

    /** Heap bytes that the layers and masks can still take. They write to active nodes, which lie in at most {@code land} pages of
     * {@link SparseWords}, and only the shoals before the mouths write anywhere else. */
    long layerGrowth(int land) {
        int n = lattice.size;
        long bytes = 0;
        for (SparseWords layer : new SparseWords[] {lakeId, lastDrop, minElevation, supply, lakeBedFill}) {
            if (layer != null) bytes += layer.growthBytes(land);
        }
        for (SparseWords layer : new SparseWords[] {seaFill, deposited}) {
            if (layer != null) bytes += layer.growthBytes(seaFill == null ? land : Math.ceilDiv(n, SparseWords.PAGE));
        }
        if (lakeBedFill != null) bytes += ownBeds == null ? SparseWords.bytes(n, land) : ownBeds.growthBytes(land);
        if (floorRecord != null) bytes += floorRecord.growthBytes(land);
        // The first capture opens the corridors.
        if (corridor == null) bytes += regions.bytes(n);
        return epochWriteMask == null ? bytes : bytes + epochWriteMask.growthBytes(n);
    }

    /** Heap bytes of the layers and masks of any state at most, while no more than {@code land} pages of {@link SparseWords} hold
     * land. The two layers of its drivers are among them, the columns and the arrays of the lakes are not. */
    static long maximumLayers(int nodes, int land) {
        return layers(nodes, land, Math.ceilDiv(nodes, SparseWords.PAGE));
    }

    /** The same when {@code wet} pages of the two layers that reach into the sea are in use. */
    static long layers(int nodes, int land, int wet) {
        // By land: lake ids, last drops, lowest heights, supply, lake fill and own beds. With the sea: sea fill and deposits.
        return (6 + 2) * SparseWords.bytes(nodes, land) + 2 * SparseWords.bytes(nodes, wet) + FloorRecord.bytes(nodes, land)
            + EpochWriteMask.maximumBytes(nodes);
    }

    /** Heap bytes at most of what {@link #keepSettledTerrain} leaves beside the input and {@link SolverColumns#PUBLISHED}, with so many
     * pages of each layer in use and lake arrays of {@code lakes} slots. */
    static long settledBytes(int nodes, int land, int lakes, HeapRegions regions) {
        // Alluvium and corridors, lake ids, lowest heights and supply, levels and outlets of the lakes, and the marks.
        return regions.bytes((long) Float.BYTES * nodes) + regions.bytes(nodes) + 3 * SparseWords.bytes(nodes, land)
            + (long) (Float.BYTES + Integer.BYTES) * lakes + EpochWriteMask.maximumBytes(nodes);
    }

    /** Heap bytes of the columns that a solve has only when it does not borrow its drivers, or with cliff shares, a start surface of
     * its own or the bands of a partition. They stay through the epochs. */
    long ownColumns() {
        return (ownsDrivers ? regions.bytes(kRock) + regions.bytes(rain) : 0L)
            + (openingCoverLent ? 0L : regions.bytes((long) Float.BYTES * lattice.size)) + regions.bytes(cliff)
            + (initialSurface == z0 ? 0L : regions.bytes(initialSurface)) + regions.bytes(bandBase) + SolverColumns.bytes(band);
    }

    /** Heap bytes of the columns and layers that this state holds beyond the input and {@link SolverColumns#SETTLED}. The runoff is
     * charged with the climate that it comes from, the shared step columns by who uses them. */
    long heldBytes() {
        long bytes = (z0 == terrain ? 0L : regions.bytes(z0)) + (initialSurface == z0 ? 0L : regions.bytes(initialSurface))
            + (ownsDrivers ? regions.bytes(kRock) + regions.bytes(rain) : 0L) + regions.bytes(baseSlope)
            + regions.bytes(alluvium) + (openingCoverLent ? 0L : regions.bytes(openingNativeCover))
            + regions.bytes(cliff) + regions.bytes(corridor) + SolverColumns.bytes(lakeLevel) + SolverColumns.bytes(lakeOutlet)
            + regions.bytes(bandBase) + SolverColumns.bytes(band);
        for (SparseWords layer : new SparseWords[] {lakeId, lastDrop, minElevation, supply, lakeBedFill, seaFill, deposited, ownBeds}) {
            bytes += SolverColumns.bytes(layer);
        }
        if (floorRecord != null) bytes += floorRecord.retainedBytes();
        if (starts != null) bytes += starts.heldBytes(regions);
        if (epochWriteMask != null) bytes += epochWriteMask.heldBytes();
        return epochDrivers == null ? bytes : bytes + epochDrivers.heldBytes();
    }

    // A bed that equals the datum of the moment is still the node's own: the two move by different rules in a rescale.
    boolean preserveSubmergedBed(int node, float ground, float cover) {
        if (bedAt(node) + cover == ground) return true;
        float substrate = ground - cover;
        if (substrate + cover != ground) return false;
        if (ownBeds == null) ownBeds = new SparseColumn(lattice.size, Float.NaN);
        if (Float.isNaN(ownBeds.get(node))) ownBedCount++;
        ownBeds.set(node, substrate);
        return true;
    }

    void releaseSubmergedBed(int node) {
        if (ownBedCount == 0 || Float.isNaN(ownBeds.get(node))) return;
        ownBeds.set(node, Float.NaN);
        ownBedCount--;
    }

    /** Moves a bed of its own with the relief. Call it before z0 takes the new datum. Bands may do this for different nodes. */
    void rescaleSubmergedBed(int node, float newDatum, double ratio, boolean additive) {
        if (ownBedCount == 0) return;
        float own = ownBeds.get(node);
        if (Float.isNaN(own)) return;
        ownBeds.set(node, additive ? (float) ((double) own + ((double) newDatum - z0[node]))
            : (float) (seaLevel + ratio * ((double) own - seaLevel)));
    }

    record SubstrateSnapshot(int[] nodes, float[] values) {}

    SubstrateSnapshot snapshotSubmergedBeds() {
        if (ownBedCount == 0) return null;
        int[] nodes = new int[ownBedCount];
        float[] values = new float[ownBedCount];
        for (int i = 0, node = -1; i < nodes.length; i++) {
            node = ownBeds.next(node + 1);
            nodes[i] = node;
            values[i] = ownBeds.get(node);
        }
        return new SubstrateSnapshot(nodes, values);
    }

    void restoreSubmergedBeds(SubstrateSnapshot saved) {
        ownBedCount = 0;
        if (ownBeds != null) ownBeds.clear();
        if (saved == null) return;
        for (int i = 0; i < saved.nodes.length; i++) ownBeds.set(saved.nodes[i], saved.values[i]);
        ownBedCount = saved.nodes.length;
    }

    /**
     * After the landforms of a publication: heights, flags, lakes, incision floors, alluvium and loose supply stay. The base
     * level goes too, so a late reader of a bed or of the ground under water fails instead of missing its fill.
     */
    void keepSettledTerrain() {
        openingNativeCover = null;
        lakeBedFill = seaFill = deposited = null;
        floorRecord = null;
        z0 = null;
        runoff = null;
        epochDrivers = null;
        ownBeds = null;
        ownBedCount = 0;
        if (epochWriteMask != null) epochWriteMask.releaseBasins();
    }

    /** 5b: removes up to {@code amount} of node i's alluvium (a lowering takes the cover first, the youngest deposit first). */
    public void takeAlluvium(int i, double amount) {
        if (alluvium == null || !(amount > 0.0)) return;
        float h = alluvium[i];
        if (h <= 0f) return;
        alluvium[i] = amount >= h ? 0f : (float) (h - amount);
        // The deposit is part of the alluvium (never more), so it can only be there where alluvium is.
        if (deposited != null) {
            float d = deposited.get(i);
            if (d > 0f) deposited.set(i, amount >= d ? 0f : (float) (d - amount));
        }
    }

    /** Elevation of the eroded terrain: lake beds return to their bed (5b: plus its fill), everything else is the working elevation. */
    public float[] finalElevation() { return finalElevation(new float[z.length]); }

    /** As {@link #finalElevation()}, written into a column with one value per node, which it returns. */
    float[] finalElevation(float[] out) {
        System.arraycopy(z, 0, out, 0, z.length);
        for (int i = 0; i < out.length; i++) {
            if ((flags[i] & NodeFlags.LAKE) != 0) out[i] = lakeBedFill == null ? bedAt(i) : bedAt(i) + lakeBedFill.get(i);
            else if ((flags[i] & NodeFlags.WALL) != 0) out[i] = z0[i];
        }
        return out;
    }
}
