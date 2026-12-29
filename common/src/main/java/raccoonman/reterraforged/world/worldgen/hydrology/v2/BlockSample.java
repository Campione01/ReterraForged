package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

/** Caller-provided, reusable result of one block sample (no allocation per call). One instance per thread. */
public final class BlockSample {
    public static final byte NONE = 0;
    public static final byte WALL = 1;
    public static final byte FLOODPLAIN = 2;
    public static final byte FILLED = 3;
    /** Dry ground within a channel's bank zone or on a lake shore floor. */
    public static final byte BANK = 4;
    /** Wetted channel cell: absolute bed and level. */
    public static final byte CHANNEL = 5;
    /** Wetted lake cell: absolute bed and level. */
    public static final byte LAKE = 6;
    /** Owned cell below sea level after the correction (RTF's sea; water at sea level). */
    public static final byte SEA = 7;
    /** Revision 5b: dry ground the sediment pass raised by at least one block (a fan, a built floor). */
    public static final byte DEPOSIT = 8;
    /** Revision 5c, wetted relict reaches (absolute bed and level, flat): a cut-off loop still joined to its river at its
     * downstream end, an oxbow lake, a wetland (one block of water). */
    public static final byte OPEN_BRANCH = 9;
    public static final byte OXBOW = 10;
    /** Wetted (water is set) in a closed hollow, else dry ground with a wetland surface (water NaN, height not changed). */
    public static final byte WETLAND = 11;
    /** Dry groove of an old channel. */
    public static final byte PALEOCHANNEL = 12;
    /** Revision 5d: a dry terrace tread. */
    public static final byte TERRACE = 13;
    /** New land that a river has built in the sea before its mouth, see {@link RiverDeltas}. Absolute height, dry. */
    public static final byte DELTA = 14;
    /** Wetted cell of an arm between that land: absolute bed, water at sea level, {@link #channelWidth} set, no {@link #stream}. */
    public static final byte DELTA_ARM = 15;

    /** Neighbour heights for a direct question about one bank or bluff. */
    public Heightmap terrainSource;
    /** Whether the gravel of a bar reaches into its sand, for a point read without a tile or neighbour heights. */
    boolean barFront;
    /** False: the overlay does not decide this block (the rest of this sample is base height and no water). */
    public boolean owned;
    /** Final height in blocks: the bed under water, the ground elsewhere. */
    public double height;
    /** True when height is set absolutely (wetted cells, dry cells raised to a bank or shore floor); else base + correction. */
    public boolean absolute;
    /** height - base height. */
    public double correction;
    public byte landform;
    /** Water surface in blocks, NaN when dry. */
    public double water;
    /** Bed in blocks under water, NaN when dry. */
    public double bed;
    /** Width in blocks of the nearest channel when this block is wetted by it or lies in its bank zone, NaN otherwise. */
    public double channelWidth;
    /** Index of that channel's stream in the vectors, -1 when none. */
    public int stream;
    /** Lake index when wetted by a lake or on its shore floor, -1 otherwise. */
    public int lake;
    /** Revision 5c: index of the relict stream in the vectors when this block is wetted by a relict reach or lies in the
     * band of a dry one (groove, dry wetland), -1 otherwise. */
    public int relict;
    /** Revision 5d: zero off the terrace, or its level. */
    public byte terraceLevel;
    /** Entrenched stream whose wall or bed the reader sampled, otherwise -1. */
    public int entrenched = -1;
    /** Whether the chosen valley side samples a hard bed of the banded profile. */
    public boolean cliffBand;
    boolean softBankSupport;
    /** Dry height before the absolute floor (base + correction with floor damping and bank blend), NaN when wetted. */
    public double relative;
    /** Absolute floor applied to dry ground next to water (bank or shore), NaN when none. */
    public double floor;
    /** Distance in blocks to the nearest wetted channel cell or lake (lakes approximate), capped at waterSearch. */
    public double distanceToWater;
    /** Revision 5a: how far a valley side lowered this block's dry ground (relative), blocks, before the floors and the land
     * guard, which may raise the block again; 0 when no side lowered it and on channel and lake blocks (a block lowered below
     * sea level whose base lies below it is SEA and still reports the lowering). */
    public double sideCut;
    /** Revision 5b: alluvium thickness at the nearest lattice node, blocks (0 where the stored form has none). */
    public double alluvium;
    /** {@link ColumnClass} of the column, 0 where nothing is known, as everywhere in a landmass without a river table. */
    public short columnClass;
    /** Accepted world-column placement, or null for the ordinary reader path. */
    public BlockFacts.Column exactColumn;

