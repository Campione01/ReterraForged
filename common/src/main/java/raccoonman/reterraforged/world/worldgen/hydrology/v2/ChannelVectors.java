package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * Channel and lake vectors of the stored form with their spatial index; loaded whole by the reader.
 * <p>
 * Streams: vertices {@code start[s] .. start[s + 1] - 1}, upstream to downstream, in block coordinates; water level and
 * centre depth in blocks; width = wetted width in blocks. Levels never rise downstream. A segment is the pair of vertices
 * (q, q + 1) of one stream and is named by q.
 * <p>
 * Index: a grid of {@code INDEX_CELL}-block cells from the lattice origin; cell c lists, in stream and vertex order, every
 * segment whose bounding box grown by its reach overlaps the cell. The reach covers both the bank and water search
 * and the lake strip beyond the wetted half-width.
 * <p>
 * Thinning: the network's dense polylines are stored without the vertices that the chord between their kept neighbours
 * reproduces: position within THIN_POSITION of the chord, level, depth and width within THIN_LEVEL, THIN_DEPTH and THIN_WIDTH
 * of the chord's linear value at the vertex's projection, chords at most THIN_MAX_LENGTH long. The vertex a tributary joins
 * is always kept, so a tributary still ends on a vertex of its receiving stream at that vertex's level. Drawn courses have
 * more vertices and finer steps in level: there the level may be off by COURSE_LEVEL, and position and width share THIN_MARGIN.
 */
public final class ChannelVectors {
    public static final int INDEX_CELL = 32;
    public static final byte END_JOIN = 0;
    public static final byte END_OCEAN = 1;
    public static final byte END_LAKE = 2;
    /** Revision 5c: a relict reach plugged at its downstream end (no receiving water). */
    public static final byte END_CLOSED = 3;
    /** Revision 5c, stream kinds. Relict reaches are streams with one level on all their vertices, listed after the active
     * streams. An OPEN_BRANCH ends on a vertex of its parent at that vertex's level (receiving = parent, end = END_JOIN);
     * the others are closed (receiving -1, END_CLOSED). A WETLAND with depth 0, a PALEOCHANNEL and a DRY_RIVER carry no water. */
    public static final byte KIND_ACTIVE = 0;
    public static final byte KIND_OPEN_BRANCH = 1;
    public static final byte KIND_OXBOW = 2;
    public static final byte KIND_WETLAND = 3;
    public static final byte KIND_PALEOCHANNEL = 4;
    /** A river of its own whose bed is dry: listed after the active streams, without a parent, with levels and an end like theirs. Only in
     * a landmass with a river table. */
    public static final byte KIND_DRY_RIVER = 5;

    public final int streamCount;
    public final int[] start;
    public final float[] x;
    public final float[] z;
    public final float[] water;
    public final float[] depth;
    public final float[] width;
    public final int[] order;
    /** Stream this one joins, -1 at an ocean or lake mouth. */
    public final int[] receiving;
    public final byte[] end;
    /** Revision 5c, per stream, all three null when the form has neither a relict reach nor a dry river: kind (KIND_*), the
     * stream a relict was cut from (-1 for active streams and dry rivers), its age as a share of the planform run (0 for these). */
    public final byte[] kind;
    public final int[] parent;
    public final float[] age;
    /** 5d, per kept vertex. NaN outside entrenched windows; null when there are none. */
    public final float[] shoulder;

    public final int lakeCount;
    /** Lake level in blocks (NaN for lakes that drained during the solve). */
    public final float[] lakeLevel;
    public final int[] lakeNodes;

    public final double indexOriginX;
    public final double indexOriginZ;
    public final int cellsX;
    public final int cellsZ;
    public final int[] cellStart;
    public final int[] cellSegment;

    /** The finished columns of the river deltas, null without one. Only the reader of the finished landmass lays them over its columns. */
    public final DeltaColumns deltas;
    final MouthFans fans;
    final float[] tapers;
    public final GlacierIce glaciers;

    /** Grain, bars, banks and types along the streams, null in a landmass without them. */
    public final RiverTable table;
    /** Geometry of this index, also on the reference pack made before the river rows are attached. */
    final boolean tableIndex;

    // Only build() owns all its arrays from construction through publication. Constructors
    // accepting caller-owned arrays cannot assume that they stay frozen between readers.
    final ReaderCache readerCache;
    static final class ReaderCache {
        volatile ReaderDerived latest;
        FluvialReader.Account account;
        final int[] source;

        ReaderCache() { this(null); }
        ReaderCache(int[] source) { this.source = source; }

        long bytes() { return 32 + (source == null ? 0 : AdaptiveLeaves.arrayBytes(4L * source.length)); }
    }

    /** Solve only. Splitting a river leaves its lattice nodes on the original network stream. Decoded vectors have their own numbering. */
    public int sourceStream(int stream) {
        return stream < 0 || readerCache == null || readerCache.source == null || stream >= readerCache.source.length
            ? stream : readerCache.source[stream];
    }

