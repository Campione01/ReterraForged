package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;

/**
 * The stored form of a result: everything the read layer needs and nothing else. A header, square tiles of lattice rasters
 * (each self-contained for sampling: it carries the apron the cubic B-spline and the water-distance search read) and the
 * channel and lake vectors and optional adaptive facts. Envelope, compression and files belong to the caller.
 * <p>
 * Lattice node (i, j) sits at block (originX + i * spacing, originZ + j * spacing). Tile (tx, tz) owns the nodes
 * i in [tx * TILE, tx * TILE + TILE), j likewise; its arrays have EDGE x EDGE entries, row-major, entry (a, b) holding node
 * (tx * TILE - APRON_LO + a, tz * TILE - APRON_LO + b). Nodes outside the lattice read as zero / no flags.
 * An absent tile means: no owned node in it, correction zero, no water.
 */
public final class StoredForm {
    /** Placement rules of a finished solve, independent of the raster layout version. */
    public static final int WATERFALLS_PRODUCER = 35;
    public static final int ICE_SHORE_PRODUCER = 36;
    public static final int CURRENT_PRODUCER = ICE_SHORE_PRODUCER;

    /** Nodes per tile edge (interior). */
    public static final int TILE = 128;
    /** Apron below and above the interior: the cubic B-spline reads nodes floor(u) - 1 .. floor(u) + 2, the water-distance
     * search one more on each side. */
    public static final int APRON_LO = 2;
    public static final int APRON_HI = 3;
    public static final int EDGE = TILE + APRON_LO + APRON_HI;
    /** Correction raster quantum in blocks (signed 16 bit: +-1024 blocks). */
    public static final double DZ_QUANTUM = 1.0 / 32.0;
    /** Final-elevation raster quantum in blocks (signed 16 bit: +-2048 blocks). */
    public static final double Z_QUANTUM = 1.0 / 16.0;
    /** Version of the stored form and its read rules: 2 since revision 2 (lake outline and shore floor, per-stream bank floors,
     * thinned vectors, read parameters lakeShoreFall and lakeShoreReach); 3 since revision 3 (floor hollows limited, land
     * stays land; read parameters floorHollowDepth and landAboveSea); 4 since revision 4 (a channel's bed follows composed
     * ground below its level; the level is held flat through bend runs, with a lead-in before each; vectors with meanders,
     * varying width and mouths continued into the receiving water, values only; no new read parameter); 5 since revision 5a
     * (the valley-side profile in place of the fixed bank blend, bank floors from the smoothed long profile with an outward
     * slope, the ring floor from the wetted 4-neighbours' own levels, bounded bend runs; eleven read parameters, sideReach to
     * bendInherit). The
     * arrays keep the layout of version 1, and a tile may carry one more: rock, a byte per node (how far a valley side there
     * stands as a cliff), absent where it would be all 0. Revision 5b keeps version 5: a tile may carry two more optional
     * rasters, alluvium and flags2 (absent where all 0, so a form without sediment is a revision-5a form bit for bit, and its
     * reading is 5a's); where they are present the reader adds the deposit rules. An optional float raster carries surviving land deposits with their solver precision. */
    public static final int LEGACY_VERSION = 5;
    /** Delta 8 adds the optional certified adaptive facts. */
    public static final int ADAPTIVE_VERSION = 7;
    /** Delta 9 adds optional committed epoch history to the vectors product. */
    public static final int EPOCH_HISTORY_VERSION = 8;
    /** Delta 10 adds typed landform and point membership facts. */
    public static final int PREVIOUS_VERSION = 9;
    /** Delta 11 adds resolved exact-block column overrides. */
    public static final int VERSION = 10;

    /** Cell flag bits of the stored form (one byte per node). */
    public static final int OWNED = 1;
    public static final int LAKE = 2;
    public static final int FLOODPLAIN = 4;
    public static final int FILLED = 8;
    /** Node on a water-bearing channel (area at least areaChannel). */
    public static final int CHANNEL = 16;
    /** Valley wall: lowered by more than one block, not channel, lake or floor. */
    public static final int WALL = 32;
    /** Ocean (sea-level base node). */
    public static final int OCEAN = 64;
    /** OUTSIDE (given or excluded) and the frozen band around it. */
    public static final int OUTSIDE = 128;

    /** The nodes that shape a block lie at most this many rows or columns from the one nearest to it. */
    private static final int REACH_NODES = 2;