    // Used only for the caller's detailed point query. Scalar placement keeps its existing outputs.
    boolean pointDetail;
    int geometrySegment;
    double geometryParameter;
    long depositSource;
    double laidThickness;

    // Untrusted insertion point only. Every read validates against the current packed keys.
    int nextExact;

    /** Last sparse-join window for this caller's reused sample. */
    DrainageTile joinTile;
    int joinZ;
    int joinFrom;
    int joinTo;

    /** The cell of the deltas that was asked for last, and its number there, -1 without one. */
    Object deltaSource;
    int deltaCellX, deltaCellZ, deltaCell;

    final double[] wu = new double[4];
    final double[] wv = new double[4];
    long zWeightBits;
    boolean hasZWeights;
    /** Segments whose wetted band can reach a 4-neighbour of the sampled block (revision 5a, ring floor). */
    final int[] candidates = new int[32];
    /** Revision 5b: scratch for the reading without the sediment (the sea-stays-sea cap). */
    BlockSample bare;
    /** Scratch for a partially limited terrace floor that is absent in the reference. */
    BlockSample withoutTerraces;
    int candidateCount;
    /** The segments around the squares read last, null before the first block near a channel. */
    ChannelWindow[] windows;
    BarLinks.Walk bars;
    RiverSill sill;
    SideField sides;
    SideSteps steps;
    BankContacts contacts;
    CreekSides rillBanks;

    public boolean creekSide() {
        return (shape & ColumnComposer.CREEK_SIDE) != 0;
    }

    /** A prepared rill owns its floor even where an approximate height says sea. Core channels and lakes take priority. */
    public RillPlan.Column placedRill(RillPlan plan, int x, int z) {
        if (!owned || !plan.isRiverColumnPlan()) return null;
        if (landform == CHANNEL || landform == OPEN_BRANCH || landform == DELTA_ARM
                || landform == LAKE || landform == OXBOW || landform == WETLAND && Double.isFinite(water)) return null;
        return rillAt(plan, x, z);
    }

    /** A placement read already visited the plan in this row, including the exact centre column. */
    public RillPlan.Column rillAt(RillPlan plan, int x, int z) {
        return rillBanks != null && rillBanks.contains(plan, x, z) ? rillBanks.at(x) : plan.at(x, z);
    }

    /** Segment and parameter that wet this block or the neighbour asked for last, and those of the highest neighbour. */
    int waterSegment;
    /** On a dressed bank, its selected channel before the final land guard. */
    int bankSegment;
    double waterParameter;
    int ringSegment;
    double ringParameter;
    /** Largest valley-side lowering of the segments around the sampled block, the least share of a reach, that side's reach. */
    double sideMost;
    double sideShare;
    double sideWide;
    // Upper limit of a shoulder lift after the ordinary confined cut and toe.
    double sideRoof = Double.POSITIVE_INFINITY;
    // Whole blocks from the water, zero inside the bank or outside a shaped valley.
    int shoulderDistance;
    BlockSample bankStrip;
    // SECTION keeps the two binding segments separately from the hydrologic winner.
    int highSegment, lowSegment;
    double highT, highEdge, highTop, highBound;
    double lowT, lowEdge, lowTop, lowBound;

    int supportCenter;
    boolean completeSupport;
    StoredForm.Tile rockTile;
    int rockRow;
    double rockHard;
    /** The highest bank floor of the streams around, its stream, distance and that stream's nearest segment, parameter and
     * bank zone; for the floor's bound, the vector from the block to that point and the stream's level there. */
    double floorTop;
    double floorE;
    int floorStream;
    int floorQ;
    double floorT;
    double floorZone;
    double floorDx;
    double floorDz;
    double floorLevel;
    /** For the floor's bound: the nearest channel by wetted edge, its level at the block's projection (-inf when the block
     * lies outside its bank zone) and the vector from the block to that projection. */
    int edgeStream;
    double edgeLevel;
    double edgeDx;
    double edgeDz;
    /** Handed from phase to phase of {@link ColumnComposer}: its marks of the column, the B-spline of zFinal in blocks (NaN
     * without a floor or lake in the support), the share of a limited terrace, and the floor beside channels and lakes in
     * blocks (-inf when none). The two in the middle are set only on shaped ground. */
    int shape;
    double plannedHeight;
    double terraceStrength;
    double bankFloor;
    LakeBasin basin;
    int basinCell;
}