    ChannelVectors(int[] start, float[] x, float[] z, float[] water, float[] depth, float[] width, int[] order, int[] receiving,
                   byte[] end, float[] lakeLevel, int[] lakeNodes, double originX, double originZ, int cellsX, int cellsZ,
                   int[] cellStart, int[] cellSegment) {
        this(start, x, z, water, depth, width, order, receiving, end, null, null, null, lakeLevel, lakeNodes, originX, originZ, cellsX,
            cellsZ, cellStart, cellSegment);
    }

    ChannelVectors(int[] start, float[] x, float[] z, float[] water, float[] depth, float[] width, int[] order, int[] receiving,
                   byte[] end, byte[] kind, int[] parent, float[] age, float[] lakeLevel, int[] lakeNodes, double originX,
                   double originZ, int cellsX, int cellsZ, int[] cellStart, int[] cellSegment) {
        this(start, x, z, water, depth, width, order, receiving, end, kind, parent, age, lakeLevel, lakeNodes,
            originX, originZ, cellsX, cellsZ, cellStart, cellSegment, null);
    }

    ChannelVectors(int[] start, float[] x, float[] z, float[] water, float[] depth, float[] width, int[] order, int[] receiving,
                   byte[] end, byte[] kind, int[] parent, float[] age, float[] lakeLevel, int[] lakeNodes, double originX,
                   double originZ, int cellsX, int cellsZ, int[] cellStart, int[] cellSegment, float[] shoulder) {
        this(start, x, z, water, depth, width, order, receiving, end, kind, parent, age, lakeLevel, lakeNodes,
            originX, originZ, cellsX, cellsZ, cellStart, cellSegment, shoulder, null, null, null, false, null, null, null);
    }

    private ChannelVectors(int[] start, float[] x, float[] z, float[] water, float[] depth, float[] width, int[] order,
                   int[] receiving, byte[] end, byte[] kind, int[] parent, float[] age, float[] lakeLevel, int[] lakeNodes,
                   double originX, double originZ, int cellsX, int cellsZ, int[] cellStart, int[] cellSegment, float[] shoulder,
                   ReaderCache readerCache, DeltaColumns deltas, RiverTable table, boolean tableIndex, MouthFans fans, float[] tapers,
                   GlacierIce glaciers) {
        this.glaciers = glaciers;
        this.tapers = tapers;
        this.fans = fans;
        this.tableIndex = tableIndex;
        this.readerCache = readerCache;
        this.deltas = deltas;
        this.table = table;
        if (shoulder != null && shoulder.length != x.length) throw new IllegalArgumentException("gorge shoulder shape");
        this.shoulder = shoulder;
        this.kind = kind;
        this.parent = parent;
        this.age = age;
        this.streamCount = order.length;
        this.start = start;
        this.x = x;
        this.z = z;
        this.water = water;
        this.depth = depth;
        this.width = width;
        this.order = order;
        this.receiving = receiving;
        this.end = end;
        this.lakeCount = lakeLevel.length;
        this.lakeLevel = lakeLevel;
        this.lakeNodes = lakeNodes;
        this.indexOriginX = originX;
        this.indexOriginZ = originZ;
        this.cellsX = cellsX;
        this.cellsZ = cellsZ;
        this.cellStart = cellStart;
        this.cellSegment = cellSegment;
    }

    /**
     * Rebuilds vectors from their stored arrays (for example decoded from a file). The arrays are taken as they are, not
     * copied; lengths are checked: start has streamCount + 1 entries from 0 to the vertex count, the five vertex arrays the
     * vertex count, order, receiving and end streamCount, lakeLevel and lakeNodes one per lake, cellStart cellsX * cellsZ + 1
     * entries ending at cellSegment.length, and every cellSegment entry names a segment start (a vertex followed by one of
     * its own stream).
     */
    public static ChannelVectors of(int[] start, float[] x, float[] z, float[] water, float[] depth, float[] width, int[] order,
                                    int[] receiving, byte[] end, float[] lakeLevel, int[] lakeNodes, double indexOriginX,
                                    double indexOriginZ, int cellsX, int cellsZ, int[] cellStart, int[] cellSegment) {
        return of(start, x, z, water, depth, width, order, receiving, end, null, null, null, lakeLevel, lakeNodes, indexOriginX,
            indexOriginZ, cellsX, cellsZ, cellStart, cellSegment);
    }