    /**
     * Whether a node is stored as {@link #FLOODPLAIN}. The reader fills the hollows of a floor, and beside the sea those are sea.
     *
     * @param solved the node's {@link NodeFlags}
     * @param ocean the nodes that are stored as {@link #OCEAN}
     */
    public static boolean keepsFloor(int solved, Lattice lattice, IntPredicate ocean, int node) {
        if ((solved & NodeFlags.FLOODPLAIN) == 0) return false;
        int width = lattice.width, x = node % width, z = node / width;
        for (int j = Math.max(0, z - REACH_NODES); j <= Math.min(lattice.height - 1, z + REACH_NODES); j++) {
            for (int i = Math.max(0, x - REACH_NODES); i <= Math.min(width - 1, x + REACH_NODES); i++) {
                if (ocean.test(j * width + i)) return false;
            }
        }
        return true;
    }

    /** Revision 5b, second flag raster: node raised by the sediment pass by at least one block (the reader's floor rule). */
    public static final int DEPOSIT = 4;
    /** Land admitted by an epoch mask or its certified drainage exception. */
    public static final int WRITE_SUPPORT = 16;
    /** Revision 5b, second flag raster: node raised by sediment at all (a land deposit, a lake bed fill or a sea shoal). */
    public static final int RAISED = 64;
    /** Second flag raster, only in a landmass with a river table: finished ground of a back swamp on a node with {@link #FLOODPLAIN}, of a
     * fan on any other. Without a table it says that a committed capture cut the node, and no reader asks. */
    public static final int CORRIDOR = 32;
    /** Revision 5d: the two low bits of flags2 hold the optional terrace class. */
    public static final int TERRACE_MASK = 3;
    public static final int ENTRENCHED = 128;
    // Derived support bit for a nonzero belt adjustment among the 16 nodes.
    static final int SUPPORT_BELT = 8;
    private static final VarHandle WORDS = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder());
    /** Revision 5b: alluvium raster quantum in blocks (unsigned 8 bit: 0 .. 63.75). */
    public static final double ALLUVIUM_QUANTUM = 0.25;

    /** Header: lattice geometry, sea level, quantisation and the read parameters, all needed to sample exactly. */
    public static final class Header {
        public final int version;
        public final double originX;
        public final double originZ;
        public final double spacing;
        public final int width;
        public final int height;
        public final double seaLevel;
        public final int tilesX;
        public final int tilesZ;
        public final ReadParameters read;
        public final TerraceDrainage terraceDrainage;
        /** Aggregate statistics for the finishing pass; corrections live on individual tiles. */
        public final DrainageJoins drainageJoins;

        public Header(double originX, double originZ, double spacing, int width, int height, double seaLevel, ReadParameters read) {
            this(originX, originZ, spacing, width, height, seaLevel, read, null);
        }

        /** Reconstructs the version of a stored artifact, including the frozen legacy form. */
        public Header(int version, double originX, double originZ, double spacing, int width, int height, double seaLevel,
                      ReadParameters read) {
            this(version, originX, originZ, spacing, width, height, seaLevel, read, null, null);
        }

        Header(double originX, double originZ, double spacing, int width, int height, double seaLevel, ReadParameters read,
               TerraceDrainage terraceDrainage) {
            this(originX, originZ, spacing, width, height, seaLevel, read, terraceDrainage, null);
        }

        Header(double originX, double originZ, double spacing, int width, int height, double seaLevel, ReadParameters read,
               TerraceDrainage terraceDrainage, DrainageJoins drainageJoins) {
            this(LEGACY_VERSION, originX, originZ, spacing, width, height, seaLevel, read, terraceDrainage, drainageJoins);
        }

        private Header(int version, double originX, double originZ, double spacing, int width, int height, double seaLevel,
                       ReadParameters read, TerraceDrainage terraceDrainage, DrainageJoins drainageJoins) {
            if (version != VERSION && version != PREVIOUS_VERSION && version != EPOCH_HISTORY_VERSION
                && version != ADAPTIVE_VERSION && version != LEGACY_VERSION) {
                throw new IllegalArgumentException("unsupported stored form " + version);
            }
            this.terraceDrainage = terraceDrainage;
            this.drainageJoins = drainageJoins;
            this.version = version;
            this.originX = originX;
            this.originZ = originZ;
            this.spacing = spacing;
            this.width = width;
            this.height = height;
            this.seaLevel = seaLevel;
            this.tilesX = (width + TILE - 1) / TILE;
            this.tilesZ = (height + TILE - 1) / TILE;
            this.read = read;
        }

        public Header withTerraceDrainage(TerraceDrainage drainage) {
            return drainage == terraceDrainage ? this
                : new Header(version, originX, originZ, spacing, width, height, seaLevel, read, drainage, drainageJoins);
        }

        Header withDrainageJoins(DrainageJoins joins) {
            return joins == drainageJoins ? this
                : new Header(version, originX, originZ, spacing, width, height, seaLevel, read, terraceDrainage, joins);
        }

        private Header withRiverDeltas(boolean mouths) {
            var marked = read.copy();
            marked.riverDeltas = true;
            marked.deltaMouths = mouths;
            return new Header(version, originX, originZ, spacing, width, height, seaLevel, marked, terraceDrainage, drainageJoins);
        }

        private Header withRiverTable() {
            var marked = read.copy();
            marked.riverTable = true;
            marked.riverSurface |= RiverPieces.SURFACE.on();
            marked.valleySides |= RiverPieces.SIDES.on();
            marked.riverPlants |= RiverPieces.PLANTS.on() && marked.riverSurface;
            marked.lakeEnds |= RiverPieces.LAKES.on();
            marked.shortRims |= RiverPieces.SHORT_RIMS.on();
            marked.headHollows |= marked.valleySides && RiverPieces.headHollows();
            marked.looseBanks |= marked.valleySides && RiverPieces.looseBanks();
            marked.variedBars |= RiverPieces.MIDDLE_BARS.on();
            marked.softWaters |= RiverPieces.softWaters();
            marked.bayGrass |= marked.riverPlants && marked.lakeEnds && RiverPieces.BAY_GRASS.on();
            return new Header(version, originX, originZ, spacing, width, height, seaLevel, marked, terraceDrainage, drainageJoins);
        }

        private Header withCurrentVersion() {
            return version == VERSION ? this
                : new Header(VERSION, originX, originZ, spacing, width, height, seaLevel, read, terraceDrainage, drainageJoins);
        }
    }

    /** OR of each 4 x 4 block of a tile raster, indexed by its first node (blocks that would leave the tile hold 0). */
    static byte[] supportOr(byte[] r) {
        return supportOr(r, null);
    }

    // Every cold tile pays for this, so it takes eight nodes at a time.
    private static byte[] supportOr(byte[] r, short[] belt) {
        byte[] out = new byte[EDGE * EDGE];
        if (r != null) System.arraycopy(r, 0, out, 0, out.length);
        if (belt != null) {
            for (int e = 0; e < out.length; e++) if (belt[e] != 0) out[e] |= SUPPORT_BELT;
        }
        // Each node with the next, then the pairs two apart: first along the rows, then down the columns.
        orAhead(out, 1);
        orAhead(out, 2);
        orAhead(out, EDGE);
        orAhead(out, 2 * EDGE);
        for (int e = EDGE - 3; e < out.length; e += EDGE) out[e] = out[e + 1] = out[e + 2] = 0;
        Arrays.fill(out, (EDGE - 3) * EDGE, out.length, (byte) 0);
        return out;
    }

    // Reads only nodes that this step has not written yet.
    private static void orAhead(byte[] nodes, int ahead) {
        int e = 0;
        for (; e + ahead + Long.BYTES <= nodes.length; e += Long.BYTES) {
            WORDS.set(nodes, e, (long) WORDS.get(nodes, e) | (long) WORDS.get(nodes, e + ahead));
        }
        for (; e + ahead < nodes.length; e++) nodes[e] |= nodes[e + ahead];
    }

    /** One tile. dz and flags are always present; zFinal only where the tile or its apron has floor or lake nodes; lake only
     * where it has lake nodes; rock only where it has a node of hard rock under a dry sky. Immutable by convention: the arrays are never written after construction. */
    public static final class Tile {
        public final int tx;
        public final int tz;
        /** Correction dz = final - base, in DZ_QUANTUM units (0 on every node that is not solved). */
        public final short[] dz;
        /** Final elevation (the bed under lakes) in Z_QUANTUM units, or null. */
        public final short[] zFinal;
        public final byte[] flags;
        /** Lake index + 1 (0 = none), or null. */
        public final short[] lake;
        /** Revision 5a (version 5): how far a valley side at the node stands as a cliff, 0 .. 255 (unsigned;
         * {@link Drivers#sideHardness}), or null where the tile and its apron hold only 0. */
        public final byte[] rock;
        /** Revision 5b: alluvium thickness in ALLUVIUM_QUANTUM units (unsigned), or null where the tile and apron hold only 0. */
        public final byte[] alluvium;
        /** Revision 5b: second flag raster (DEPOSIT, RAISED), or null where the tile and apron hold only 0. */
        public final byte[] flags2;
        /** Exact surviving land thickness in blocks, or null when the tile and apron have none. */
        public final float[] landLaid;
        /** Extra quantized ground correction for the restored gorge catchment, or null. */
        public final short[] beltCorrection;
        /** Derived for each 4 x 4 support: the OR of its flags2 and a bit for any nonzero belt adjustment.
         * Null where the tile has neither raster. */
        public final byte[] support2;
        /** Sparse finishing heights for block columns in this tile, or null. */
        public final DrainageTile joins;

        public Tile(int tx, int tz, short[] dz, short[] zFinal, byte[] flags, short[] lake) {
            this(tx, tz, dz, zFinal, flags, lake, null);
        }

        public Tile(int tx, int tz, short[] dz, short[] zFinal, byte[] flags, short[] lake, byte[] rock) {
            this(tx, tz, dz, zFinal, flags, lake, rock, null, null);
        }

        public Tile(int tx, int tz, short[] dz, short[] zFinal, byte[] flags, short[] lake, byte[] rock, byte[] alluvium, byte[] flags2) {
            this(tx, tz, dz, zFinal, flags, lake, rock, alluvium, flags2, null);
        }

        public Tile(int tx, int tz, short[] dz, short[] zFinal, byte[] flags, short[] lake, byte[] rock, byte[] alluvium, byte[] flags2,
                    float[] landLaid) {
            this(tx, tz, dz, zFinal, flags, lake, rock, alluvium, flags2, landLaid, null);
        }

        public Tile(int tx, int tz, short[] dz, short[] zFinal, byte[] flags, short[] lake, byte[] rock, byte[] alluvium, byte[] flags2,
                    float[] landLaid, short[] beltCorrection) {
            if (beltCorrection != null && beltCorrection.length != EDGE * EDGE) throw new IllegalArgumentException("belt correction array");
            this.beltCorrection = beltCorrection;
            if (dz.length != EDGE * EDGE || flags.length != EDGE * EDGE) throw new IllegalArgumentException("tile arrays");
            if (rock != null && rock.length != EDGE * EDGE) throw new IllegalArgumentException("rock array");
            if (alluvium != null && alluvium.length != EDGE * EDGE) throw new IllegalArgumentException("alluvium array");
            if (flags2 != null && flags2.length != EDGE * EDGE) throw new IllegalArgumentException("flags2 array");
            if (landLaid != null && landLaid.length != EDGE * EDGE) throw new IllegalArgumentException("landLaid array");
            this.landLaid = landLaid;
            this.rock = rock;
            this.alluvium = alluvium;
            this.flags2 = flags2;
            this.support2 = flags2 == null && beltCorrection == null ? null : supportOr(flags2, beltCorrection);
            this.tx = tx;
            this.tz = tz;
            this.dz = dz;
            this.zFinal = zFinal;
            this.flags = flags;
            this.lake = lake;
            this.joins = null;
        }

        private Tile(Tile source, DrainageTile joins) {
            this.tx = source.tx;
            this.tz = source.tz;
            this.dz = source.dz;
            this.zFinal = source.zFinal;
            this.flags = source.flags;
            this.lake = source.lake;
            this.rock = source.rock;
            this.alluvium = source.alluvium;
            this.flags2 = source.flags2;
            this.landLaid = source.landLaid;
            this.beltCorrection = source.beltCorrection;
            this.support2 = source.support2;
            this.joins = joins;
        }

        Tile withJoins(DrainageTile value) {
            return new Tile(this, value);
        }

        private Tile(Tile source, Tile like) {
            this.tx = source.tx;
            this.tz = source.tz;
            this.dz = Arrays.equals(source.dz, like.dz) ? like.dz : source.dz;
            this.zFinal = Arrays.equals(source.zFinal, like.zFinal) ? like.zFinal : source.zFinal;
            this.flags = Arrays.equals(source.flags, like.flags) ? like.flags : source.flags;
            this.lake = Arrays.equals(source.lake, like.lake) ? like.lake : source.lake;
            this.rock = Arrays.equals(source.rock, like.rock) ? like.rock : source.rock;
            this.alluvium = Arrays.equals(source.alluvium, like.alluvium) ? like.alluvium : source.alluvium;
            this.flags2 = Arrays.equals(source.flags2, like.flags2) ? like.flags2 : source.flags2;
            this.landLaid = Arrays.equals(source.landLaid, like.landLaid) ? like.landLaid : source.landLaid;
            this.beltCorrection = Arrays.equals(source.beltCorrection, like.beltCorrection) ? like.beltCorrection
                : source.beltCorrection;
            this.support2 = flags2 == like.flags2 && beltCorrection == like.beltCorrection ? like.support2 : source.support2;
            this.joins = source.joins;
        }

        /** This tile, holding the other tile's arrays wherever they are equal. */
        Tile sharing(Tile like) {
            if (like == null || like == this || like.tx != tx || like.tz != tz) return this;
            Tile shared = new Tile(this, like);
            boolean all = shared.dz == like.dz && shared.zFinal == like.zFinal && shared.flags == like.flags
                && shared.lake == like.lake && shared.rock == like.rock && shared.alluvium == like.alluvium
                && shared.flags2 == like.flags2 && shared.landLaid == like.landLaid
                && shared.beltCorrection == like.beltCorrection && joins == like.joins;
            return all ? like : shared;
        }
    }

    public final Header header;
    /** Tiles in row-major tile order; null = absent. */
    public final Tile[] tiles;
    public final ChannelVectors vectors;
    /** Revision 5e: the committed river captures, or null when there are none (then the form is a 5b form bit for bit). */
    public final CaptureTable captures;
    private final AdaptiveFacts adaptiveFacts;

    public StoredForm(Header header, Tile[] tiles, ChannelVectors vectors) {
        this(header, tiles, vectors, null);
    }

    public StoredForm(Header header, Tile[] tiles, ChannelVectors vectors, CaptureTable captures) {
        this(header, tiles, vectors, captures, AdaptiveFacts.EMPTY);
    }

    public StoredForm(Header header, Tile[] tiles, ChannelVectors vectors, CaptureTable captures, AdaptiveFacts adaptiveFacts) {
        this.header = header;
        this.tiles = tiles;
        this.vectors = vectors;
        this.captures = captures;
        this.adaptiveFacts = Objects.requireNonNull(adaptiveFacts, "adaptive facts").forSurface(header.read);
        this.adaptiveFacts.requireCompatible(header, vectors);
        if (header.read.riverDeltas != (vectors.deltas != null)) throw new IllegalArgumentException("river deltas without their columns or their mark");
        if (!header.read.softWaters && (vectors.fans != null || vectors.tapers != null)) {
            throw new IllegalArgumentException("mouth features without soft waters");
        }
        if (header.read.deltaMouths != (vectors.deltas != null && vectors.deltas.mouths() != null)) {
            throw new IllegalArgumentException("mouths of river deltas without their places or their mark");
        }
        if (header.read.riverTable != (vectors.table != null)) throw new IllegalArgumentException("river table without its rows or its mark");
        if (vectors.table == null && vectors.hasDryRivers()) throw new IllegalArgumentException("dry river without a river table");
    }

    public AdaptiveFacts adaptiveFacts() {
        return adaptiveFacts;
    }

    /** Pair a separately decoded facts section with this exact core. Never upgrade the header here. */
    public StoredForm withDecodedFacts(AdaptiveFacts decoded) {
        return new StoredForm(header, tiles, vectors, captures, decoded);
    }

    public EpochHistoryFacts epochHistory() {
        return adaptiveFacts.epochHistory();
    }

    public LandformFacts landformFacts() {
        return adaptiveFacts.landformFacts();
    }

    public BlockFacts blockFacts() {
        return adaptiveFacts.blockFacts();
    }

    /** Marks this form for the current production writer. The decoded terrain and optional facts are shared. */
    public StoredForm withCurrentVersion() {
        var latest = header.withCurrentVersion();
        return latest == header ? this : new StoredForm(latest, tiles, vectors, captures, adaptiveFacts);
    }

    /** Attaches certified facts after terrain, vectors and water joins are committed. */
    public StoredForm withAdaptiveFacts(LakeShoreRefinement shore, List<FineCorridor.Span> fineCorridors) {
        return withAdaptiveFacts(shore, fineCorridors, null);
    }

    public StoredForm withAdaptiveFacts(LakeShoreRefinement shore, List<FineCorridor.Span> fineCorridors,
                                        AdaptiveDrainage.Snapshot snapshot) {
        return withAdaptiveFacts(shore, fineCorridors, snapshot, null);
    }

    StoredForm withAdaptiveFacts(LakeShoreRefinement shore, List<FineCorridor.Span> fineCorridors,
                                 AdaptiveDrainage.Snapshot snapshot, CoverageProbes probes) {
        var facts = AdaptiveFacts.of(shore, fineCorridors, snapshot, probes).withEpochHistory(epochHistory())
            .withLandformFacts(landformFacts()).withBlockFacts(blockFacts());
        var versioned = facts.isEmpty() ? header : header.withCurrentVersion();
        return facts == adaptiveFacts ? this : new StoredForm(versioned, tiles, vectors, captures, facts);
    }

    /** Attaches immutable receipts and geometry after the last committed epoch. */
    public StoredForm withEpochHistory(EpochHistoryFacts history) {
        var facts = adaptiveFacts.withEpochHistory(history);
        if (facts == adaptiveFacts) return this;
        var versioned = history.isEmpty() ? header : header.withCurrentVersion();
        return new StoredForm(versioned, tiles, vectors, captures, facts);
    }

    /** Attaches the compiled detailed landform and point descriptors. */
    public StoredForm withLandformFacts(LandformFacts landforms) {
        var facts = adaptiveFacts.withLandformFacts(landforms);
        if (facts == adaptiveFacts) return this;
        var versioned = landforms.isEmpty() ? header : header.withCurrentVersion();
        return new StoredForm(versioned, tiles, vectors, captures, facts);
    }

    /** Attaches exact overrides with their spans or, for a class-based river surface, their geometry alone. */
    public StoredForm withBlockFacts(BlockFacts blocks) {
        var facts = adaptiveFacts.withBlockFacts(blocks);
        if (facts == adaptiveFacts) return this;
        var versioned = blocks.isEmpty() ? header : header.withCurrentVersion();
        return new StoredForm(versioned, tiles, vectors, captures, facts);
    }

    /** The finished form with its river deltas. {@code tiles} are its own, with the sea below the deltas owned. */
    StoredForm withDeltas(DeltaColumns deltas, Tile[] tiles) {
        return new StoredForm(header.withRiverDeltas(deltas.mouths() != null), tiles, vectors.withDeltas(deltas), captures, adaptiveFacts);
    }

    /** The same form with the table of its rivers, and with the mark in the header that tells every reader. */
    StoredForm withRiverTable(RiverTable table) {
        return withTableVectors(vectors.withTable(table));
    }

    StoredForm withTableVectors(ChannelVectors marked) {
        return new StoredForm(header.withRiverTable(), tiles, marked, captures, adaptiveFacts);
    }

    /**
     * The same form, holding the arrays of an earlier pack of the same lattice wherever a tile's array
     * equals it. Several packs of one solve then keep one copy of what they have in common.
     */
    StoredForm sharing(StoredForm like) {
        if (like == null || like == this || like.tiles.length != tiles.length) return this;
        Tile[] next = tiles.clone();
        for (int i = 0; i < next.length; i++) {
            if (next[i] != null) next[i] = next[i].sharing(like.tiles[i]);
        }
        return new StoredForm(header, next, vectors, captures, adaptiveFacts);
    }

    /**
     * Revision 5e: one row per committed capture, in commit order. Nodes are lattice indices (z * width + x of the header's
     * lattice); step is 1-based (the step after whose end the capture was committed); areaMoved in blocks^2; passVictim and
     * passAggressor are the two nodes of the cut pass (victim side, aggressor side); oldOutlet and newOutlet the outlets the
     * capture point drained to before and after. In a landmass without a river table the cut nodes carry flags2 CORRIDOR. Immutable by
     * convention.
     */
    public static final class CaptureTable {
        public final int[] step;
        public final int[] capturePoint;
        public final int[] aggressorHead;
        public final int[] passVictim;
        public final int[] passAggressor;
        public final float[] areaMoved;
        public final int[] oldOutlet;
        public final int[] newOutlet;

        CaptureTable(int n) {
            step = new int[n];
            capturePoint = new int[n];
            aggressorHead = new int[n];
            passVictim = new int[n];
            passAggressor = new int[n];
            areaMoved = new float[n];
            oldOutlet = new int[n];
            newOutlet = new int[n];
        }

        public int size() {
            return step.length;
        }

        /**
         * Builds a capture table from decoded columns, copying the input arrays.
         * All columns must contain the same positive number of rows. Steps are 1-based and in
         * commit order, areas are finite and positive, and node indices are in [0, latticeNodes).
         *
         * @throws IllegalArgumentException if a column has invalid dimensions or values
         */
        public static CaptureTable fromColumns(int latticeNodes, int[] step, int[] capturePoint, int[] aggressorHead,
            int[] passVictim, int[] passAggressor, float[] areaMoved, int[] oldOutlet, int[] newOutlet) {
            int size = step.length;
            if (size == 0 || areaMoved.length != size) {
                throw new IllegalArgumentException("Capture columns must have the same nonzero length");
            }
            for (int i = 0; i < size; i++) {
                if (step[i] < 1 || (i > 0 && step[i] < step[i - 1])) {
                    throw new IllegalArgumentException("Invalid capture step at row " + i);
                }
                if (!Float.isFinite(areaMoved[i]) || areaMoved[i] <= 0f) {
                    throw new IllegalArgumentException("Invalid capture area at row " + i);
                }
            }
            for (int[] column : new int[][] { capturePoint, aggressorHead, passVictim, passAggressor, oldOutlet, newOutlet }) {
                if (column.length != size) {
                    throw new IllegalArgumentException("Capture columns must have the same nonzero length");
                }
                for (int node : column) {
                    if (node < 0 || node >= latticeNodes) {
                        throw new IllegalArgumentException("Capture node outside the raster lattice: " + node);
                    }
                }
            }

            CaptureTable table = new CaptureTable(size);
            System.arraycopy(step, 0, table.step, 0, size);
            System.arraycopy(capturePoint, 0, table.capturePoint, 0, size);
            System.arraycopy(aggressorHead, 0, table.aggressorHead, 0, size);
            System.arraycopy(passVictim, 0, table.passVictim, 0, size);
            System.arraycopy(passAggressor, 0, table.passAggressor, 0, size);
            System.arraycopy(areaMoved, 0, table.areaMoved, 0, size);
            System.arraycopy(oldOutlet, 0, table.oldOutlet, 0, size);
            System.arraycopy(newOutlet, 0, table.newOutlet, 0, size);
            return table;
        }

        /** The table of a solve's committed captures, or null when there are none. */
        static CaptureTable of(RiverCapture.Report r) {
            if (r == null || r.events.isEmpty()) return null;
            CaptureTable t = new CaptureTable(r.events.size());
            for (int k = 0; k < t.size(); k++) {
                RiverCapture.Event e = r.events.get(k);
                t.step[k] = e.step + 1;
                t.capturePoint[k] = e.capturePoint;
                t.aggressorHead[k] = e.head;
                t.passVictim[k] = e.passVictim;
                t.passAggressor[k] = e.passAggressor;
                t.areaMoved[k] = (float) e.areaMoved;
                t.oldOutlet[k] = e.oldOutlet;
                t.newOutlet[k] = e.newOutlet;
            }
            return t;
        }
    }

    /** Tile source over this stored form in memory. */
    public TileSource source() {
        Tile[] t = tiles;
        int tx = header.tilesX;
        int tz = header.tilesZ;
        return (x, z) -> x < 0 || z < 0 || x >= tx || z >= tz ? null : t[z * tx + x];
    }

    public int presentTiles() {
        int c = 0;
        for (Tile t : tiles) if (t != null) c++;
        return c;
    }

    /** Bytes of the raster arrays of the present tiles, uncompressed. */
    public long rasterBytes() {
        long b = 0;
        for (Tile t : tiles) {
            if (t == null) continue;
            b += 2L * t.dz.length + t.flags.length;
            if (t.zFinal != null) b += 2L * t.zFinal.length;
            if (t.lake != null) b += 2L * t.lake.length;
            if (t.rock != null) b += t.rock.length;
            if (t.alluvium != null) b += t.alluvium.length;
            if (t.flags2 != null) b += t.flags2.length;
            if (t.landLaid != null) b += Float.BYTES * (long) t.landLaid.length;
            if (t.beltCorrection != null) b += 2L * t.beltCorrection.length;
        }
        return b;
    }

    static short quantize(double value, double quantum) {
        long q = Math.round(value / quantum);
        if (q > Short.MAX_VALUE || q < Short.MIN_VALUE) throw new IllegalStateException("value " + value + " exceeds the 16-bit range");
        return (short) q;
    }

    /**
     * Builds the tiles from full lattice rasters: correction dz (blocks), final elevation (blocks), flags, lake index + 1 and
     * rock (0 .. 255). A tile is present when one of its interior nodes is owned.
     */
    static Tile[] buildTiles(Header h, float[] dz, float[] zFinal, byte[] flags, short[] lake, byte[] rock) {
        return buildTiles(h, dz, zFinal, flags, lake, rock, null, null);
    }

    /** As above with revision 5b's alluvium (ALLUVIUM_QUANTUM units, unsigned) and second flags; both may be null. */
    static Tile[] buildTiles(Header h, float[] dz, float[] zFinal, byte[] flags, short[] lake, byte[] rock, byte[] alluvium, byte[] flags2) {
        return buildTiles(h, dz, zFinal, flags, lake, rock, alluvium, flags2, null);
    }

    /** As above, with the surviving land deposits from the solver. */
    static Tile[] buildTiles(Header h, float[] dz, float[] zFinal, byte[] flags, short[] lake, byte[] rock, byte[] alluvium, byte[] flags2,
                             SparseColumn deposited) {
        return buildTiles(h, dz, zFinal, flags, lake, rock, alluvium, flags2, deposited, null);
    }

    static Tile[] buildTiles(Header h, float[] dz, float[] zFinal, byte[] flags, short[] lake, byte[] rock, byte[] alluvium, byte[] flags2,
                             SparseColumn deposited, float[] beltDatum) {
        var tiles = new Tile[h.tilesX * h.tilesZ];
        IntUnaryOperator alluviumAt = alluvium == null ? null : n -> alluvium[n];
        for (int t = 0; t < tiles.length; t++) {
            tiles[t] = tile(h, t, dz, zFinal, flags, n -> lake[n], n -> rock[n], alluviumAt, flags2, deposited, beltDatum);
        }
        return tiles;
    }

    /**
     * The same tiles on the workers of these rows, with the value of a node for lake, rock and alluvium instead of a column. Workers ask
     * for it side by side. A value out of range is refused like in the overload above, for the first tile.
     */
    static Tile[] buildTiles(Header h, float[] dz, float[] zFinal, byte[] flags, IntUnaryOperator lake, IntUnaryOperator rock,
                             IntUnaryOperator alluvium, byte[] flags2, SparseColumn deposited, float[] beltDatum, RowParallel rows) {
        var tiles = new Tile[h.tilesX * h.tilesZ];
        var refused = new RuntimeException[tiles.length];
        rows.forTasks(tiles.length, t -> {
            try {
                tiles[t] = tile(h, t, dz, zFinal, flags, lake, rock, alluvium, flags2, deposited, beltDatum);
            } catch (RuntimeException failure) {
                refused[t] = failure;
            }
        });
        for (var failure : refused) if (failure != null) throw failure;
        return tiles;
    }

    /** Null when no interior node of the tile is owned. */
    private static Tile tile(Header h, int index, float[] dz, float[] zFinal, byte[] flags, IntUnaryOperator lake, IntUnaryOperator rock,
                             IntUnaryOperator alluvium, byte[] flags2, SparseColumn deposited, float[] beltDatum) {
        int w = h.width, hh = h.height;
        int tx = index % h.tilesX, tz = index / h.tilesX;
        boolean owned = false;
        for (int j = tz * TILE; j < Math.min(hh, tz * TILE + TILE) && !owned; j++) {
            for (int i = tx * TILE; i < Math.min(w, tx * TILE + TILE); i++) {
                if ((flags[j * w + i] & OWNED) != 0) {
                    owned = true;
                    break;
                }
            }
        }
        if (!owned) return null;
        short[] tdz = new short[EDGE * EDGE];
        byte[] tf = new byte[EDGE * EDGE];
        short[] tzf = new short[EDGE * EDGE];
        short[] tl = new short[EDGE * EDGE];
        byte[] tr = new byte[EDGE * EDGE];
        byte[] ta = alluvium == null ? null : new byte[EDGE * EDGE];
        byte[] t2 = flags2 == null ? null : new byte[EDGE * EDGE];
        float[] laid = null;
        short[] belt = null;
        boolean anyFloor = false;
        boolean anyLake = false;
        boolean anyRock = false;
        boolean anyAlluvium = false;
        boolean anyFlags2 = false;
        for (int b = 0; b < EDGE; b++) {
            int j = tz * TILE - APRON_LO + b;
            if (j < 0 || j >= hh) continue;
            for (int a = 0; a < EDGE; a++) {
                int i = tx * TILE - APRON_LO + a;
                if (i < 0 || i >= w) continue;
                int n = j * w + i;
                int e = b * EDGE + a;
                tdz[e] = quantize(dz[n], DZ_QUANTUM);
                if (beltDatum != null && (flags2[n] & ENTRENCHED) != 0) {
                    int extra = quantize(zFinal[n] - beltDatum[n], DZ_QUANTUM) - tdz[e];
                    if (extra > Short.MAX_VALUE || extra < Short.MIN_VALUE) throw new IllegalStateException("belt correction out of range");
                    if (extra != 0) {
                        if (belt == null) belt = new short[EDGE * EDGE];
                        belt[e] = (short) extra;
                    }
                }
                tf[e] = flags[n];
                tzf[e] = quantize(zFinal[n], Z_QUANTUM);
                tl[e] = (short) lake.applyAsInt(n);
                tr[e] = (byte) rock.applyAsInt(n);
                if (tr[e] != 0) anyRock = true;
                if (ta != null) {
                    ta[e] = (byte) alluvium.applyAsInt(n);
                    if (ta[e] != 0) anyAlluvium = true;
                }
                if (t2 != null && flags2[n] != 0) {
                    t2[e] = flags2[n];
                    anyFlags2 = true;
                    if ((flags2[n] & (DEPOSIT | TERRACE_MASK | ENTRENCHED)) != 0) anyFloor = true;
                }
                if (deposited != null && (tf[e] & (OCEAN | LAKE | OUTSIDE)) == 0 && deposited.get(n) > 0f) {
                    if (laid == null) laid = new float[EDGE * EDGE];
                    laid[e] = deposited.get(n);
                }
                if ((flags[n] & (FLOODPLAIN | FILLED | LAKE)) != 0) anyFloor = true;
                if ((flags[n] & LAKE) != 0) anyLake = true;
            }
        }
        return new Tile(tx, tz, tdz, anyFloor ? tzf : null, tf, anyLake ? tl : null, anyRock ? tr : null,
            anyAlluvium ? ta : null, anyFlags2 ? t2 : null, laid, belt);
    }
}