    /**
     * As above with the relict arrays of revision 5c (all three null, or all three one entry per stream): kinds 0 .. 5, the
     * active streams first; a closed relict may also name a dry river as its parent. A relict has one level on all its vertices; an
     * OPEN_BRANCH has receiving = parent and END_JOIN and ends on a parent vertex at its stored level.
     * Every other relict has receiving -1 and END_CLOSED. Active streams use END_JOIN, END_OCEAN or END_LAKE.
     * A DRY_RIVER has no parent and age 0, its level never rises downstream; it joins an active stream or another dry river, or ends in
     * the sea, in a lake or closed, then with receiving -1.
     */
    public static ChannelVectors of(int[] start, float[] x, float[] z, float[] water, float[] depth, float[] width, int[] order,
                                    int[] receiving, byte[] end, byte[] kind, int[] parent, float[] age, float[] lakeLevel,
                                    int[] lakeNodes, double indexOriginX, double indexOriginZ, int cellsX, int cellsZ,
                                    int[] cellStart, int[] cellSegment) {
        int streams = order.length;
        int vertices = x.length;
        if (start.length != streams + 1 || start[0] != 0 || start[streams] != vertices) throw new IllegalArgumentException("start");
        for (int s = 0; s < streams; s++) if (start[s + 1] < start[s]) throw new IllegalArgumentException("start not ascending");
        if (z.length != vertices || water.length != vertices || depth.length != vertices || width.length != vertices) {
            throw new IllegalArgumentException("vertex arrays");
        }
        if (receiving.length != streams || end.length != streams) throw new IllegalArgumentException("stream arrays");
        if ((kind == null) != (parent == null) || (kind == null) != (age == null)
            || (kind != null && (kind.length != streams || parent.length != streams || age.length != streams))) {
            throw new IllegalArgumentException("relict arrays");
        }
        boolean relicts = false;
        for (int s = 0; s < streams; s++) {
            if (kind == null || kind[s] == KIND_ACTIVE) {
                if (relicts || (parent != null && parent[s] != -1)) throw new IllegalArgumentException("active stream " + s);
                if (end[s] < END_JOIN || end[s] > END_LAKE) throw new IllegalArgumentException("active end " + s);
                continue;
            }
            relicts = true;
            if (kind[s] == KIND_DRY_RIVER) {
                requireDryRiver(s, start, water, receiving, end, kind, parent, age);
                continue;
            }
            int p = parent[s];
            if (kind[s] < KIND_ACTIVE || kind[s] > KIND_PALEOCHANNEL || p < 0 || p >= streams
                || kind[p] != KIND_ACTIVE && (kind[p] != KIND_DRY_RIVER || kind[s] == KIND_OPEN_BRANCH)) {
                throw new IllegalArgumentException("relict " + s);
            }
            boolean open = kind[s] == KIND_OPEN_BRANCH;
            if (receiving[s] != (open ? p : -1) || end[s] != (open ? END_JOIN : END_CLOSED)) {
                throw new IllegalArgumentException("relict end " + s);
            }
            for (int q = start[s] + 1; q < start[s + 1]; q++) {
                if (water[q] != water[start[s]]) throw new IllegalArgumentException("relict level " + s);
            }
            if (open && !endsOnParent(start, x, z, water, s, p)) {
                throw new IllegalArgumentException("open branch endpoint " + s);
            }
        }
        if (lakeNodes.length != lakeLevel.length) throw new IllegalArgumentException("lake arrays");
        if (cellsX < 1 || cellsZ < 1 || cellStart.length != cellsX * cellsZ + 1 || cellStart[0] != 0
            || cellStart[cellsX * cellsZ] != cellSegment.length) {
            throw new IllegalArgumentException("index");
        }
        ChannelVectors v = new ChannelVectors(start, x, z, water, depth, width, order, receiving, end, kind, parent, age, lakeLevel,
            lakeNodes, indexOriginX, indexOriginZ, cellsX, cellsZ, cellStart, cellSegment);
        for (int q : cellSegment) {
            if (q < 0 || q + 1 >= vertices || v.start[v.streamOf(q) + 1] <= q + 1) throw new IllegalArgumentException("segment " + q);
        }
        return v;
    }

    /** The same vectors with these river deltas, null for none. What readers derive from the streams stays shared. */
    public ChannelVectors withDeltas(DeltaColumns columns) {
        return columns == deltas ? this : new ChannelVectors(start, x, z, water, depth, width, order, receiving, end, kind, parent, age,
            lakeLevel, lakeNodes, indexOriginX, indexOriginZ, cellsX, cellsZ, cellStart, cellSegment, shoulder, readerCache, columns, table, tableIndex, fans, tapers, glaciers);
    }

    public ChannelVectors withGlaciers(GlacierIce ice) {
        return ice == glaciers ? this : new ChannelVectors(start, x, z, water, depth, width, order, receiving, end, kind, parent,
            age, lakeLevel, lakeNodes, indexOriginX, indexOriginZ, cellsX, cellsZ, cellStart, cellSegment, shoulder,
            readerCache, deltas, table, tableIndex, fans, tapers, ice);
    }

    /** Packed vector section, immutable like the stream arrays. */
    public int[] mouthFans() { return fans == null ? new int[0] : fans.words; }

    public long mouthFanBytes() { return fans == null ? 0 : fans.bytes(); }

    public ChannelVectors withMouthFans(int[] words) {
        if (words.length == 0 && fans == null) return this;
        return new ChannelVectors(start, x, z, water, depth, width, order, receiving, end, kind, parent, age,
            lakeLevel, lakeNodes, indexOriginX, indexOriginZ, cellsX, cellsZ, cellStart, cellSegment, shoulder,
            readerCache, deltas, table, tableIndex, words.length == 0 ? null : new MouthFans(words, this), tapers, glaciers);
    }

    /** Clear terminal blocks in stream order. Empty when no end retreats. */
    public float[] mouthTapers() { return tapers == null ? new float[0] : tapers; }

    public ChannelVectors withMouthTapers(float[] lengths) {
        if (lengths.length == 0 && tapers == null) return this;
        if (lengths.length != 0) MouthTaper.require(this, lengths);
        return new ChannelVectors(start, x, z, water, depth, width, order, receiving, end, kind, parent, age,
            lakeLevel, lakeNodes, indexOriginX, indexOriginZ, cellsX, cellsZ, cellStart, cellSegment, shoulder,
            readerCache, deltas, table, tableIndex, fans, lengths.length == 0 ? null : lengths, glaciers);
    }

    /** The same vectors with this river table, null for none. It belongs to these streams. Readers derive from it, so they share nothing
     * with those of the vectors before. */
    public ChannelVectors withTable(RiverTable rows) {
        if (rows != null) rows.requireLines(this);
        return withBoundTable(rows);
    }

    // Only for a table just derived from these lines or checked by withTable.
    ChannelVectors withBoundTable(RiverTable rows) {
        return rows == table ? this : new ChannelVectors(start, x, z, water, depth, width, order, receiving, end, kind, parent, age,
            lakeLevel, lakeNodes, indexOriginX, indexOriginZ, cellsX, cellsZ, cellStart, cellSegment, shoulder,
            readerCache == null ? null : new ReaderCache(readerCache.source), deltas, rows, tableIndex || rows != null, fans, tapers, glaciers);
    }

    private static void requireDryRiver(int s, int[] start, float[] water, int[] receiving, byte[] end, byte[] kind, int[] parent,
                                        float[] age) {
        int into = receiving[s];
        boolean joins = end[s] == END_JOIN;
        if (parent[s] != -1 || age[s] != 0.0f || end[s] < END_JOIN || end[s] > END_CLOSED
            || (joins ? into < 0 || into >= kind.length || into == s || kind[into] != KIND_ACTIVE && kind[into] != KIND_DRY_RIVER : into != -1)) {
            throw new IllegalArgumentException("dry river " + s);
        }
        for (int q = start[s] + 1; q < start[s + 1]; q++) {
            if (!(water[q] <= water[q - 1])) throw new IllegalArgumentException("dry river level " + s);
        }
    }

    /** Whether a stream is stored as a {@link #KIND_DRY_RIVER}. */
    public boolean hasDryRivers() {
        if (kind != null) for (byte k : kind) if (k == KIND_DRY_RIVER) return true;
        return false;
    }

    /** Whether the bed of this stream is dry: a dry river, a paleochannel, or a wetland without depth. */
    public boolean isDry(int stream) {
        return kind != null && dry(kind[stream], start[stream + 1] > start[stream] && !(depth[start[stream]] > 0.0f));
    }

    private static boolean dry(byte kind, boolean shallow) {
        return kind == KIND_PALEOCHANNEL || kind == KIND_DRY_RIVER || kind == KIND_WETLAND && shallow;
    }

    private static boolean endsOnParent(int[] start, float[] x, float[] z, float[] water, int s, int parent) {
        if (start[s + 1] - start[s] < 2 || start[parent + 1] - start[parent] < 2) return false;
        int last = start[s + 1] - 1;
        if (!Float.isFinite(x[last]) || !Float.isFinite(z[last]) || !Float.isFinite(water[last])) return false;
        for (int q = start[parent]; q < start[parent + 1]; q++) {
            if (x[q] == x[last] && z[q] == z[last] && water[q] == water[last]) return true;
        }
        return false;
    }

    /** Stream of vertex q (binary search over start). */
    public int streamOf(int q) {
        int lo = 0;
        int hi = streamCount - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (start[mid] <= q) lo = mid;
            else hi = mid - 1;
        }
        return lo;
    }

    /** Bytes of all arrays. */
    public long bytes() {
        return 4L * (start.length + x.length * 5L + order.length * 2L + lakeLevel.length + lakeNodes.length + cellStart.length
            + cellSegment.length) + end.length + (kind == null ? 0L : kind.length * 9L)
            + (shoulder == null ? 0L : 4L * shoulder.length) + (deltas == null ? 0L : deltas.bytes())
            + (table == null ? 0L : table.bytes()) + mouthFanBytes() + (glaciers == null ? 0L : glaciers.bytes())
            + (tapers == null ? 0L : AdaptiveLeaves.arrayBytes(4L * tapers.length));
    }

    // At admission neither an area ratio nor THIN_MAX_LENGTH bounds the resampled
    // vertices or their total cell coverage. Use the representation ceilings until
    // the producer can supply counts. All array lengths below are nonnegative ints.
    static int indexCells(int width, int height, double spacing) {
        if (width <= 0 || height <= 0 || !(spacing > 0) || !Double.isFinite(spacing)) {
            throw new IllegalArgumentException("invalid vector lattice");
        }
        long x = Math.addExact(1L, (long) Math.ceil((width - 1) * spacing / INDEX_CELL));
        long z = Math.addExact(1L, (long) Math.ceil((height - 1) * spacing / INDEX_CELL));
        return Math.toIntExact(Math.multiplyExact(x, z));
    }

    public static long aprioriVectorIndexBytes(int width, int height, double spacing) {
        return actualVectorIndexBytes(indexCells(width, height, spacing), Integer.MAX_VALUE);
    }

    /** Both primitive index columns, including the last prefix entry. */
    public static long actualVectorIndexBytes(int cells, int references) {
        if (cells <= 0 || references < 0) throw new IllegalArgumentException("invalid vector index counts");
        return Math.addExact(AdaptiveLeaves.arrayBytes(4L * Math.addExact(cells, 1)),
            AdaptiveLeaves.arrayBytes(4L * references));
    }

    public static long aprioriVertexBitmapBytes() {
        return actualVertexBitmapBytes(Integer.MAX_VALUE);
    }

    /** Both pinned and keep, before thinning. They are retired by the first upgrade. */
    public static long actualVertexBitmapBytes(int fullVertices) {
        if (fullVertices < 0) throw new IllegalArgumentException("negative dense vertex count");
        return 2 * (32 + AdaptiveLeaves.arrayBytes(8L * Math.ceilDiv(fullVertices, Long.SIZE)));
    }

    public static long aprioriVectorScratchBytes() {
        return actualVectorScratchBytes(Integer.MAX_VALUE, Integer.MAX_VALUE - 1, true);
    }

    /** Additional dense columns live across compaction, including the two bitmaps. */
    public static long actualVectorScratchBytes(int fullVertices, int streams, boolean shoulders) {
        if (streams < 0) throw new IllegalArgumentException("negative stream count");
        long flags = actualVertexBitmapBytes(fullVertices);
        return flags + AdaptiveLeaves.arrayBytes(4L * Math.addExact(streams, 1))
            + (shoulders ? 6L : 5L) * AdaptiveLeaves.arrayBytes(4L * fullVertices);
    }

    public static long aprioriVectorBytes(int width, int height, double spacing) {
        int max = Integer.MAX_VALUE;
        return retainedBytes(max, max - 1, max, true, true, true, aprioriVectorIndexBytes(width, height, spacing));
    }

    /** One frozen vector set including the index and optional cache slot. The cached
     * reader derivative, if any, is charged once by FluvialReader. */
    public static long actualVectorBytes(ChannelVectors vectors) {
        long streams = retainedBytes(vectors.x.length, vectors.streamCount, vectors.lakeCount, vectors.shoulder != null,
            vectors.kind != null, vectors.readerCache != null,
            actualVectorIndexBytes(vectors.cellStart.length - 1, vectors.cellSegment.length));
        if (vectors.readerCache != null) streams += vectors.readerCache.bytes() - 32;
        if (vectors.table != null) streams = Math.addExact(streams, vectors.table.bytes());
        if (vectors.fans != null) streams = Math.addExact(streams, vectors.fans.bytes());
        if (vectors.glaciers != null) streams = Math.addExact(streams, vectors.glaciers.bytes());
        if (vectors.tapers != null) streams = Math.addExact(streams, AdaptiveLeaves.arrayBytes(4L * vectors.tapers.length));
        return vectors.deltas == null ? streams : Math.addExact(streams, vectors.deltas.bytes());
    }

    private static long retainedBytes(int vertices, int streams, int lakes, boolean shoulders, boolean relicts,
                                      boolean cache, long index) {
        // Each product uses at most six columns of a given width and int-sized lengths.
        long stream = AdaptiveLeaves.arrayBytes(4L * streams);
        long end = AdaptiveLeaves.arrayBytes(streams);
        return 192 + (cache ? 32 : 0) + index + (shoulders ? 6L : 5L) * AdaptiveLeaves.arrayBytes(4L * vertices)
            + AdaptiveLeaves.arrayBytes(4L * Math.addExact(streams, 1)) + 2 * stream + end
            + (relicts ? 2 * stream + end : 0) + 2 * AdaptiveLeaves.arrayBytes(4L * lakes);
    }

    /** Largest distance of a dropped vertex from the chord of its kept neighbours, blocks (revision 4: 0.15, was 0.05;
     * depth 0.05, was 0.01; width 0.1, was 0.02). */
    static final double THIN_POSITION = 0.15;
    /** Largest level difference at a dropped vertex, blocks (1/1024: far below the 1/16 block of the stored final elevation). */
    static final double THIN_LEVEL = 1.0 / 1024.0;
    static final double THIN_DEPTH = 0.05;
    static final double THIN_WIDTH = 0.1;
    /** Blocks by which the water of a stored chord can reach beyond that of its dropped vertices. */
    static final double THIN_MARGIN = THIN_POSITION + 0.5 * THIN_WIDTH;
    /** As THIN_LEVEL, for drawn courses. */
    static final double COURSE_LEVEL = 1.0 / 64.0;
    /** Longest kept segment, blocks: long segments would list their bounding box in many index cells they do not reach. */
    static final double THIN_MAX_LENGTH = 64.0;

    static double reach(ReadParameters rp, double w) {
        double halfWidth = Math.max(0.5 * w, rp.minHalfWidth);
        double reach = bankReach(rp, w, halfWidth);
        return rp.lakeStrip > 0.0 ? Math.max(reach, halfWidth + rp.lakeStrip) : reach;
    }

    static double bankReach(ReadParameters rp, double w, double halfWidth) {
        return halfWidth + Math.max(rp.bankBlendWidths * w, rp.minBankBlocks) + rp.waterSearch + 1.0;
    }

    /** Twice the ordinary shore reach, where the overlay stops using the distance. One extra block covers the ring. */
    static final double OLD_SHORE = 2 * new ReadParameters().lakeShoreReach;

    static boolean oldChannel(boolean tableIndex, byte kind) {
        return tableIndex && kind != KIND_ACTIVE && kind != KIND_DRY_RIVER;
    }

    static double oldReach(ReadParameters rp, double width, boolean dry) {
        return RiverSection.halfWidth(width, rp.minHalfWidth) + (dry ? 1 : OLD_SHORE + 1);
    }

    /** Float stations used by both the writer and terminal checks. The latter vary depth as they cut the bed. */
    static void storeActive(double[][] rows, int offset, float[] x, float[] z, float[] water, float[] depth, float[] width) {
        float prev = Float.POSITIVE_INFINITY;
        for (int q = 0; q < rows[0].length; q++) {
            int g = offset + q;
            x[g] = (float) rows[0][q];
            z[g] = (float) rows[1][q];
            // Rounding to float must not make a level rise downstream.
            water[g] = Math.min((float) rows[2][q], prev);
            prev = water[g];
            if (depth != null) depth[g] = (float) (rows[2][q] - rows[3][q]);
            width[g] = (float) rows[4][q];
        }
    }

    static final class VertexBits {
        private final long[] words;
        VertexBits(int vertices) { words = new long[Math.ceilDiv(vertices, Long.SIZE)]; }
        void set(int q) { words[q >>> 6] |= 1L << q; }
        boolean get(int q) { return (words[q >>> 6] & (1L << q)) != 0; }
        long bytes() { return 32 + AdaptiveLeaves.arrayBytes(8L * words.length); }
    }

    static ChannelVectors build(ChannelNetwork net, ErosionState st, ReadParameters rp, double originX, double originZ) {
        int active = net.streams.size();
        int streams = active + net.relicts.size();
        int[] fullStart = new int[streams + 1];
        for (int s = 0; s < active; s++) fullStart[s + 1] = fullStart[s] + net.streams.get(s).x.length;
        for (int s = active; s < streams; s++) fullStart[s + 1] = fullStart[s] + net.relicts.get(s - active).x.length;
        int full = fullStart[streams];
        float[] fx = new float[full];
        float[] fz = new float[full];
        float[] fwater = new float[full];
        float[] fdepth = new float[full];
        float[] fwidth = new float[full];
        float[] fshoulder = null;
        int[] order = new int[streams];
        int[] receiving = new int[streams];
        byte[] end = new byte[streams];
        byte[] kind = streams > active ? new byte[streams] : null;
        int[] parent = streams > active ? new int[streams] : null;
        float[] age = streams > active ? new float[streams] : null;
        if (parent != null) java.util.Arrays.fill(parent, 0, active, -1);
        // Relict reaches (revision 5c): one level on every vertex; an open branch ends on its parent's vertex, at the level
        // that vertex is stored with.
        for (int s = active; s < streams; s++) {
            Planform.Relict rel = net.relicts.get(s - active);
            ChannelNetwork.Stream of = net.streams.get(rel.stream);
            boolean open = rel.kind == Planform.OPEN_BRANCH;
            kind[s] = rel.kind;
            parent[s] = rel.stream;
            age[s] = (float) rel.age;
            order[s] = of.order;
            receiving[s] = open ? rel.stream : -1;
            end[s] = open ? END_JOIN : END_CLOSED;
            float level = (float) rel.level;
            if (open) {
                // The parent's level at the join vertex as the parent stores it (the running minimum of its float levels).
                float prev = Float.POSITIVE_INFINITY;
                for (int q = 0; q <= rel.joinVertex; q++) prev = Math.min((float) of.water[q], prev);
                level = prev;
            }
            int m = rel.x.length;
            for (int q = 0; q < m; q++) {
                int g = fullStart[s] + q;
                boolean join = open && q == m - 1;
                fx[g] = (float) (join ? of.x[rel.joinVertex] : rel.x[q]);
                fz[g] = (float) (join ? of.z[rel.joinVertex] : rel.z[q]);
                fwater[g] = level;
                fdepth[g] = (float) rel.depth[q];
                fwidth[g] = (float) rel.width[q];
            }
        }
        for (int s = 0; s < active; s++) {
            ChannelNetwork.Stream sm = net.streams.get(s);
            if (sm.shoulder != null) {
                if (fshoulder == null) {
                    fshoulder = new float[full];
                    java.util.Arrays.fill(fshoulder, Float.NaN);
                }
                System.arraycopy(sm.shoulder, 0, fshoulder, fullStart[s], sm.shoulder.length);
            }
            ChannelNetwork.Reach last = net.reaches.get(sm.reaches[sm.reaches.length - 1]);
            order[s] = sm.order;
            receiving[s] = sm.receivingStream;
            end[s] = last.oceanMouth ? END_OCEAN : last.lakeMouth ? END_LAKE : END_JOIN;
            storeActive(ChannelNetwork.profile(sm), fullStart[s], fx, fz, fwater, fdepth, fwidth);
        }
        // Vertices a tributary ends on stay (the tributary's last vertex is a copy of one of its receiver's vertices).
        var pinned = new VertexBits(full);
        if (fshoulder != null) {
            for (int q = 0; q < full; q++) if (Float.isFinite(fshoulder[q])) {
                pinned.set(q);
                if (q > 0) pinned.set(q - 1);
                if (q + 1 < full) pinned.set(q + 1);
            }
        }
        if (RiverPieces.MOUTHS.on() && RiverPieces.TYPES.on()) DryRivers.pin(net.streams, fullStart, pinned);
        if (net.params.c4Hydraulics) {
            for (int s = 0; s < active; s++) {
                var stream = net.streams.get(s);
                for (int q = 0, span = 0; q < stream.param.length; q++) {
                    double at = stream.param[q];
                    while (span < stream.phaseLinks.size() && stream.phaseLinks.get(span).end() < at) span++;
                    if (at <= stream.headTaperEnd || at >= stream.terminalRepairStart
                            || q >= stream.mouthVertex || span < stream.phaseLinks.size() && stream.phaseLinks.get(span).start() <= at) {
                        pinned.set(fullStart[s] + q);
                    }
                }
            }
        }
        for (int s = 0; s < streams; s++) {
            int r = receiving[s];
            if (r < 0) continue;
            int lastQ = fullStart[s + 1] - 1;
            if (s < active && net.streams.get(s).forkStation >= 0) {
                int fork = fullStart[r] + net.streams.get(s).forkStation;
                pinned.set(fork);
                int first = fullStart[s];
                // Thinning can turn a gradual arc into two straight reaches meeting at a corner.
                for (int q = first + 1; q < lastQ; q++) pinned.set(q);
                fwater[first] = fwater[fork];
                // The parent's stored running minimum can be lower than the drawn start of the arm.
                for (int q = first + 1; q <= lastQ && fwater[q] > fwater[first]; q++) fwater[q] = fwater[first];
            }
            for (int q = fullStart[r]; q < fullStart[r + 1]; q++) {
                if (fx[q] == fx[lastQ] && fz[q] == fz[lastQ]) pinned.set(q);
            }
        }
        var keep = new VertexBits(full);
        int[] start = new int[streams + 1];
        for (int s = 0; s < streams; s++) {
            int a = fullStart[s];
            int b = fullStart[s + 1] - 1;
            keep.set(a);
            keep.set(b);
            int i = a;
            while (i < b) {
                int k = i + 1;
                while (k < b && !pinned.get(k) && chordFits(fx, fz, fwater, fdepth, fwidth, i, k + 1, net.params.naturalCourses)) k++;
                keep.set(k);
                i = k;
            }
            int kept = 0;
            for (int q = a; q <= b; q++) if (keep.get(q)) kept++;
            start[s + 1] = start[s] + kept;
        }
        int total = start[streams];
        float[] x = new float[total];
        float[] z = new float[total];
        float[] water = new float[total];
        float[] depth = new float[total];
        float[] width = new float[total];
        float[] shoulder = fshoulder == null ? null : new float[total];
        for (int q = 0, g = 0; q < full; q++) {
            if (!keep.get(q)) continue;
            x[g] = fx[q];
            z[g] = fz[q];
            water[g] = fwater[q];
            depth[g] = fdepth[q];
            width[g] = fwidth[q];
            if (shoulder != null) shoulder[g] = fshoulder[q];
            g++;
        }
        float[] lakeLevel = new float[st.lakeCount];
        int[] lakeNodes = new int[st.lakeCount];
        for (int k = 0; k < st.lakeCount; k++) lakeLevel[k] = st.lakeLevel[k];
        for (int i = st.lakeId.next(0); i < st.lattice.size; i = st.lakeId.next(i + 1)) lakeNodes[st.lakeId.get(i)]++;

        boolean table = rp.riverTable || RiverPieces.table();
        Lattice lat = st.lattice;
        int cellsX = (int) Math.ceil((lat.width - 1) * lat.spacing / INDEX_CELL) + 1;
        int cellsZ = (int) Math.ceil((lat.height - 1) * lat.spacing / INDEX_CELL) + 1;
        return index(rp, start, x, z, water, depth, width, order, receiving, end, kind, parent, age, lakeLevel, lakeNodes, originX, originZ,
            cellsX, cellsZ, shoulder, table, null, null);
    }

    static ChannelVectors index(ReadParameters rp, int[] start, float[] x, float[] z, float[] water, float[] depth, float[] width,
                                int[] order, int[] receiving, byte[] end, byte[] kind, int[] parent, float[] age, float[] lakeLevel,
                                int[] lakeNodes, double originX, double originZ, int cellsX, int cellsZ, float[] shoulder,
                                boolean table, int[] source, RiverTable rows) {
        int streams = order.length;
        int[] count = new int[Math.addExact(Math.multiplyExact(cellsX, cellsZ), 1)];
        for (int pass = 0; pass < 2; pass++) {
            int direction = pass == 0 ? 1 : -1;
            int[] seg = pass == 1 ? new int[count[cellsX * cellsZ]] : null;
            for (int s = pass == 0 ? 0 : streams - 1; s >= 0 && s < streams; s += direction) {
                int first = start[s], last = start[s + 1] - 2;
                boolean old = kind != null && oldChannel(table, kind[s]);
                for (int q = pass == 0 ? first : last; q >= first && q <= last; q += direction) {
                    double widest = RiverSection.widest(width, q, table);
                    double r = old ? oldReach(rp, widest, dry(kind[s], !(depth[first] > 0))) : reach(rp, widest);
                    int ax = Math.max(0, (int) Math.floor((Math.min(x[q], x[q + 1]) - r - originX) / INDEX_CELL));
                    int bx = Math.min(cellsX - 1, (int) Math.floor((Math.max(x[q], x[q + 1]) + r - originX) / INDEX_CELL));
                    int az = Math.max(0, (int) Math.floor((Math.min(z[q], z[q + 1]) - r - originZ) / INDEX_CELL));
                    int bz = Math.min(cellsZ - 1, (int) Math.floor((Math.max(z[q], z[q + 1]) + r - originZ) / INDEX_CELL));
                    for (int cz = az; cz <= bz; cz++) {
                        for (int cx = ax; cx <= bx; cx++) {
                            int c = cz * cellsX + cx;
                            if (pass == 0) count[c + 1]++;
                            else seg[--count[c + 1]] = q;
                        }
                    }
                }
            }
            if (pass == 0) {
                for (int c = 0; c < cellsX * cellsZ; c++) count[c + 1] = Math.addExact(count[c + 1], count[c]);
            } else {
                // Each former end now points to its cell's first segment, including empty cells.
                System.arraycopy(count, 1, count, 0, count.length - 1);
                count[count.length - 1] = seg.length;
                return new ChannelVectors(start, x, z, water, depth, width, order, receiving, end, kind, parent, age, lakeLevel,
                    lakeNodes, originX, originZ, cellsX, cellsZ, count, seg, shoulder, new ReaderCache(source), null, rows, table, null, null, null);
            }
        }
        throw new IllegalStateException();
    }

    /** True when the chord from vertex i to vertex j reproduces every vertex between them within the thinning tolerances. */
    private static boolean chordFits(float[] x, float[] z, float[] water, float[] depth, float[] width, int i, int j,
                                     boolean drawn) {
        double ex = x[j] - x[i];
        double ez = z[j] - z[i];
        double len2 = ex * ex + ez * ez;
        if (len2 == 0.0 || len2 > THIN_MAX_LENGTH * THIN_MAX_LENGTH) return false;
        for (int m = i + 1; m < j; m++) {
            double px = x[m] - x[i];
            double pz = z[m] - z[i];
            double t = (px * ex + pz * ez) / len2;
            if (t < 0.0 || t > 1.0) return false;
            double dx = px - t * ex;
            double dz = pz - t * ez;
            double offset2 = dx * dx + dz * dz, wider = Math.abs(width[i] + t * (width[j] - width[i]) - width[m]);
            if (drawn ? Math.sqrt(offset2) + 0.5 * wider > THIN_MARGIN : offset2 > THIN_POSITION * THIN_POSITION || wider > THIN_WIDTH) return false;
            if (Math.abs(water[i] + t * (water[j] - water[i]) - water[m]) > (drawn ? COURSE_LEVEL : THIN_LEVEL)) return false;
            if (Math.abs(depth[i] + t * (depth[j] - depth[i]) - depth[m]) > THIN_DEPTH) return false;
        }
        return true;
    }
}
