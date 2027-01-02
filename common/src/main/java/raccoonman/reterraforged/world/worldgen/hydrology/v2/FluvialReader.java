package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;
import java.util.Map;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnComposer.ShoreRead;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StreamBends.Outlet;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

/**
 * The read layer: one block sample from the stored form. Safe for any number of threads
 * (all scratch lives in the caller's {@link BlockSample}); exact operations only, so a stored form gives the same bytes on
 * every machine.
 * <p>
 * Dry ground is relative to the base height the caller passes: {@code h = base + B(dz)}, on floodplain and filled-basin
 * floors damped toward {@code B(zFinal)}, beside channels blended toward the bank top. Wetted cells are absolute; whether a
 * cell is wetted, its class and its level depend only on the stored form and the coordinates, and so does its bed, except
 * that since revision 4 a channel's bed follows the composed ground (from the caller's base) where that lies below the level
 * (a mouth over a deeper sea or lake floor): callers must pass the same base for a channel cell wherever they sample it (the
 * mod marks channel cells and its height-changing filters skip them). A cell is CHANNEL when it lies within the wetted
 * half-width of the nearest
 * channel segment (nearest relative to that half-width), at the segment's level at the cell's projection (within a bend run,
 * the level at the run's downstream end; revision 4), with a bed
 * {@code level - depth profile}, or the composed ground where that is lower and below the level (revision 4); a cell is LAKE where the bilinear interpolation over its lattice cell of
 * {@code zFinal - level} is negative (corners of the lake as they are, filled-basin corners lowered by half a block, other
 * corners at least 0: the outline is the lattice surface's level crossing and never passes a node that is not the lake's or
 * a filled flat at its level), with the bed
 * {@code min(B(zFinal), level - edgeDepth)}. Dry land next to water is raised, where it is lower, to an absolute floor: per
 * stream, the bank floor {@code level + freeboard * (1 - s)} of that stream's nearest segment (s = position across its bank
 * zone), and within 1.5 blocks of a wetted edge the floor of every segment at its level one block upstream; on a lake shore
 * the level where a 4-neighbour is wetted lake, falling by lakeShoreFall per block of distance to the nearest wetted lake
 * cell beyond that. So no dry 4-neighbour of a wetted cell lies below its water surface.
 * <p>
 * Revision 5a (sideReach above 0; with sideReach 0 and bendInherit -1 the paragraph above holds word for word). Beside
 * channels the fixed blend and those bank floors give way to a valley side and new bank floors. A dry block with a
 * channel-wetted 4-neighbour (the ring) takes as its level the higher of those neighbours' own water and the smoothed level
 * of that reach; its floor is that level plus the freeboard, and no other floor or bound reaches it. Every other dry block
 * refers, per stream, to the stream's level sampled once per block of arc and averaged over levelWindow x max(e, 1.5)
 * blocks of arc each side of its projection, e its distance from the wetted edge of the stream's nearest segment. Each
 * segment within its cap (sideReach + its bank zone from its wetted edge) gives a side: the line reference level +
 * freeboard + rise(far), rise starting at sideBankSlope and steepening over sideRadius to sideWallSlope, far the distance
 * from the outer edge of a bench sideBenchWidths x (width - sideBenchFrom) wide beside channels wider than sideBenchFrom
 * (over the bench ground above the bank top is lowered to it); within the reach ground above the line keeps the share
 * far / reach of its height above it, ground below it is left. The reach is the ground's height above the bank top /
 * sideClimb, at least sideReach and at most sideReach + the bank zone - the bench. A stream's sides stand on its bank top at
 * its nearest segment; a segment wider than that one counts only where the widest of the stream's segments within their
 * cap has a bench or a cap (bank zone - bench) longer than the nearest's by more than WIDER_STEP blocks, and then on the
 * higher of that bank top and its own. A block takes the lowest of the sides around it. Where the stored rock values say
 * cliff (hard rock under a dry sky in flat country), the side is, in that proportion, a talus apron of sideApron blocks
 * at the line and the ground as it is behind it. The bank floor of a stream,
 * from its nearest segment within sideReach of the bench, is its reference level + freeboard falling to the level across
 * the bank zone and by leveeSlope per block beyond it; where it would raise a block it stands at most freeboard +
 * leveeSlope per block of distance above the channel water within the reach: above another stream's water only where the
 * block lies between the two channels (there at least the even grade from bank to bank), above its own water across the
 * block, and above its own water along its channel, but inside the bank zone never below its level at the block's
 * projection. Channel levels: a bend run lies below the stored level at its downstream end by at most the next run's own
 * drop + bendInherit (and no more than the next run lies below the stored level at its start), and a lead-in lies no
 * further below the stored level than its run does at its start. Read parameters that would make a sample NaN are refused.
 */
public final class FluvialReader implements AutoCloseable {
    /** Block offsets within 16 blocks, sorted by distance, then z, then x: the first four are the 4-neighbours. */
    static final int[] OFFSET_X;
    static final int[] OFFSET_Z;
    static final double[] OFFSET_D;

    static {
        int r = 16;
        java.util.List<int[]> list = new java.util.ArrayList<>();
        for (int dz = -r; dz <= r; dz++) {
            for (int dx = -r; dx <= r; dx++) {
                int d2 = dx * dx + dz * dz;
                if (d2 > 0 && d2 <= r * r) list.add(new int[] { d2, dz, dx });
            }
        }
        list.sort((a, b) -> a[0] != b[0] ? Integer.compare(a[0], b[0]) : a[1] != b[1] ? Integer.compare(a[1], b[1])
            : Integer.compare(a[2], b[2]));
        OFFSET_X = new int[list.size()];
        OFFSET_Z = new int[list.size()];
        OFFSET_D = new double[list.size()];
        for (int k = 0; k < list.size(); k++) {
            OFFSET_X[k] = list.get(k)[2];
            OFFSET_Z[k] = list.get(k)[1];
            OFFSET_D[k] = Math.sqrt(list.get(k)[0]);
        }
    }

    /** Stands for this reader alone. A scratch can keep it without keeping the reader of a closed world alive. */
    final Object identity = new Object();
    final StoredForm.Header h;
    final TileSource tiles;
    final ChannelVectors v;
    final ReadParameters rp;
    final double invSpacing;
    final boolean sections;
    /** The bank and bend calculations use the same vertex arcs. */
    private final BendRuns runs;
    // A tile-backed reader may memoize one decision per potential lake head.
    // Neither these decisions nor either profile depends on tile visitation order.
    final Outlet[] pending;
    final ShorePatch[] shorePatches;
    final double[] arcAt;
    /** Blocks beyond the half-width a bend zone covers (decision by relative distance, a diagonal step), revision 4 round 3. */
    static final double BEND_MARGIN = 3.0;
    /** Largest tan(theta / 2) of a bend zone (theta about 152 degrees). */
    static final double BEND_TAN_CAP = 4.0;
    /** Ordinary bend approach grade. Between two pinned runs a steep stored reach can require a steeper grade. */
    static final double BEND_LEAD_SLOPE = 2.0;
    /** Revision 5a: a segment can wet a 4-neighbour of a block only when the block lies within its larger end half-width
     * plus this (one block, the distance to a segment being 1-Lipschitz, and a rounding margin). */
    static final double RING_REACH = 1.0 + 1.0e-6;
    /** Revision 5a: the least distance from the wetted edge, blocks, a dry block's level window is taken for. */
    static final double RING_WINDOW = 1.5;
    /** Revision 5a: per vertex its stream; per stream the first entry of its level sums and their cell length; the sums. */
    final int[] streamAt;
    private final int[] sampleStart;
    final double[] sampleStep;
    private final double[] levelSum;
    /** Revision 5a: per segment (by its first vertex) a level no reference level of a block projecting onto it lies below:
     * the level of the cell at the downstream end of the longest window (levels never rise downstream). */
    final double[] sideLow;
    /** Amendment 3: how much longer, blocks, a wider segment's bench or cap must be for the side to read it. */
    static final double WIDER_STEP = 2.0;
    /** Amendment 3: per segment (by its first vertex) the distance from its line within which a block can have a 4-neighbour
     * the segment wets: its larger end half-width + RING_REACH. */
    final double[] ringBand;
    /** Derived from the channel index. A cell can use gorge geometry only with an indexed gorge segment. */
    final boolean[] gorgeCells;
    /** Revision 5c: per vertex the kind of its stream (ChannelVectors.KIND_*), null when the vectors hold active streams alone;
     * per vertex whether its stream is dry ({@link ChannelVectors#isDry}), null when none is. */
    final byte[] kindAt;
    final boolean[] dryAt;
    /** Revision 5c: per vertex the bend of its stream there, -1 .. 1 (curvature x width / BEND_FULL, positive where the line
     * turns toward the side on which {@code ex * dz - ez * dx} is positive), smoothed over two widths of line either way;
     * null when bendAsymmetry is 0. */
    final double[] bendAt;
    /** Curvature x width from which a bend counts in full (a radius of four widths). */
    static final double BEND_FULL = 0.25;
    /** Share by which the side's line is flattened on the inner bank of a full bend. */
    static final double BEND_SLIP = 0.6;
    /** The lake strip (lakeStrip above 0): channel water more than this far below a lake's level dries the lake cells beside it. */
    static final double LAKE_STRIP_DROP = 1.0;

    // A reader's tiles, adaptive facts and membership index never enter this cache.
    private final ReaderDerived derived;
    // Built by the first aquatic feature, never by opening a landmass or rendering a tile.
    private volatile long[] iceLakes;

    // asMap omits optional signed zeroes. Freeze every field for exact comparison.
    private static double[] parameters(ReadParameters r) {
        return new double[]{r.freeboard, r.bankBlendWidths, r.minBankBlocks, r.minHalfWidth, r.edgeDepth,
            r.floorDetailKeep, r.floorHollowDepth, r.landAboveSea, r.lakeMinWeight, r.lakeShoreFall, r.lakeShoreReach,
            r.waterSearch, r.sideReach, r.sideBankSlope, r.sideWallSlope, r.sideRadius, r.sideBenchFrom, r.sideBenchWidths,
            r.sideClimb, r.sideApron, r.leveeSlope, r.levelWindow, r.bendInherit, r.bendAsymmetry, r.lakeStrip,
            r.sameLakeInletBed ? 1 : 0, r.localBankFreeboard ? 1 : 0, floorRules(r),
            terrainRules(r), r.riserWidth, r.cliffBands, r.layerThickness, r.cliffSlope, r.talusSlope};
    }

    private static int floorRules(ReadParameters r) {
        return (r.c4Hydraulics ? 1 : 0) + (r.gradedFills ? 2 : 0);
    }

    // Bits 16..49 hold the bank selector, including Integer.MAX_VALUE vertices. A double stores bits 0..52 exactly.
    private static long terrainRules(ReadParameters r) {
        return (r.confinedTerrainWrites ? 1 : 0) + (r.heldBetweenRivers ? 2 : 0) + (r.riverTable ? 4 : 0)
            + (r.lakeEnds ? 8 : 0) + (r.floorShore ? 16 : 0) + (r.riverSurface ? 32 : 0)
            + (r.valleySides ? 64 : 0) + (r.riverPlants ? 128 : 0) + (r.poolLips ? 256 : 0)
            + (r.bayGrass ? 512 : 0) + (r.shortRims ? 1024 : 0) + (r.headHollows ? 2048 : 0)
            + (r.riffleFronts ? 4096 : 0) + (r.looseBanks ? 8192 : 0) + (r.variedBars ? 16384 : 0)
            + (r.softWaters ? 32768 : 0) + (r.bankKey() << 16)
            + (r.waterfalls ? 1L << 50 : 0) + (r.tallFalls ? 1L << 51 : 0) + (r.glaciers ? 1L << 52 : 0);
    }

    ReaderDerived derived() { return derived; }

    // Deferred readers own their tags. Finish only this stream, without
    // opening unrelated head tiles or publishing a half-built flight.
    byte[] fronts(int stream) {
        byte[] tags = derived.fronts();
        if (pending != null && rp.softWaters && tags != null) {
            Outlet head = pending[stream];
            if (head != null && !head.frontsReady) finishFronts(stream, head, tags);
        }
        return tags;
    }

    private void finishFronts(int stream, Outlet head, byte[] tags) {
        synchronized (head) {
            if (head.frontsReady) return;
            isOutlet(stream, head); // A failed tile read must leave all the original tags intact.
            RiffleFront.mark(this, stream, tags);
            ReaderDerived.markStream(this, stream, tags, null);
            head.frontsReady = true;
        }
    }

    public long derivedBytes() {
        return derived.bytes() + (shorePatches == null ? 0 : ShorePatch.bytes(shorePatches.length))
            + (pending == null ? 0 : pendingBytes()) + iceLakeBytes(v);
    }

    private static long iceLakeBytes(ChannelVectors v) {
        return v.glaciers == null || v.lakeCount == 0 ? 0 : AdaptiveLeaves.arrayBytes(8L * Math.ceilDiv(v.lakeCount, 64));
    }

    /** Readers share the derived columns as a unit. A lane can still own its own shore or outlet tables. */
    public void accountDerived(Map<Object, Long> arrays) {
        arrays.put(derived, derived.bytes());
        if (iceLakeBytes(v) != 0) arrays.put(identity, iceLakeBytes(v));
        if (shorePatches != null) arrays.put(shorePatches, ShorePatch.bytes(shorePatches.length));
        if (pending != null) arrays.put(pending, pendingBytes());
    }

    private long pendingBytes() {
        long bytes = AdaptiveLeaves.arrayBytes(8L * pending.length);
        for (Outlet head : pending) if (head != null) bytes += Outlet.bytes(head.sum == null ? 0 : head.sum.length);
        return bytes;
    }

    /** The index is optional and owned by this reader, even when the vector derivatives are shared. */
    public long membershipBytes() {
        var index = membershipIndex;
        return index == null ? 0 : index.bytes();
    }

    /** Reader shell and its indexes. The source, vector arrays and adaptive facts have separate owners. */
    public long bytes() { return 192L + derivedBytes() + membershipBytes(); }

    public boolean sharesDerivedWith(FluvialReader other) { return derived == other.derived; }

    private static final String READER = "reader", POINT = "point-index";
    private static final long SHELL = 192, GRANT = 48, ACCOUNT = 48;
    private interface Ownership {}
    private enum Retired implements Ownership { INSTANCE }
    private Ownership grant;

    // A grant follows a single ReaderDerived identity. The reader cache holds one reference of its own.
    // Replacing the cache never changes the grant of an already open reader.
    private static final class Grant implements Ownership {
        final Lease owner;
        final long bytes;
        int holders = 1;

        Grant(Lease owner, long bytes) {
            this.owner = owner;
            this.bytes = bytes;
        }

        void release() {
            if (--holders == 0) owner.retire(READER, bytes);
        }
    }

    /** The producer owns the cache until handoff or retry. Only this cache's monitor protects its grants. */
    public static final class Account implements AutoCloseable {
        private final ChannelVectors.ReaderCache cache;
        private final Lease owner;
        private final boolean pinned;
        private Grant latest;

        private Account(ChannelVectors.ReaderCache cache, Lease owner, boolean pinned) {
            this.cache = cache;
            this.owner = owner;
            this.pinned = pinned;
        }

        @Override public void close() {
            synchronized (cache) {
                if (cache.account != this) return;
                cache.latest = null;
                cache.account = null;
                if (latest != null) latest.release();
                latest = null;
                owner.retire(READER, ACCOUNT);
            }
        }
    }

    /** Adopt any derivative already built during solving. Returns null for external vectors or an unmetered caller. */
    public static Account pin(ChannelVectors vectors, Lease owner) {
        var cache = vectors.readerCache;
        if (cache == null || owner == Lease.none()) return null;
        synchronized (cache) {
            return attach(cache, owner, true);
        }
    }

    private static Account attach(ChannelVectors.ReaderCache cache, Lease owner, boolean pinned) {
        if (cache.account != null) throw new IllegalStateException("Reader cache already has an owner");
        long bytes = cache.latest == null ? 0 : GRANT + cache.latest.bytes();
        owner.reserveRequired(READER, ACCOUNT + bytes);
        Account account;
        try {
            account = new Account(cache, owner, pinned);
            if (bytes != 0) account.latest = new Grant(owner, bytes);
        } catch (RuntimeException | Error failure) {
            settle(owner, READER, ACCOUNT + bytes, 0);
            throw failure;
        }
        owner.allocated(READER, ACCOUNT + bytes);
        cache.account = account;
        return account;
    }

    /** The frozen publication settings are shared by the placement, composition and profile readers.
     * The material reader runs after composition. Its point index has a separate projection. */
    public static long publicationReaderBytes(StoredForm form) {
        var vectors = form.vectors;
        var cache = vectors.readerCache;
        if (cache == null) return 3 * (GRANT + actualReaderBytes(vectors, form.header.read, true, false));
        var shared = cache.latest;
        long previous = shared == null ? 0 : GRANT + shared.bytes();
        if (shared != null && lookup(form.header, form.source(), vectors) == shared) return ACCOUNT + previous + 3 * SHELL;
        return ACCOUNT + previous + GRANT + actualReaderBytes(vectors, form.header.read, true, false) + 2 * SHELL;
    }

    /** Open one reader for a bounded phase. Close only after the phase's sampling workers have drained. */
    public static FluvialReader open(StoredForm form, Lease lease) {
        var cache = form.vectors.readerCache;
        if (cache == null) return lease == Lease.none() ? new FluvialReader(form) : build(form, lease, null);
        synchronized (cache) {
            var account = cache.account;
            if (account != null) return build(form, account.owner, account);
            if (lease == Lease.none()) return new FluvialReader(form);
            // A standalone composition has no subsequent producer. Evict its slot on the last close.
            account = attach(cache, lease, false);
            try {
                return build(form, lease, account);
            } catch (RuntimeException | Error failure) {
                account.close();
                throw failure;
            }
        }
    }

    private static FluvialReader build(StoredForm form, Lease owner, Account account) {
        var shared = lookup(form.header, form.source(), form.vectors);
        long reserved = shared != null ? SHELL : GRANT + actualReaderBytes(form.vectors, form.header.read, true, false);
        owner.reserveRequired(READER, reserved);
        FluvialReader reader;
        Grant held;
        try {
            reader = new FluvialReader(form.header, form.source(), form.vectors, form.adaptiveFacts(), shared, false);
            held = shared == null ? new Grant(owner, GRANT + reader.derivedBytes()) : account.latest;
            reader.grant = held;
        } catch (RuntimeException | Error failure) {
            settle(owner, READER, reserved, 0);
            throw failure;
        }
        settle(owner, READER, reserved, SHELL + (shared == null ? held.bytes : 0));
        if (account != null) {
            held.holders++;
            if (shared == null) {
                var old = account.latest;
                account.latest = held;
                account.cache.latest = reader.derived;
                if (old != null) old.release();
            }
        }
        return reader;
    }

    static void settle(Lease owner, String part, long reserved, long actual) {
        // IslandParts accepts signed capacity changes. Unused reservations
        // never become live and must not debit a different reader's live balance.
        if (actual != 0) owner.allocated(part, actual);
        if (reserved > actual) owner.reserveRequired(part, actual - reserved);
    }

    @Override public synchronized void close() {
        if (!(grant instanceof Grant held)) return;
        grant = Retired.INSTANCE;
        long point = membershipBytes();
        membershipIndex = null;
        if (point != 0) held.owner.retire(POINT, point);
        held.owner.retire(READER, SHELL);
        var cache = v.readerCache;
        if (cache == null) {
            held.release();
            return;
        }
        synchronized (cache) {
            held.release();
            var account = cache.account;
            if (account != null && !account.pinned && account.latest == held && held.holders == 1) account.close();
        }
    }

    /** One unshared reader, excluding tiles, original vectors/facts, and lazy point membership.
     * Vertex and level-sample counts are not proportional to the lattice node count. */
    public static long aprioriReaderBytes(int width, int height, double spacing, boolean building) {
        int cells = ChannelVectors.indexCells(width, height, spacing);
        int max = Integer.MAX_VALUE;
        return readerCapacity(max, max - 1, max, max, cells, true, true, true, true, true, true, true,
            true, true, building)
            + AdaptiveLeaves.arrayBytes(8L * max) + max * (Outlet.bytes(1) + 8L) + ShorePatch.BYTES
            + 16L + AdaptiveLeaves.arrayBytes(4L * max) + PoolLips.bytes(max) + RiffleFront.bytes(max)
            + BedTurn.foldBytes(max) + ReaderDerived.softBytes(max - 1, max, max) + OutletRapid.contactBytes(max)
            + AdaptiveLeaves.arrayBytes(8L * Math.ceilDiv(max, 64));
    }

    /** Counts from a completed reader, with arcAt counted once and water still owned by the vectors. */
    public static long actualReaderBytes(FluvialReader reader) {
        return Math.addExact(192L, reader.derivedBytes());
    }

    /** Before reader construction use the exact level-sum length and one possible bend
     * run per interior vertex. No vertex-sized array is needed to make this pass. */
    public static long actualReaderBytes(ChannelVectors vectors, ReadParameters read, boolean building) {
        return actualReaderBytes(vectors, read, building, true);
    }

    private static long actualReaderBytes(ChannelVectors vectors, ReadParameters read, boolean building, boolean deferred) {
        int runs = 0, samples = 0, maxStreamRuns = 0;
        long outlets = 0;
        boolean sides = read.sideReach > 0, dry = false;
        for (int s = 0; s < vectors.streamCount; s++) {
            int first = vectors.start[s], end = vectors.start[s + 1];
            int interior = Math.max(0, end - first - 2);
            runs = Math.addExact(runs, interior);
            maxStreamRuns = Math.max(maxStreamRuns, interior);
            dry |= vectors.isDry(s);
            // Before the header and bends are available, bound only streams
            // which could have both a lake head and a downstream bend.
            boolean candidate = deferred && interior > 0 && StreamBends.possibleOutlet(read, vectors, s);
            if (candidate && outlets == 0) outlets = AdaptiveLeaves.arrayBytes(8L * vectors.streamCount);
            if (!sides) {
                if (candidate) outlets += Outlet.bytes(0);
                continue;
            }
            // Same double differences, accumulation order and per-stream ceiling as bendRuns and levelSums.
            double length = 0;
            for (int q = first + 1; q < end; q++) {
                double dx = (double) vectors.x[q] - vectors.x[q - 1];
                double dz = (double) vectors.z[q] - vectors.z[q - 1];
                length += Math.sqrt(dx * dx + dz * dz);
            }
            int cells = Math.max(1, (int) Math.ceil(length));
            samples = Math.addExact(samples, Math.addExact(cells, 1));
            if (candidate) outlets += Outlet.bytes(cells + 1);
        }
        // The last run's drop equals its own drop. Only a middle run can pass
        // on an inherited drop that changes the approach from an earlier run.
        boolean correction = read.bendInherit >= 0.0 && maxStreamRuns >= 3;
        long shore = deferred && vectors.lakeCount > 0 && read.bendInherit >= 0 ? ShorePatch.BYTES : 0;
        long lakeEnds = (read.lakeEnds || read.poolLips) && vectors.table != null
            ? 8L + (read.lakeEnds ? LakeEnds.bytes(vectors) : 0L) : 0L;
        long lips = read.poolLips && vectors.table != null ? 8L + PoolLips.bytes(vectors.table.rows()) : 0L;
        if (read.riffleFronts && vectors.table != null) {
            lips += RiffleFront.bytes(vectors.table.rows());
            if (read.softWaters) lips += BedTurn.foldBytes(vectors.x.length) + OutletRapid.contactBytes(vectors.x.length);
        }
        if (read.softWaters && vectors.table != null) {
            lips += ReaderDerived.softBytes(vectors.streamCount, vectors.table.rows(), vectors.x.length);
        }
        return shore + outlets + lakeEnds + lips + iceLakeBytes(vectors) + readerCapacity(vectors.x.length, vectors.streamCount, runs, samples,
            vectors.cellStart.length - 1, correction,
            vectors.readerCache != null, vectors.kind != null, dry, sides, sides && read.bendAsymmetry > 0,
            vectors.shoulder != null, sides && read.cut(vectors) == DryBankCut.SECTION,
            vectors.table != null, building);
    }

    private static long readerCapacity(int vertices, int streams, int runs, int samples, int cells, boolean correction,
            boolean keyed, boolean kinds, boolean dry, boolean sides, boolean bends, boolean gorges, boolean sections,
            boolean table, boolean building) {
        // All counts are int array lengths. Even the sum at the representation ceilings fits in long.
        long vertex = AdaptiveLeaves.arrayBytes(8L * vertices);
        long run = AdaptiveLeaves.arrayBytes(8L * runs);
        long starts = AdaptiveLeaves.arrayBytes(4L * Math.addExact(streams, 1));
        long bytes = 192 + ReaderDerived.OBJECT_BYTES + 96 + (keyed ? AdaptiveLeaves.arrayBytes(34L * Double.BYTES) : 0)
            + 2 * vertex + 2 * AdaptiveLeaves.arrayBytes(4L * vertices) + 2 * starts + 4 * run
            + AdaptiveLeaves.arrayBytes(8L * streams) + AdaptiveLeaves.arrayBytes(8L * samples)
            + (sides ? vertex : AdaptiveLeaves.arrayBytes(0)) + (bends ? vertex : 0)
            + (sections ? 2 * vertex : 0) + (gorges ? AdaptiveLeaves.arrayBytes(cells) : 0)
            + (kinds ? AdaptiveLeaves.arrayBytes(vertices) : 0) + (dry ? AdaptiveLeaves.arrayBytes(vertices) : 0)
            + ReaderDerived.bankBytes(table, vertices);
        // own[] is scratch unless retained as dropChange. Only then can a
        // second integral be needed to preserve the original prefix sums.
        if (correction) bytes += run + (sides ? AdaptiveLeaves.arrayBytes(8L * samples) : 0);
        if (!building) return bytes;
        long extents = 2 * AdaptiveLeaves.arrayBytes(8L * Math.max(1, vertices)) + (correction ? 0 : run);
        return Math.addExact(bytes, Math.max(extents, bends ? vertex : 0));
    }

    /** Point detail only. The constructor sorts Entry references before checking the
     * 2^24 reference admission. Cover even a rejected prefix when reserving construction. */
    public static long aprioriPointIndexBytes(boolean building) {
        int limit = 1 << 24;
        long admitted = actualPointIndexBytes(limit, limit, limit, building);
        return building ? Math.max(admitted, PointMembershipIndex.sortBytes(Integer.MAX_VALUE)) : admitted;
    }

    /** At composition the number of distinct cells may still be unknown. It is at most Iref.
     * A failed admission leaves no live index, but still needs the initial sorted directory. */
    public static long actualPointIndexBytes(LandformFacts facts, boolean building) {
        var entries = facts.entries();
        int refs = PointMembershipIndex.referenceCount(entries, false);
        if (building) return PointMembershipIndex.buildBytes(entries.size(), refs);
        if (refs < 0) throw new IllegalArgumentException("Membership index exceeds admission");
        return actualPointIndexBytes(entries.size(), refs, refs, false);
    }

    /** The profile's VALLEY-only lookup retires before dry composition and material sampling. */
    public static long publicationPointBytes(StoredForm form) {
        long general = PointDetail.FIXED + PointMembershipIndex.pointPeak(form.landformFacts().entries());
        return Math.max(general, PointMembershipIndex.valleyPeak(form));
    }

    public static long actualPointIndexBytes(int entries, int distinctCells, int references, boolean building) {
        return PointMembershipIndex.capacity(entries, distinctCells, references, building);
    }

    final AdaptiveFacts adaptiveFacts;
    private volatile PointMembershipIndex membershipIndex;
    private final PublishedBases publishedBases;

    /** Immutable application pages in signed page Z/X order, shared with the verified column directory. */
    private record PublishedBases(List<BaseOverridePage> pages, double units) {
        BaseOverridePage at(int x, int z) {
            long key = MaterialSnapshot.columnOrder(x >> 5, z >> 5);
            int lo = 0, hi = pages.size();
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                var page = pages.get(mid);
                if (page.key() < key) lo = mid + 1;
                else if (page.key() > key) hi = mid;
                else return page.applies(x, z) ? page : null;
            }
            return null;
        }
    }

    public FluvialReader(StoredForm.Header header, TileSource tiles, ChannelVectors vectors) {
        this(header, tiles, vectors, AdaptiveFacts.EMPTY);
    }

    /** Reader used to preview a certified shore against a committed baseline. */
    public FluvialReader(StoredForm.Header header, TileSource tiles, ChannelVectors vectors, LakeShoreRefinement refinedShore) {
        this(header, tiles, vectors, AdaptiveFacts.of(refinedShore, java.util.List.of(), null));
    }

    public FluvialReader(StoredForm stored) {
        this(stored.header, stored.source(), stored.vectors, stored.adaptiveFacts(), false);
    }

    /** The verified form already owns its raster, compact index and census. Do not rebuild a deferred shore cache. */
    public static FluvialReader fromPublished(StoredForm form, List<BaseOverridePage> bases, int unitsPerNormalized) {
        if (bases.isEmpty()) return new FluvialReader(form);
        return new FluvialReader(form.header, form.source(), form.vectors, form.adaptiveFacts(),
            lookup(form.header, form.source(), form.vectors), false, new PublishedBases(List.copyOf(bases), unitsPerNormalized), null);
    }

    /** A placement sampler shares the materialized reader's tables. Only the current chunk's shore belongs to the lane. */
    public FluvialReader placementLane() {
        return new FluvialReader(h, tiles, v, adaptiveFacts, derived, false, publishedBases, new ShorePatch[]{new ShorePatch()});
    }

    /**
     * The same land with other mouths: shares every table that this reader derives from the rivers, which would else be built again.
     *
     * @param vectors those of this reader with other deltas or fans, never with other streams or another river table
     * @throws IllegalStateException for a reader of stored tiles whose lake outlets are still open. Its tables are not final
     */
    FluvialReader over(ChannelVectors vectors) {
        if (pending != null) throw new IllegalStateException("The tables of this reader wait for its lake outlets");
        return new FluvialReader(h, tiles, vectors, adaptiveFacts, derived, false, publishedBases, null);
    }

    /** Verification already owns both construction peaks. Do not install a new
     * derivative in the source cache beyond the enclosing verification grant. */
    public static FluvialReader forVerification(StoredForm form) {
        return new FluvialReader(form.header, form.source(), form.vectors, form.adaptiveFacts(),
            lookup(form.header, form.source(), form.vectors), false);
    }

    /** Binds the same stored facts when raster tiles are loaded on demand. */
    public static FluvialReader fromStored(StoredForm.Header header, TileSource tiles, ChannelVectors vectors, AdaptiveFacts facts) {
        facts.requireCompatible(header, vectors);
        return new FluvialReader(header, tiles, vectors, facts.withoutCoverageLeaves());
    }

    private static ReaderDerived lookup(StoredForm.Header header, TileSource tiles, ChannelVectors vectors) {
        var cache = vectors.readerCache;
        var shared = cache == null ? null : cache.latest;
        if (!checkParameters(header.read, shared == null ? null : shared.parameters) || shared == null) return null;
        // Reusing vectors need not mean reusing their raster (e.g. a preview).
        // runFrom already encodes the lip, so no tile reference or extra key
        // array has to be kept in the shared cache.
        if (header.read.bendInherit >= 0 && vectors.lakeCount != 0) {
            var runs = shared.runs;
            for (int s = 0; s < vectors.streamCount; s++) {
                int last = runs.runsOfStream[s + 1];
                if (runs.runsOfStream[s] == last) continue;
                boolean kept = runs.runFrom[vectors.start[s]] == last;
                if (kept != outletAt(header, tiles, vectors, s)) return null;
            }
        }
        return shared;
    }

    private FluvialReader(StoredForm.Header header, TileSource tiles, ChannelVectors vectors, AdaptiveFacts adaptiveFacts) {
        this(header, tiles, vectors, adaptiveFacts, header.read.bendInherit >= 0 && vectors.lakeCount != 0);
    }

    private FluvialReader(StoredForm.Header header, TileSource tiles, ChannelVectors vectors, AdaptiveFacts adaptiveFacts,
                          boolean deferred) {
        // Even validating the in-memory cache against a different raster
        // would open head tiles. Deferred profiles are private to this reader.
        this(header, tiles, vectors, adaptiveFacts, deferred ? null : lookup(header, tiles, vectors), deferred);
        if (deferred) return;
        var cache = vectors.readerCache;
        if (cache != null && cache.latest != derived) {
            synchronized (cache) {
                if (cache.account == null) cache.latest = derived;
            }
        }
    }

    private FluvialReader(StoredForm.Header header, TileSource tiles, ChannelVectors vectors, AdaptiveFacts adaptiveFacts,
                          ReaderDerived shared, boolean deferred) {
        this(header, tiles, vectors, adaptiveFacts, shared, deferred, null, null);
    }

    private FluvialReader(StoredForm.Header header, TileSource tiles, ChannelVectors vectors, AdaptiveFacts adaptiveFacts,
                          ReaderDerived shared, boolean deferred, PublishedBases publishedBases, ShorePatch[] lane) {
        if (deferred) checkParameters(header.read, null);
        this.adaptiveFacts = adaptiveFacts;
        this.publishedBases = publishedBases;
        this.h = header;
        this.tiles = tiles;
        this.v = vectors;
        this.rp = header.read;
        this.invSpacing = 1.0 / header.spacing;
        shorePatches = deferred ? ShorePatch.create() : lane;
        this.sections = rp.cut(vectors) == DryBankCut.SECTION;
        if (shared != null) {
            pending = null;
            derived = shared;
            runs = shared.runs;
            arcAt = runs.arcAt;
            streamAt = shared.streamAt;
            sampleStart = shared.sampleStart;
            sampleStep = shared.sampleStep;
            levelSum = shared.levelSum;
            sideLow = shared.sideLow;
            ringBand = shared.ringBand;
            gorgeCells = shared.gorgeCells;
            kindAt = shared.kindAt;
            dryAt = shared.dryAt;
            bendAt = shared.bendAt;
            return;
        }
        double[] key = vectors.readerCache == null ? null : parameters(rp);
        int n = vectors.x.length;
        byte[] kinds = null;
        boolean[] dry = null;
        if (vectors.kind != null) {
            kinds = new byte[n];
            for (int s = 0; s < vectors.streamCount; s++) {
                byte kd = vectors.kind[s];
                int a = vectors.start[s];
                int b = vectors.start[s + 1];
                boolean none = vectors.isDry(s);
                if (none && dry == null) dry = new boolean[n];
                for (int q = a; q < b; q++) {
                    kinds[q] = kd;
                    if (none) dry[q] = true;
                }
            }
        }
        kindAt = kinds;
        dryAt = dry;
        boolean[] outlets = null;
        if (!deferred && rp.bendInherit >= 0 && v.lakeCount != 0) {
            for (int s = 0; s < v.streamCount; s++) {
                if (!outletAt(h, tiles, v, s)) continue;
                if (outlets == null) outlets = new boolean[v.streamCount];
                outlets[s] = true;
            }
        }
        pending = deferred ? pendingOutlets() : null;
        runs = StreamBends.bendRuns(rp, v, outlets, pending);
        arcAt = runs.arcAt;
        streamAt = new int[n];
        sampleStart = new int[vectors.streamCount + 1];
        sampleStep = new double[vectors.streamCount];
        sideLow = new double[n];
        int samples = rp.sideReach > 0.0 ? indexSamples() : 0;
        double[] correction = samples > 0 && runs.dropChange != null ? new double[samples] : null;
        levelSum = new double[samples];
        if (samples > 0) levelSums(correction);
        ringBand = new double[rp.sideReach > 0.0 ? n : 0];
        for (int q = 0; q + 1 < ringBand.length; q++) {
            ringBand[q] = RiverSection.halfWidth(RiverSection.widest(v, q), rp.minHalfWidth) + RING_REACH;
        }
        bendAt = rp.bendAsymmetry > 0.0 && rp.sideReach > 0.0 ? bends() : null;
        gorgeCells = ChannelBanks.indexGorges(v);
        double[] sectionStart, sectionEnd;
        if (sections && rp.sideReach > 0) {
            sectionStart = new double[n];
            sectionEnd = new double[n];
            for (int stream = 0; stream < v.streamCount; stream++) {
                for (int q = v.start[stream]; q + 1 < v.start[stream + 1]; q++) {
                    sectionStart[q] = runs.effectiveLevel(stream, q, 0.0);
                    sectionEnd[q] = runs.effectiveLevel(stream, q, 1.0);
                }
            }
        } else {
            sectionStart = sectionEnd = null;
        }
        derived = ReaderDerived.of(this, key, runs, sampleStart, levelSum, correction, sectionStart, sectionEnd);
    }

    /**
     * Revision 5c. The bend of every stream at each stored vertex: the signed curvature of the circle through the vertex
     * and its two neighbours, averaged over the vertices within two widths of line either way (weights falling to nothing
     * at that distance, times the length of line each vertex stands for), times the width, over BEND_FULL, clamped to
     * -1 .. 1. End vertices count as straight.
     */
    private double[] bends() {
        int n = v.x.length;
        double[] raw = new double[n];
        double[] out = new double[n];
        for (int s = 0; s < v.streamCount; s++) {
            int a = v.start[s];
            int b = v.start[s + 1] - 1;
            for (int j = a + 1; j < b; j++) {
                double ax = (double) v.x[j] - v.x[j - 1];
                double az = (double) v.z[j] - v.z[j - 1];
                double bx = (double) v.x[j + 1] - v.x[j];
                double bz = (double) v.z[j + 1] - v.z[j];
                double cx = ax + bx;
                double cz = az + bz;
                double den = Math.sqrt(ax * ax + az * az) * Math.sqrt(bx * bx + bz * bz) * Math.sqrt(cx * cx + cz * cz);
                raw[j] = den > 0.0 ? 2.0 * (ax * bz - az * bx) / den : 0.0;
            }
            for (int j = a + 1; j < b; j++) {
                double span = 2.0 * v.width[j];
                double sum = 0.0;
                double weight = 0.0;
                for (int i = j; i > a && arcAt[j] - arcAt[i] < span; i--) {
                    double w = (1.0 - (arcAt[j] - arcAt[i]) / span) * 0.5 * (arcAt[Math.min(b, i + 1)] - arcAt[i - 1]);
                    sum += w * raw[i];
                    weight += w;
                }
                for (int i = j + 1; i < b && arcAt[i] - arcAt[j] < span; i++) {
                    double w = (1.0 - (arcAt[i] - arcAt[j]) / span) * 0.5 * (arcAt[i + 1] - arcAt[i - 1]);
                    sum += w * raw[i];
                    weight += w;
                }
                double k = weight > 0.0 ? sum / weight * v.width[j] / BEND_FULL : 0.0;
                out[j] = Math.max(-1.0, Math.min(1.0, k));
            }
        }
        return out;
    }

    /**
     * Revision 5c. Which bank of a bend block (x, z) lies on, seen from the point at parameter t of segment q: above 0 the
     * outer bank (the cut bank), below 0 the inner one, 0 on a straight reach; the bend there times bendAsymmetry.
     */
    double bank(int q, double t, int x, int z) {
        double k = bendAt[q] + t * (bendAt[q + 1] - bendAt[q]);
        if (k == 0.0) return 0.0;
        q = RiverSection.tangent(this, q);
        double ex = (double) v.x[q + 1] - v.x[q];
        double ez = (double) v.z[q + 1] - v.z[q];
        double dx = x - (v.x[q] + t * ex);
        double dz = z - (v.z[q] + t * ez);
        double c = ex * dz - ez * dx;
        return c == 0.0 ? 0.0 : (c > 0.0 ? -k : k) * rp.bendAsymmetry;
    }

    // A repeated vertex remains in the level profile, but must not compete
    // with the moving edges of the chords meeting there. Retain a lone pool.
    boolean repeated(int q) {
        return rp.softWaters && RiverSection.point(v, q) && (kindAt == null || kindAt[q] == ChannelVectors.KIND_ACTIVE)
            && arcAt[v.start[streamOf(q) + 1] - 1] > 0;
    }

    /** Ordinary reads use the historical padded AABB's cells. The lake-strip search uses the full packed index. */
    boolean inOrdinaryCell(int q, int cx, int cz) {
        if (repeated(q)) return false;
        boolean old = RiverSection.oldChannel(this, q);
        if (!old && (rp.lakeStrip <= 0.0 || rp.waterSearch >= rp.lakeStrip)) return true;
        double w = RiverSection.widest(v, q);
        double halfWidth = RiverSection.halfWidth(w, rp.minHalfWidth);
        double reach = old ? ChannelVectors.oldReach(rp, w, dryAt != null && dryAt[q]) : ChannelVectors.bankReach(rp, w, halfWidth);
        if (!old && !(halfWidth + rp.lakeStrip > reach)) return true;
        int cell = ChannelVectors.INDEX_CELL;
        return cx >= (int) Math.floor((Math.min(v.x[q], v.x[q + 1]) - reach - v.indexOriginX) / cell)
            && cx <= (int) Math.floor((Math.max(v.x[q], v.x[q + 1]) + reach - v.indexOriginX) / cell)
            && cz >= (int) Math.floor((Math.min(v.z[q], v.z[q + 1]) - reach - v.indexOriginZ) / cell)
            && cz <= (int) Math.floor((Math.max(v.z[q], v.z[q + 1]) + reach - v.indexOriginZ) / cell);
    }

    /**
     * Read parameters a reader refuses (amendment 2), each of which would make samples NaN or break a rule: any value that is
     * not finite; minHalfWidth or minBankBlocks not above 0 (distances are divided by them); sideReach beyond waterSearch
     * (the index reach); and with the valley side on (sideReach above 0) levelWindow or sideRadius not above 0, or
     * sideApron outside 0 .. sideReach (the cliff's apron lies inside the side's reach).
     */
    private static boolean checkParameters(ReadParameters rp, double[] key) {
        // Check in asMap order, including after a cache miss. Missing optional values are finite defaults.
        // Compare in the same pass so a hit allocates neither boxed map entries nor a second key.
        boolean same = parameter(key, 0, "freeboard", rp.freeboard);
        same &= parameter(key, 1, "bankBlendWidths", rp.bankBlendWidths);
        same &= parameter(key, 2, "minBankBlocks", rp.minBankBlocks);
        same &= parameter(key, 3, "minHalfWidth", rp.minHalfWidth);
        same &= parameter(key, 4, "edgeDepth", rp.edgeDepth);
        same &= parameter(key, 5, "floorDetailKeep", rp.floorDetailKeep);
        same &= parameter(key, 6, "floorHollowDepth", rp.floorHollowDepth);
        same &= parameter(key, 7, "landAboveSea", rp.landAboveSea);
        same &= parameter(key, 8, "lakeMinWeight", rp.lakeMinWeight);
        same &= parameter(key, 9, "lakeShoreFall", rp.lakeShoreFall);
        same &= parameter(key, 10, "lakeShoreReach", rp.lakeShoreReach);
        same &= parameter(key, 11, "waterSearch", rp.waterSearch);
        same &= parameter(key, 12, "sideReach", rp.sideReach);
        same &= parameter(key, 13, "sideBankSlope", rp.sideBankSlope);
        same &= parameter(key, 14, "sideWallSlope", rp.sideWallSlope);
        same &= parameter(key, 15, "sideRadius", rp.sideRadius);
        same &= parameter(key, 16, "sideBenchFrom", rp.sideBenchFrom);
        same &= parameter(key, 17, "sideBenchWidths", rp.sideBenchWidths);
        same &= parameter(key, 18, "sideClimb", rp.sideClimb);
        same &= parameter(key, 19, "sideApron", rp.sideApron);
        same &= parameter(key, 20, "leveeSlope", rp.leveeSlope);
        same &= parameter(key, 21, "levelWindow", rp.levelWindow);
        same &= parameter(key, 22, "bendInherit", rp.bendInherit);
        same &= parameter(key, 23, "bendAsymmetry", rp.bendAsymmetry);
        same &= parameter(key, 24, "lakeStrip", rp.lakeStrip);
        same &= key != null && key[25] == (rp.sameLakeInletBed ? 1 : 0) && key[26] == (rp.localBankFreeboard ? 1 : 0)
            && key[27] == floorRules(rp) && key[28] == terrainRules(rp);
        same &= parameter(key, 29, "riserWidth", rp.riserWidth);
        same &= parameter(key, 30, "cliffBands", rp.cliffBands);
        same &= parameter(key, 31, "layerThickness", rp.layerThickness);
        same &= parameter(key, 32, "cliffSlope", rp.cliffSlope);
        same &= parameter(key, 33, "talusSlope", rp.talusSlope);
        if (!(rp.minHalfWidth > 0.0)) throw new IllegalArgumentException("minHalfWidth must be above 0");
        if (!(rp.minBankBlocks > 0.0)) throw new IllegalArgumentException("minBankBlocks must be above 0");
        if (rp.sideReach > rp.waterSearch) throw new IllegalArgumentException("sideReach beyond waterSearch (the index reach)");
        if (!(rp.bendAsymmetry >= 0.0 && rp.bendAsymmetry <= 1.0)) throw new IllegalArgumentException("bendAsymmetry must lie in 0 .. 1");
        if (!(rp.lakeStrip >= 0.0 && rp.lakeStrip <= 8.0)) throw new IllegalArgumentException("lakeStrip must lie in 0 .. 8");
        if (!(rp.sideReach > 0.0)) return same;
        if (!(rp.levelWindow > 0.0)) throw new IllegalArgumentException("levelWindow must be above 0");
        if (!(rp.sideRadius > 0.0)) throw new IllegalArgumentException("sideRadius must be above 0");
        if (!(rp.sideApron >= 0.0 && rp.sideApron <= rp.sideReach)) throw new IllegalArgumentException("sideApron must lie in 0 .. sideReach");
        return same;
    }

    private static boolean parameter(double[] key, int index, String name, double value) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException("read parameter " + name + " is not finite");
        return key != null && Double.doubleToLongBits(value) == Double.doubleToLongBits(key[index]);
    }

    // levelSums populates the inverse offsets only for side profiles. Its own
    // construction and profiles without that table keep the original lookup.
    int streamOf(int q) {
        return levelSum != null && levelSum.length != 0 ? streamAt[q] : v.streamOf(q);
    }

    // Keep both endpoints: the float difference in the level formula
    // need not reproduce the next segment's start bit for bit.
    double sectionLevel(int q, double t) {
        if (derived.sectionStart != null &&
            Double.doubleToRawLongBits(runs.bendInherit) == Double.doubleToRawLongBits(rp.bendInherit)) {
            if (Double.doubleToRawLongBits(t) == 0L) return withLip(q, t, derived.sectionStart[q]);
            if (t == 1.0) return withLip(q, t, derived.sectionEnd[q]);
        }
        return effectiveLevel(q, t);
    }

    /** The unpinned end bounds both the ordinary contact floor and a lake's retained approach from below. */
    double lowestSectionLevel(int q) {
        return derived.sectionEnd == null || runs.bendInherit != rp.bendInherit ? Double.NEGATIVE_INFINITY : derived.sectionEnd[q];
    }

    double effectiveLevel(int q, double t) {
        return withLip(q, t, runs.effectiveLevel(streamOf(q), q, t, rp.bendInherit));
    }

    private double withLip(int q, double t, double ordinary) {
        if (pending == null) return ordinary;
        int s = streamOf(q);
        Outlet head = pending[s];
        if (head == null || q >= head.turn && head.pin == Double.NEGATIVE_INFINITY) return ordinary;
        double kept = q < head.turn ? v.water[q] + t * (v.water[q + 1] - v.water[q]) : ordinary;
        return selectLevel(s, head, head.pinned(runs, s, q, t, ordinary), kept);
    }

    private double selectLevel(int stream, Outlet head, double ordinary, double kept) {
        if (Double.doubleToRawLongBits(ordinary) == Double.doubleToRawLongBits(kept)) return ordinary;
        return isOutlet(stream, head) ? kept : ordinary;
    }

    boolean isOutlet(int stream, Outlet head) {
        Boolean decided = head.confirmed;
        if (decided != null) return decided;
        synchronized (head) {
            // Never cache a failed tile read as a negative answer.
            if (head.confirmed == null) head.confirmed = outletAt(h, tiles, v, stream);
            return head.confirmed;
        }
    }

    /**
     * Contract for a surviving STEP already bound to this route and surface.
     * A provider partitions a stream at each lip BEFORE constructing the runs
     * and bank integrals. Terminate the first profile at upperWater, start the
     * next at lowerWater. A RAMP or a drowned/exhausted lip is not a partition.
     * Current products do not carry these bindings.
     */
    record LipStep(int stream, int segment, double t, double upperWater, double lowerWater) {
        boolean onLowerSide(int q, double projection) {
            return q > segment || q == segment && projection >= t;
        }
    }

    interface LipBindings {
        // In flow order, tied to the same revisions as the final channel vectors.
        Iterable<LipStep> steps(int stream, long routeRevision, long surfaceRevision);
    }

    /** Per vertex its arc and first run ending at or after it (none on a lake outlet's straight approach), per stream its first
     * run, per run its arc interval, downstream level and drop below the stored level at its start. Also used to certify
     * terminal water layers. */
    record BendRuns(double bendInherit, float[] water, double[] arcAt, int[] runFrom, int[] runsOfStream,
                    double[] runStart, double[] runEnd, double[] runLevel, double[] runDrop, double[] dropChange) {
        /**
         * The level a wetted block takes at parameter t of segment q: the stored level under the bend bound. Inside a bend run,
         * the run's level. In the gap before it take the higher of its ordinary approach
         * and the stored level less the allowed drop. Only when the inheritance limit
         * leaves a downward jump do we interpolate that drop from the preceding run's
         * actual lowering to this run's head lowering. Both bounds are nonincreasing.
         * This changes neither plateau and does not interpolate across the stored bed.
         */
        double effectiveLevel(int stream, int q, double t) {
            return effectiveLevel(stream, q, t, bendInherit);
        }

        private double effectiveLevel(int stream, int q, double t, double inherit) {
            return level(stream, q, t, inherit, dropChange);
        }

        private double level(int stream, int q, double t, double inherit, double[] changes) {
            double wl = water[q] + t * (water[q + 1] - water[q]);
            int first = runFrom[q], last = runsOfStream[stream + 1];
            if (first >= last) return wl;
            double at = arcAt[q] + t * (arcAt[q + 1] - arcAt[q]);
            for (int r = first; r < last; r++) {
                if (at < runStart[r]) {
                    double lead = Math.min(wl, runLevel[r] + BEND_LEAD_SLOPE * (runStart[r] - at));
                    if (inherit < 0.0) return lead;
                    double drop = runDrop[r];
                    if (changes != null && changes[r] > 0.0) {
                        double fraction = (runStart[r] - at) / (runStart[r] - runEnd[r - 1]);
                        drop -= changes[r] * fraction;
                    }
                    return Math.max(lead, wl - drop);
                }
                if (at <= runEnd[r]) return Math.min(wl, runLevel[r]);
            }
            return wl;
        }
    }

    /**
     * Revision 5a. Per stream the running sum of its effective level (the stored level under the bend bound, as wetted blocks
     * take it) over cells of about one block of arc, taken at each cell's middle and multiplied by the cell length: the mean
     * level over any stretch of the stream is then a difference of two interpolated sums. Fills streamAt, sampleStart and
     * sampleStep.
     */
    private int indexSamples() {
        int total = 0;
        for (int s = 0; s < v.streamCount; s++) {
            int a = v.start[s];
            int b = v.start[s + 1] - 1;
            sampleStart[s] = total;
            for (int q = a; q <= b; q++) streamAt[q] = s;
            double length = b > a ? arcAt[b] : 0.0;
            int cells = Math.max(1, (int) Math.ceil(length));
            sampleStep[s] = length / cells;
            total += cells + 1;
        }
        sampleStart[v.streamCount] = total;
        return total;
    }

    private void levelSums(double[] correction) {
        double[] sum = levelSum;
        for (int s = 0; s < v.streamCount; s++) {
            int a = v.start[s];
            int b = v.start[s + 1] - 1;
            if (b <= a) continue;
            int first = sampleStart[s];
            int cells = sampleStart[s + 1] - first - 1;
            double step = sampleStep[s];
            Outlet head = pending == null ? null : pending[s];
            if (head != null) head.sum = new double[cells + 1];
            int q = a;
            for (int c = 0; c < cells; c++) {
                double mid = (c + 0.5) * step;
                while (q < b - 1 && arcAt[q + 1] <= mid) q++;
                double len = arcAt[q + 1] - arcAt[q];
                double t = len > 0.0 ? Math.max(0.0, Math.min(1.0, (mid - arcAt[q]) / len)) : 0.0;
                double original = runs.level(s, q, t, rp.bendInherit, null);
                double ordinary = head == null ? original : head.pinned(runs, s, q, t, original);
                sum[first + c + 1] = sum[first + c] + ordinary * step;
                if (head != null) {
                    // Before the first turn there is no inter-run correction.
                    // Accumulate both prefixes in their original order: adding
                    // a constant afterwards would change downstream roundoff.
                    double kept = q < head.turn ? v.water[q] + t * (v.water[q + 1] - v.water[q]) : original;
                    head.sum[c + 1] = head.sum[c] + kept * step;
                }
                if (correction != null) {
                    double change = runs.effectiveLevel(s, q, t) - original;
                    correction[first + c + 1] = correction[first + c] + change * step;
                }
            }
            for (int k = a; k < b; k++) sideLow[k] = sideBound(sum, first, cells, step, k);
        }
        // sideLow remains a conservative lower bound: corrections can only raise water.
    }

    double sideBound(double[] sum, int first, int cells, double step, int k) {
        if (!(step > 0.0)) return Double.NEGATIVE_INFINITY;
        double end = arcAt[k + 1] + rp.levelWindow * Math.max(RiverSection.sideReach(this, k, RiverSection.widest(v, k)), RING_WINDOW);
        int cell = Math.min(cells - 1, (int) (end / step) + 1);
        return (sum[first + cell + 1] - sum[first + cell]) / step;
    }

    /** Integral from the head to arc x; beyond either end the level of the end cell continues. */
    private static double levelIntegral(double[] levelSum, int first, int cells, double step, double x) {
        if (x <= 0.0) return x * ((levelSum[first + 1] - levelSum[first]) / step);
        double u = x / step;
        if (u >= cells) return levelSum[first + cells] + (u - cells) * (levelSum[first + cells] - levelSum[first + cells - 1]);
        int i = (int) u;
        return levelSum[first + i] + (u - i) * (levelSum[first + i + 1] - levelSum[first + i]);
    }

    /**
     * Revision 5a. The level a dry block at distance e from a stream's wetted edge refers to, at parameter t of segment q:
     * the stream's effective level, sampled once per cell of {@link #levelSums}, averaged over the arc within levelWindow x
     * max(e, RING_WINDOW) of the block's projection (the mean of the level itself where it is linear inside each cell). The
     * water of a steep reach is stepped (bend runs and their lead-ins); its banks follow the smoothed long profile.
     */
    double referenceLevel(int q, double t, double e) {
        int s = streamAt[q];
        if (!(sampleStep[s] > 0.0)) return effectiveLevel(q, t);
        double half = rp.levelWindow * Math.max(e, RING_WINDOW);
        double at = arcAt[q] + t * (arcAt[q + 1] - arcAt[q]);
        double ordinary = windowLevel(s, at, half, levelSum, sampleStart[s]);
        Outlet head = pending == null ? null : pending[s];
        if (head == null) return ordinary;
        return selectLevel(s, head, ordinary, windowLevel(s, at, half, head.sum, 0));
    }

    private double windowLevel(int s, double at, double half, double[] sum, int offset) {
        int first = sampleStart[s];
        int cells = sampleStart[s + 1] - first - 1;
        double step = sampleStep[s];
        double integral = levelIntegral(sum, offset, cells, step, at + half) - levelIntegral(sum, offset, cells, step, at - half);
        double[] correction = derived.levelCorrection;
        if (correction != null && correction[sampleStart[s + 1] - 1] != 0.0) {
            double change = levelIntegral(correction, first, cells, step, at + half) - levelIntegral(correction, first, cells, step, at - half);
            if (change != 0.0) integral += change;
        }
        return integral / (2.0 * half);
    }

    static BendRuns bendRuns(ReadParameters rp, int[] streamStart, float[] x, float[] z, float[] water, float[] width,
                             boolean[] lakeOutlet) {
        return StreamBends.bendRuns(rp, streamStart, x, z, water, width, lakeOutlet);
    }

    static BendRuns bendRuns(ReadParameters rp, int[] streamStart, float[] x, float[] z, float[] water, float[] width) {
        return StreamBends.bendRuns(rp, streamStart, x, z, water, width);
    }

    static boolean lip(ReadParameters read, float head, float origin) {
        return StreamBends.lip(read, head, origin);
    }

    static boolean outletAt(StoredForm.Header header, TileSource tiles, ChannelVectors v, int stream) {
        return StreamBends.outletAt(header, tiles, v, stream);
    }

    private Outlet[] pendingOutlets() {
        Outlet[] candidates = null;
        for (int s = 0; s < v.streamCount; s++) {
            if (v.start[s + 1] - v.start[s] < 3 || !StreamBends.possibleOutlet(rp, v, s)) continue;
            if (candidates == null) candidates = new Outlet[v.streamCount];
            int turn = StreamBends.firstTurn(v.start[s], v.start[s + 1] - 1, v.x, v.z);
            candidates[s] = new Outlet(turn);
        }
        return candidates;
    }

    public StoredForm.Header header() {
        return h;
    }

    public ChannelVectors vectors() {
        return v;
    }

    public AdaptiveFacts adaptiveFacts() {
        return adaptiveFacts;
    }

    /** Null for a legacy leaf summary. Census kinds do not replace raster ownership at a coastline. */
    public AdaptiveCoverage.ExactColumns exactCoverage() {
        var coverage = adaptiveFacts.coverage();
        return coverage == null ? null : coverage.exactColumns();
    }

    /** A distant, unprojected hillslope explicitly owned by this stored product. */
    public boolean unattachedAt(int x, int z) {
        var exact = exactCoverage();
        if (exact != null && exact.bounds().contains(x, z)) return exact.unattachedAt(x, z);
        return adaptiveFacts.blockFacts().unattachedAt(x, z);
    }

    /** Caller-owned scratch for one reader thread, reused across detailed point queries. */
    public static final class PointDetail implements AutoCloseable {
        private static final String PART = "point-detail";
        // One reusable BlockSample including its channel windows and point scratch.
        static final long SAMPLE_BYTES = BlockSample.BODY_BYTES
            + MouthFans.Work.BYTES + AdaptiveLeaves.arrayBytes(9 * 4)
            + 2 * AdaptiveLeaves.arrayBytes(4 * 8) + AdaptiveLeaves.arrayBytes(32 * 4)
            + ChannelWindow.bytes() + RiverSill.BYTES + RingProjections.POINT_BYTES + LakeOutline.BYTES;
        private static final long FIXED = 144 + 2 * SAMPLE_BYTES;
        private final BlockSample sample = new BlockSample();
        private final BlockSample bare = new BlockSample();
        private final PointMembershipIndex.Detail members;
        private final Round6Contracts.PointFacts output;
        private int outputCapacity = 8;
        public long activeReach, basin, outlet, depositSource;
        public int geometrySegment;
        public double station, geometryParameter, relictEdge;
        public double channelWidth, bed, bank, water;

        public PointDetail() { this(null); }

        private PointDetail(Lease lease) {
            members = new PointMembershipIndex.Detail(lease, PART);
            output = lease == null ? null : new Round6Contracts.PointFacts();
            sample.pointDetail = true;
            reset();
        }

        /** Material scratch and its reusable result. Supply point() to samplePoint
         * so both sets of growing columns stay on this lease. */
        public static PointDetail open(Lease lease) {
            long bytes = FIXED + PointMembershipIndex.Detail.initialBytes() + PointMembershipIndex.Detail.factBytes(8);
            lease.reserveRequired(PART, bytes);
            PointDetail result = null;
            try {
                result = new PointDetail(lease);
                return result;
            } finally {
                settle(lease, PART, bytes, result == null ? 0 : bytes);
            }
        }

        public Round6Contracts.PointFacts point() { return output; }
        public long membershipBytes() { return members.bytes(); }
        public long bytes() { return FIXED + membershipBytes() + outputBytes(); }

        private long outputBytes() {
            return output == null ? 0 : PointMembershipIndex.Detail.factBytes(outputCapacity);
        }

        private void writeTo(Round6Contracts.PointFacts point) {
            if (point != output || members.count() <= outputCapacity) {
                members.writeTo(point);
                return;
            }
            int start = 0;
            while (members.count() > outputCapacity) {
                members.writeTo(point, start, outputCapacity);
                start = outputCapacity + 1;
                outputCapacity = members.growOutput(point, outputCapacity);
            }
            members.writeTo(point, start, members.count());
        }

        @Override public void close() { members.retire(FIXED + outputBytes()); }

        private void reset() {
            activeReach = basin = outlet = depositSource = Round6Contracts.NO_KEY;
            geometrySegment = Round6Contracts.NO_NODE;
            station = geometryParameter = relictEdge = channelWidth = bed = bank = water = Double.NaN;
            members.reset();
        }

        public double membershipFraction(int index) { return members.fraction(index); }
        public double membershipSignedEdge(int index) { return members.edge(index); }
        PointMembershipIndex.Detail memberships() { return members; }
        BlockSample materialSample() { return sample; }
    }

    /** A detailed adapter can be bound once to a preview or inspection worker's own scratch. */
    public Round6Contracts.PointQuery pointQuery(PointDetail scratch, Round6Contracts.Quantizer quantizer) {
        return (x, z, raw, out) -> samplePoint(x, z, raw, out, scratch, quantizer);
    }

    public void samplePoint(int x, int z, double raw, Round6Contracts.PointFacts out, PointDetail detail,
                            Round6Contracts.Quantizer quantizer) {
        samplePoint(x, z, raw, out, detail, quantizer, null);
    }

    /** A detailed preview supplies the island's plan, even when empty. Provisional reads have no placement base. */
    public void samplePoint(int x, int z, double raw, Round6Contracts.PointFacts out, PointDetail detail,
                            Round6Contracts.Quantizer quantizer, RillPlan placement) {
        samplePoint(x, z, raw, out, detail, quantizer, placement, false);
    }

    public void samplePoint(int x, int z, double raw, Round6Contracts.PointFacts out, PointDetail detail,
                            Round6Contracts.Quantizer quantizer, RillPlan placement, boolean snowy) {
        samplePreviewPoint(x, z, raw, out, detail, quantizer, placement, snowy, FilterMark.Divide.NONE);
    }

    /** Return the very ice column that supplied the roof so the landform view can paint its cover. */
    public long samplePreviewPoint(int x, int z, double raw, Round6Contracts.PointFacts out, PointDetail detail,
                                   Round6Contracts.Quantizer quantizer, RillPlan placement, boolean snowy,
                                   FilterMark.Divides divides) {
        samplePoint(x, z, raw, out, detail, quantizer, adaptiveFacts.landformFacts(), placement, snowy, divides);
        if (rp.gradedFills && quantizer != null && out.owned && out.wet != Round6Contracts.WetKind.DRY
                && out.wet != Round6Contracts.WetKind.SEA) {
            var exact = detail.sample.exactColumn;
            if (exact == null || !exact.overridesPlacement()) {
                out.solidTopY = WaterSurfaceResolver.bedBlock(out.ground, detail.water, out.solidTopY);
                if (Double.isFinite(detail.bed)) out.bedY = WaterSurfaceResolver.bedBlock(detail.bed, detail.water, out.bedY);
            }
        }
        if (placement == null) return 0;
        var rill = detail.sample.placedRill(placement, x, z);
        if (rill != null) {
            PreviewProjection.applyRill(rill, out, detail);
            return 0;
        }
        long ice = previewIce(x, z, detail.sample);
        // The roof is the visible solid top. Erosion still measures the ground underneath.
        if (ice != 0) out.solidTopY = GlacierIce.roof(ice);
        return ice;
    }

    /** Ice on an owned dry column in either preview pass. Placed rills take precedence over this roof. */
    public long previewIce(int x, int z, BlockSample sample) {
        if (v.glaciers == null || !sample.owned || !Double.isNaN(sample.water)
            || sample.exactColumn != null && sample.exactColumn.overridesPlacement()) return 0;
        return v.glaciers.at(x, z);
    }

    /** The ground, water, cover and deposit of samplePoint. No membership, valley or station, so the point index is not built. */
    void sampleCover(int x, int z, double raw, PointDetail detail, Round6Contracts.Quantizer quantizer) {
        samplePoint(x, z, raw, detail.point(), detail, quantizer, LandformFacts.EMPTY, null, false, FilterMark.Divide.NONE);
    }

    private void samplePoint(int x, int z, double raw, Round6Contracts.PointFacts out, PointDetail detail,
                             Round6Contracts.Quantizer quantizer, LandformFacts facts, RillPlan placement, boolean snowy,
                             FilterMark.Divides divides) {
        out.reset(raw);
        detail.reset();
        BlockSample s = detail.sample;
        if (placement == null) sample(x, z, raw, s);
        else if (divides instanceof PreviewProjection.RawBase incoming && groundShores() && FilterMark.lakePlacement(this, x, z, s)) {
            // Exact preview tiles retain only the filtered height. Recover the mark that a placed tile carries to composition.
            double before = incoming.at(x, z);
            FilterMark.read(this, x, z, before, s);
            var divide = FilterMark.divide(this, x, z, before, placement, s);
            s.filtered = s.shapedFloor() ? raw - before : 0;
            try {
                sampleForPlacement(x, z, raw, s, snowy, placement, divide);
            } finally {
                s.filtered = 0;
            }
        } else sampleForPlacement(x, z, raw, s, snowy, placement, divides);
        if (!s.owned) return;
        out.owned = true;
        out.ground = s.height;
        out.alluvium = s.alluvium;
        out.wet = wetKind(s);
        out.material = pointMaterial(s);
        detail.channelWidth = s.channelWidth;
        detail.bed = s.bed;
        detail.water = s.water;
        // Water that an exact row alone puts here has no segment.
        detail.bank = Double.isFinite(s.floor) ? s.floor : s.landform != BlockSample.CHANNEL ? Double.NaN
            : s.geometrySegment < 0 || v.table == null ? s.water + rp.freeboard
            : s.waterSegment == s.geometrySegment ? s.bankFloor
            : RiverSection.bankTop(this, s.geometrySegment, s.geometryParameter, x, z, s.water, raw);
        if (quantizer != null) {
            out.solidTopY = quantizer.solidTopY(s.height);
            if (Double.isFinite(s.bed)) out.bedY = quantizer.solidTopY(s.bed);
            if (Double.isFinite(s.water)) out.waterY = quantizer.waterTopY(s.water);
            if (Double.isFinite(detail.bank)) out.bankY = quantizer.solidTopY(detail.bank);
        }
        var exact = s.exactColumn;
        if (exact != null) {
            if (exact.materialOnly()) {
                if (quantizer == null || out.solidTopY == exact.solidTopY()) out.material = exact.material();
            } else if (exact.overridesPlacement()) {
                out.solidTopY = exact.solidTopY();
                out.bedY = exact.wet() == Round6Contracts.WetKind.DRY ? Round6Contracts.NO_Y : exact.solidTopY();
                out.waterY = exact.waterTopY();
                out.wet = exact.wet();
                out.material = exact.material();
            } else if (quantizer == null) {
                out.solidTopY = exact.solidTopY();
                out.bedY = exact.solidTopY();
                out.waterY = exact.waterTopY();
            } else if (out.solidTopY != exact.solidTopY() || out.waterY != exact.waterTopY()) {
                exact = null;
            }
            if (exact != null && exact.section() != null) {
                out.bankY = exact.section().bankY();
                if (rp.c4Hydraulics) detail.bank = out.bankY;
                out.valleyFloorY = exact.section().valleyFloorY();
                out.valleyHalfWidth = rp.c4Hydraulics
                    ? 0.5 * (exact.section().leftExtent() + exact.section().rightExtent())
                    : Math.max(exact.section().leftExtent(), exact.section().rightExtent());
            }
        }
        boolean unmeasuredSection = rp.c4Hydraulics && s.landform == BlockSample.CHANNEL
            && (exact == null || exact.section() == null);
        if (unmeasuredSection) {
            out.bankY = Round6Contracts.NO_Y;
            detail.bank = Double.NaN;
        }

        if (!facts.entries().isEmpty()) membershipIndex(facts).collect(x, z, detail.members);
        if (!facts.isEmpty() && s.lake >= 0) detail.members.insert(Round6Contracts.Membership.LAKE, s.lake);
        if (s.laidThickness > 0 && s.depositSource >= 0) {
            sampleBare(x, z, raw, detail.bare);
            double retained = Math.min(s.laidThickness, s.height - detail.bare.height);
            if (retained > 0) {
                out.retainedDeposit = retained;
                detail.depositSource = s.depositSource;
                detail.members.insert(Round6Contracts.Membership.DEPOSIT, s.depositSource);
            }
        }
        if (facts.isEmpty()) return;
        double primaryValley = Double.POSITIVE_INFINITY;
        for (int i = 0; i < detail.members.count(); i++) {
            var kind = detail.members.kind(i);
            double edge = detail.members.edge(i);
            if (kind == Round6Contracts.Membership.RELICT && (Double.isNaN(detail.relictEdge) || edge < detail.relictEdge)) {
                detail.relictEdge = edge;
            }
            if (kind != Round6Contracts.Membership.VALLEY || !(edge < primaryValley)) continue;
            LandformFacts.ValleyRun run = valley(facts.valleys(), detail.members.id(i));
            if (run == null) continue;
            primaryValley = edge;
            out.valley = run.kind();
            if (!unmeasuredSection && (exact == null || exact.section() == null)) out.valleyHalfWidth = detail.members.radius(i);
        }
        if ((exact == null || exact.section() == null) && quantizer != null
            && out.valley != Round6Contracts.Valley.NONE && Double.isFinite(detail.bank)) {
            out.valleyFloorY = quantizer.solidTopY(detail.bank);
        }
        detail.writeTo(out);
        if (s.geometrySegment >= 0 && s.stream == v.streamOf(s.geometrySegment)) {
            detail.geometrySegment = s.geometrySegment;
            detail.geometryParameter = s.geometryParameter;
            LandformFacts.ActivePiece piece = activePiece(facts.activePieces(), s.geometrySegment, s.geometryParameter);
            if (piece != null) {
                detail.activeReach = piece.reach();
                detail.basin = piece.basin();
                detail.outlet = piece.outlet();
                double t = (s.geometryParameter - piece.from()) / (piece.to() - piece.from());
                detail.station = piece.stationFrom() + t * (piece.stationTo() - piece.stationFrom());
            }
        }
    }

    private PointMembershipIndex membershipIndex(LandformFacts facts) {
        PointMembershipIndex index = membershipIndex;
        if (index != null) return index;
        synchronized (this) {
            if (membershipIndex != null) return membershipIndex;
            if (grant == Retired.INSTANCE) throw new IllegalStateException("Reader already closed");
            if (grant == null) return membershipIndex = new PointMembershipIndex(facts.entries(), 1 << 24);
            var owner = ((Grant) grant).owner;
            long reserved = actualPointIndexBytes(facts, true);
            owner.reserveRequired(POINT, reserved);
            try {
                index = new PointMembershipIndex(facts.entries(), 1 << 24);
            } finally {
                settle(owner, POINT, reserved, index == null ? 0 : index.bytes());
            }
            membershipIndex = index;
            return membershipIndex;
        }
    }

    private static LandformFacts.ValleyRun valley(java.util.List<LandformFacts.ValleyRun> runs, long id) {
        int lo = 0, hi = runs.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            var run = runs.get(mid);
            if (run.id() == id) return run;
            if (run.id() < id) lo = mid + 1;
            else hi = mid;
        }
        return null;
    }

    private static LandformFacts.ActivePiece activePiece(java.util.List<LandformFacts.ActivePiece> pieces, int segment, double t) {
        int lo = 0, hi = pieces.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            var piece = pieces.get(mid);
            if (piece.segment() < segment || piece.segment() == segment && piece.from() <= t) lo = mid + 1;
            else hi = mid;
        }
        if (lo == 0) return null;
        var piece = pieces.get(lo - 1);
        return piece.segment() == segment && t <= piece.to() ? piece : null;
    }

    private static Round6Contracts.WetKind wetKind(BlockSample sample) {
        if (!Double.isFinite(sample.water)) return Round6Contracts.WetKind.DRY;
        return switch (sample.landform) {
            case BlockSample.CHANNEL -> Round6Contracts.WetKind.RIVER;
            case BlockSample.LAKE -> Round6Contracts.WetKind.LAKE;
            case BlockSample.SEA -> Round6Contracts.WetKind.SEA;
            case BlockSample.OPEN_BRANCH -> Round6Contracts.WetKind.OPEN_BRANCH;
            case BlockSample.OXBOW -> Round6Contracts.WetKind.OXBOW;
            case BlockSample.WETLAND -> Round6Contracts.WetKind.WETLAND;
            default -> Round6Contracts.WetKind.DRY;
        };
    }

    private static Round6Contracts.Material pointMaterial(BlockSample sample) {
        return switch (sample.landform) {
            case BlockSample.CHANNEL, BlockSample.OPEN_BRANCH -> Round6Contracts.Material.BED_GRAVEL;
            case BlockSample.OXBOW -> Round6Contracts.Material.OXBOW_WETLAND;
            case BlockSample.WETLAND -> Double.isFinite(sample.water) ? Round6Contracts.Material.WETLAND_MUD
                : Round6Contracts.Material.OXBOW_WETLAND;
            case BlockSample.PALEOCHANNEL -> Round6Contracts.Material.DRY_PALEOCHANNEL;
            case BlockSample.TERRACE -> Round6Contracts.Material.TERRACE_GRAVEL;
            case BlockSample.FLOODPLAIN, BlockSample.DEPOSIT -> Round6Contracts.Material.ALLUVIAL_PLAIN;
            case BlockSample.WALL -> sample.cliffBand ? Round6Contracts.Material.BEDROCK_GORGE_WALL : Round6Contracts.Material.BASE;
            default -> Round6Contracts.Material.BASE;
        };
    }

    /** The nearest committed fine section covering this point, or null outside the stored spans. */
    public FineCorridor.Section fineSectionAt(double x, double z) {
        return FineCorridor.sectionAt(adaptiveFacts.fineCorridors(), x, z);
    }

    /**
     * True when the overlay decides block (x, z): an exact unattached hillslope, or a block over an owned raster node.
     */
    public boolean owned(int x, int z) {
        double u = (x - h.originX) * invSpacing;
        double v0 = (z - h.originZ) * invSpacing;
        int iu = (int) Math.floor(u);
        int iv = (int) Math.floor(v0);
        if (iu < 0 || iv < 0 || iu >= h.width || iv >= h.height) return unattachedAt(x, z);
        int tx = iu / StoredForm.TILE;
        int tz = iv / StoredForm.TILE;
        StoredForm.Tile t = tiles.tile(tx, tz);
        if (t == null) return unattachedAt(x, z);
        int nearest = ((int) Math.floor(v0 + 0.5) - (tz * StoredForm.TILE - StoredForm.APRON_LO)) * StoredForm.EDGE
            + ((int) Math.floor(u + 0.5) - (tx * StoredForm.TILE - StoredForm.APRON_LO));
        return (t.flags[nearest] & StoredForm.OWNED) != 0 || unattachedAt(x, z);
    }

    /**
     * True when every raster node nearest to a block of the half-open box is owned, so owned() holds for each of these
     * blocks. False decides nothing: a block can also be owned as an unattached hillslope. Blocks of one node are answered
     * together, and the check runs once per row of nodes.
     */
    public boolean ownsNodes(int x0, int z0, int x1, int z1, Runnable check) {
        int[] columns = new int[Math.max(0, x1 - x0)];
        int used = 0;
        for (int x = x0; x < x1; x++) {
            int column = apronIndex((x - h.originX) * invSpacing, h.width);
            if (column < 0) return false;
            if (used == 0 || columns[used - 1] != column) columns[used++] = column;
        }
        int previous = -1;
        for (int z = z0; z < z1; z++) {
            int row = apronIndex((z - h.originZ) * invSpacing, h.height);
            if (row < 0) return false;
            if (row == previous) continue;
            previous = row;
            check.run();
            int tx = -1;
            StoredForm.Tile tile = null;
            for (int i = 0; i < used; i++) {
                if (columns[i] / StoredForm.EDGE != tx) {
                    tx = columns[i] / StoredForm.EDGE;
                    tile = tiles.tile(tx, row / StoredForm.EDGE);
                }
                if (tile == null || (tile.flags[row % StoredForm.EDGE * StoredForm.EDGE + columns[i] % StoredForm.EDGE]
                        & StoredForm.OWNED) == 0) return false;
            }
        }
        return true;
    }

    /** The tile that owned() reads for a lattice coordinate, times EDGE, plus the nearest node in its apron. Negative outside. */
    private static int apronIndex(double node, int nodes) {
        int from = (int) Math.floor(node);
        if (from < 0 || from >= nodes) return -1;
        int tile = from / StoredForm.TILE;
        return tile * StoredForm.EDGE + (int) Math.floor(node + 0.5) - (tile * StoredForm.TILE - StoredForm.APRON_LO);
    }

    /**
     * The lake that the lattice alone gives block (x, z), or -1. In a form without channels, certified shores and block facts,
     * as that of a trial, sample() reports this lake whatever the base height.
     */
    public int latticeLakeAt(int x, int z) {
        int iu = (int) Math.floor((x - h.originX) * invSpacing);
        int iv = (int) Math.floor((z - h.originZ) * invSpacing);
        if (iu < 0 || iv < 0 || iu >= h.width || iv >= h.height) return -1;
        var tile = tiles.tile(iu / StoredForm.TILE, iv / StoredForm.TILE);
        return tile == null ? -1 : LakeColumns.lakeAt(this, x, z, tile);
    }

    /** Whether the ground of each column draws the shores of the lakes, the rule of a new landmass. */
    public boolean groundShores() {
        return LakeOutline.on(rp);
    }

    /** Incoming terrain for the same lake divide used by the glacier survey. */
    @FunctionalInterface
    public interface IceGround extends FilterMark.Divides {
        double height(int x, int z);

        @Override default FilterMark.Divide at(int x, int z, double level) {
            return FilterMark.Divide.on(height(x, z), level);
        }
    }

    /** The whole contact lake and three blocks of its margin. A different lake and the sea keep their plants. */
    public boolean iceLake(int x, int z, IceGround ground, RillPlan rills) {
        if (!rp.glaciers || !rp.gradedFills || v.glaciers == null || v.lakeCount == 0) return false;
        long[] lakes = iceLakes;
        if (lakes == null) iceLakes = lakes = iceContacts(ground, rills);
        if (lakes.length == 0 || groundShores() && !nearIceLake(x, z, lakes)) return false;
        var point = new BlockSample();
        sampleForPlacement(x, z, ground.height(x, z), point, true, rills, ground);
        if (!point.owned || point.landform == BlockSample.SEA || point.landform == BlockSample.DELTA_ARM) return false;
        if (point.landform == BlockSample.LAKE) return contact(lakes, point.lake);
        for (int i = 0; OFFSET_D[i] <= 3; ++i) {
            int u = x + OFFSET_X[i], w = z + OFFSET_Z[i];
            if (!FilterMark.lakePlacement(this, u, w, point)) continue;
            sampleForPlacement(u, w, ground.height(u, w), point, true, rills, ground);
            if (point.owned && point.landform == BlockSample.LAKE && contact(lakes, point.lake)) return true;
        }
        return false;
    }

    private static boolean contact(long[] lakes, int id) {
        return id >= 0 && (lakes[id >>> 6] & 1L << id) != 0;
    }

    // The union of LakeOutline's six-node stencils over the margin. In particular, a plant in
    // the sea or another valley need not compute terrain or compose any neighbouring column.
    private boolean nearIceLake(int x, int z, long[] lakes) {
        int left = Math.max(0, (int) Math.floor((x - 3 - h.originX) * invSpacing) - 2);
        int top = Math.max(0, (int) Math.floor((z - 3 - h.originZ) * invSpacing) - 2);
        int right = Math.min(h.width - 1, (int) Math.floor((x + 3 - h.originX) * invSpacing) + 3);
        int bottom = Math.min(h.height - 1, (int) Math.floor((z + 3 - h.originZ) * invSpacing) + 3);
        for (int b = top; b <= bottom; b += StoredForm.TILE - b % StoredForm.TILE) {
            for (int a = left; a <= right; a += StoredForm.TILE - a % StoredForm.TILE) {
                var tile = tiles.tile(a / StoredForm.TILE, b / StoredForm.TILE);
                if (tile == null || tile.lake == null) continue;
                int u = a % StoredForm.TILE, v = b % StoredForm.TILE;
                int nx = Math.min(right - a + 1, StoredForm.TILE - u);
                int nz = Math.min(bottom - b + 1, StoredForm.TILE - v);
                int first = (v + StoredForm.APRON_LO) * StoredForm.EDGE + u + StoredForm.APRON_LO;
                for (int j = 0; j < nz; j++, first += StoredForm.EDGE) {
                    for (int i = 0; i < nx; i++) if (contact(lakes, tile.lake[first + i] - 1)) return true;
                }
            }
        }
        return false;
    }

    // Subtract the runs of the next row from this one. Only exposed faces need a placement decision.
    private long[] iceContacts(IceGround ground, RillPlan rills) {
        long[] lakes = new long[Math.ceilDiv(v.lakeCount, 64)];
        long[] words = v.glaciers.words();
        int end = 2 * (int) words[0] + 1;
        var point = new BlockSample();
        for (int dz = -1; dz <= 1; dz += 2) {
            int next = 1;
            for (int i = 1; i < end; i += 2) {
                int x = (int) words[i] ^ Integer.MIN_VALUE, z = (int) (words[i] >> 32);
                int right = x + (int) (words[i + 1] >>> 32);
                if (dz < 0) {
                    markIceLake(lakes, x - 1, z, 1, 0, point, ground, rills);
                    markIceLake(lakes, right, z, -1, 0, point, ground, rills);
                }
                int row = z + dz;
                while (next < end && words[next] >> 32 < row) next += 2;
                while (next < end && words[next] >> 32 == row) {
                    int left = (int) words[next] ^ Integer.MIN_VALUE;
                    if (left >= right) break;
                    while (x < left) markIceLake(lakes, x++, row, 0, -dz, point, ground, rills);
                    x = Math.max(x, left + (int) (words[next + 1] >>> 32));
                    if (x >= right) break;
                    next += 2;
                }
                while (x < right) markIceLake(lakes, x++, row, 0, -dz, point, ground, rills);
            }
        }
        for (long bits : lakes) if (bits != 0) return lakes;
        return new long[0];
    }

    private void markIceLake(long[] lakes, int x, int z, int dx, int dz, BlockSample point, IceGround ground, RillPlan rills) {
        if (!FilterMark.lakePlacement(this, x, z, point)) return;
        if (rp.iceShores && GlacierIce.has(v.glaciers.at(x + dx, z + dz), GlacierIce.BARE)) return;
        sampleForPlacement(x, z, ground.height(x, z), point, true, rills, ground);
        if (point.owned && point.landform == BlockSample.LAKE && point.lake >= 0 && Double.isFinite(point.water)) {
            lakes[point.lake >>> 6] |= 1L << point.lake;
        }
    }

    boolean hasRefinedShore() {
        return adaptiveFacts.lakeShore() != null && !LakeOutline.on(rp);
    }

    /** The certified lake column of an older landmass at this place, or null. The outline of a new one asks the ground itself. */
    public LakeShoreRefinement.WetColumn shoreAt(int x, int z) {
        return hasRefinedShore() ? adaptiveFacts.lakeShore().at(x, z) : null;
    }

    public boolean hasBaseOverride(int x, int z) {
        return publishedBases != null && publishedBases.at(x, z) != null;
    }

    public int baseRawBits(int x, int z) {
        var page = publishedBases == null ? null : publishedBases.at(x, z);
        if (page == null) throw new IllegalArgumentException("No published base at this column");
        return page.bitsAt(x, z);
    }

    private double placementBase(int x, int z, double terrainBase) {
        if (publishedBases == null) return terrainBase;
        var page = publishedBases.at(x, z);
        return page == null ? terrainBase : Float.intBitsToFloat(page.bitsAt(x, z)) * publishedBases.units;
    }

    public BlockFacts.Column exactColumn(int x, int z) {
        var column = adaptiveFacts.blockFacts().column(x, z);
        if (column == null || v.deltas != null && v.deltas.covers(x, z, column, h.seaLevel)) return null;
        return owned(x, z) ? column : null;
    }

    public PointMaterialV2.Detail materialAt(int x, int z, int minY, int maxYExclusive, int solidTopY, int waterTopY,
                                             int[] cardinalTop) {
        return materialFor(exactColumn(x, z), minY, maxYExclusive, solidTopY, waterTopY, cardinalTop);
    }

    /** Check the entire dressing before face culling, without building a projection for the erosion pass. */
    public static boolean materialFits(BlockFacts.Column column, int minY, int maxYExclusive) {
        int top = column.solidTopY();
        if (top < minY || top >= maxYExclusive
            || column.waterTopY() != Round6Contracts.NO_Y && column.waterTopY() >= maxYExclusive) return false;
        // Column orders the layers and bounds every span above by the solid top. Depth supplies a missing layer only.
        if (column.layers().isEmpty()) {
            if (column.materialDepth() > 0 && (long) top - column.materialDepth() + 1 < minY) return false;
        } else if (column.layers().getFirst().bottomY() < minY) return false;
        for (int i = 0; i < column.faces().size(); i++) {
            if (column.faces().get(i).bottomY() < minY) return false;
        }
        return true;
    }

    /** Returns a material projection only for the accepted placement at this exact solid/water pair. */
    public static PointMaterialV2.Detail materialFor(BlockFacts.Column column, int minY, int maxYExclusive,
                                                      int solidTopY, int waterTopY, int[] cardinalTop) {
        if (column == null || solidTopY != column.solidTopY() || waterTopY != column.waterTopY()
            || !materialFits(column, minY, maxYExclusive)) return null;
        if (cardinalTop != null && cardinalTop.length != 4) throw new IllegalArgumentException("cardinal material contact");
        int code = PointMaterialV2.surfaceCode(column.material(), column.bareBedrock(), column.wet());
        if (code == Round6Contracts.Material.BASE.code && column.layers().isEmpty() && column.faces().isEmpty()) return null;
        var layers = new java.util.ArrayList<PointMaterialV2.Layer>();
        for (var layer : column.layers()) {
            layers.add(new PointMaterialV2.Layer(layer.bottomY(), layer.topY(), layer.material().code, layer.source()));
        }
        int depth = column.materialDepth();
        long source = column.materialSource();
        if (column.bareBedrock()) {
            depth = 1;
            source = column.geometrySource();
            layers.add(new PointMaterialV2.Layer(solidTopY, solidTopY, code, source));
        } else if (depth > 0 && layers.isEmpty()) {
            layers.add(new PointMaterialV2.Layer(solidTopY - depth + 1, solidTopY, code, source));
        }
        var faces = new java.util.ArrayList<PointMaterialV2.FaceSpan>();
        if (cardinalTop != null) for (var face : column.faces()) {
            int neighbor = cardinalTop[face.side()];
            if (neighbor == Round6Contracts.NO_Y || neighbor >= face.bottomY()) continue;
            faces.add(new PointMaterialV2.FaceSpan(PointMaterialV2.Side.values()[face.side()], face.bottomY(), face.topY(),
                face.material().code, face.source()));
        }
        try {
            PointMaterialV2.check(minY, maxYExclusive, solidTopY, layers, faces);
        } catch (IllegalArgumentException outsideDimension) {
            return null;
        }
        return new MaterialProjection(code, depth, source, java.util.List.copyOf(layers), java.util.List.copyOf(faces));
    }

    private record MaterialProjection(int surfaceCode, int surfaceDepth, long surfaceSource,
                                      java.util.List<PointMaterialV2.Layer> layers,
                                      java.util.List<PointMaterialV2.FaceSpan> faces) implements PointMaterialV2.Detail {
        @Override public int layerCount() { return layers.size(); }
        @Override public PointMaterialV2.Layer layer(int at) { return layers.get(at); }
        @Override public int faceSpanCount() { return faces.size(); }
        @Override public PointMaterialV2.FaceSpan faceSpan(int at) { return faces.get(at); }
    }

    /** Samples block (x, z) whose base height (the world's terrain before the correction) is {@code base}. */
    public void sample(int x, int z, double base, BlockSample out) {
        sampleWithoutBlockOverrides(x, z, base, out);
        applyBlockOverrides(x, z, base, out, null);
        applyDeltas(x, z, base, out);
    }

    /** As {@link #sample}, but the distance to the water and the river of a column below the sea are not looked for. */
    void sampleGround(int x, int z, double base, BlockSample out) {
        sample(x, z, base, out, false, null, true, true, false);
        applyBlockOverrides(x, z, base, out, null);
        applyDeltas(x, z, base, out);
    }

    /**
     * Whether the landmass only raises or lowers the ground in a rectangle of blocks, both ends included: no river comes near it, nor any
     * lake, plain, terrace, deposit or certified column. Ground whose base lies below the sea may be raised by less than its nodes say.
     *
     * @param change gets the least and the greatest change that a column can have there, blocks, not above and not below 0
     */
    boolean changesOnly(int minX, int minZ, int maxX, int maxZ, double[] change) {
        if (v.deltas != null || v.fans != null || adaptiveFacts.coverage() != null || adaptiveFacts.lakeShore() != null || !adaptiveFacts.blockFacts().isEmpty()) {
            return false;
        }
        int cell = ChannelVectors.INDEX_CELL;
        int lastX = Math.min(v.cellsX - 1, (int) Math.floor((maxX - v.indexOriginX) / cell));
        int lastZ = Math.min(v.cellsZ - 1, (int) Math.floor((maxZ - v.indexOriginZ) / cell));
        for (int cz = Math.max(0, (int) Math.floor((minZ - v.indexOriginZ) / cell)); cz <= lastZ; cz++) {
            for (int cx = Math.max(0, (int) Math.floor((minX - v.indexOriginX) / cell)); cx <= lastX; cx++) {
                int c = cz * v.cellsX + cx;
                if (v.cellStart[c] < v.cellStart[c + 1]) return false;
            }
        }
        int least = 0, most = 0;
        int lastU = Math.min(h.width - 1, (int) Math.floor((maxX - h.originX) * invSpacing));
        int lastV = Math.min(h.height - 1, (int) Math.floor((maxZ - h.originZ) * invSpacing));
        for (int iv = Math.max(0, (int) Math.floor((minZ - h.originZ) * invSpacing)); iv <= lastV; iv++) {
            for (int iu = Math.max(0, (int) Math.floor((minX - h.originX) * invSpacing)); iu <= lastU; iu++) {
                int tx = iu / StoredForm.TILE, tz = iv / StoredForm.TILE;
                var tile = tiles.tile(tx, tz);
                if (tile == null) continue;
                int first = (iv - 1 - tz * StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + iu - 1 - tx * StoredForm.TILE + StoredForm.APRON_LO;
                if (ColumnComposer.shaped(tile.support2 == null ? 0 : tile.support2[first], RasterStencil.footprintFlags(tile.flags, first))) return false;
                for (int b = 0; b < 4; b++) {
                    for (int at = first + b * StoredForm.EDGE, end = at + 4; at < end; at++) {
                        least = Math.min(least, tile.dz[at]);
                        most = Math.max(most, tile.dz[at]);
                    }
                }
            }
        }
        change[0] = RasterStencil.change(least, 1.0);
        change[1] = RasterStencil.change(most, 1.0);
        return true;
    }

    /**
     * Compose a published column. The post-filter shore certificate belongs to the coordinate, even when
     * the caller only has an unfiltered height. Return the effective base for the unencodable-floor path.
     * Preparation still uses sample with its own candidate base, and filter marks still precede refinement.
     */
    public double sampleForPlacement(int x, int z, double terrainBase, BlockSample out) {
        return sampleForPlacement(x, z, terrainBase, out, false);
    }

    public double sampleForPlacement(int x, int z, double terrainBase, BlockSample out, boolean snowy) {
        return sampleForPlacement(x, z, terrainBase, out, snowy, null);
    }

    public double sampleForPlacement(int x, int z, double terrainBase, BlockSample out, boolean snowy, RillPlan rills) {
        return sampleForPlacement(x, z, terrainBase, out, snowy, rills, FilterMark.Divide.NONE);
    }

    public double sampleForPlacement(int x, int z, double terrainBase, BlockSample out, boolean snowy, RillPlan rills,
                                     FilterMark.Divides divide) {
        return sampleForPlacement(x, z, terrainBase, out, snowy, rills, null, 0, divide);
    }

    double sampleForPlacement(int x, int z, double terrainBase, BlockSample out, boolean snowy, RillPlan rills,
                              TileChannels choices, int index, FilterMark.Divides divide) {
        var shore = shoreAt(x, z);
        double base = shore == null ? placementBase(x, z, terrainBase) : shore.base();
        ColumnComposer.sample(this, x, z, base, out, false, null, true, true, true,
            rp.valleySides && !snowy ? ShoreRead.SIDES : ShoreRead.RESOLVED, shore, rills, choices, index, divide);
        double ground = out.height;
        applyBlockOverrides(x, z, base, out, rills);
        applyDeltas(x, z, base, out);
        if (out.exactColumn != null && GeometryRows.enabled(rp)) GeometryRows.placeTread(out, ground, publishedBases == null ? 0 : publishedBases.units);
        if (out.basinCell >= 0) LakeSpill.finish(this, x, z, base, out);
        // A surveyed row can bring ground from below the water beside it.
        else if (out.openShore && !Double.isFinite(out.water)) LakeSpill.seal(this, base, out, out.outline.bank(rp), out.outline.lake + 1);
        return base;
    }

    /** The last step of a read. Water and new land lie over the ground whose class the column got before. */
    private void applyDeltas(int x, int z, double base, BlockSample out) {
        applyDeltas(x, z, base, out, false);
    }

    void applyDeltas(int x, int z, double base, BlockSample out, boolean marking) {
        if (v.deltas != null) v.deltas.apply(x, z, base, h.seaLevel, out);
        // Only a lift of unlocked sea floor can still change the erosion mask.
        if (marking && (out.absolute || out.landform != BlockSample.SEA)) return;
        if (!marking && v.table != null) RiverSection.finish(out);
        if (!marking && rp.softWaters && v.fans != null && out.owned && !out.atLake()
                && out.landform == BlockSample.CHANNEL) MouthSeam.hollow(this, x, z, base, out);
        if (rp.softWaters && v.fans != null && out.owned && Double.isFinite(out.water)
                && out.exactColumn == null && !out.atLake()
                && (out.landform == BlockSample.SEA || out.landform == BlockSample.DELTA_ARM
                    || out.landform == BlockSample.CHANNEL && v.deltas != null && out.deltaCell >= 0)) {
            v.fans.place(this, x, z, base, out);
        }
    }

    // Keep the first lookup for applyBlockOverrides. The winner is still the original
    // chord here, before a sill, front or bar borrows the section.
    boolean readBankSurvey(int x, int z, BlockSample out) {
        var row = adaptiveFacts.blockFacts().column(x, z, out);
        out.survey = row;
        out.shape |= ColumnComposer.SURVEYED;
        if (row == null || !row.overridesPlacement() || row.wet() != Round6Contracts.WetKind.DRY) return false;
        // Only a plain safety lift can move. A named bank, wall or tread is ground in its own right.
        if (row.geometrySource() != Round6Contracts.NO_KEY || row.section() != null
                || row.material() != Round6Contracts.Material.BASE || !row.faces().isEmpty() || !row.layers().isEmpty()) return true;
        int q = out.waterSegment;
        if (!RiverEdges.active(this, q)) return true;
        double width = out.channelWidth;
        double reach = RiverEdges.amplitude(width);
        double half = RiverSection.halfWidth(width, rp.minHalfWidth);
        if (reach <= 0 || Math.abs(RiverSection.offset(v, q, out.waterParameter, x, z)) < half - reach) return true;
        // Flooding a high bank exposes the next row to a bluff cut, even behind snow.
        if (row.solidTopY() >= Math.floor((float) effectiveLevel(q, out.waterParameter)) + 4) return true;
        out.shape |= ColumnComposer.MOVED_RIM;
        return false;
    }

    private void applyBlockOverrides(int x, int z, double base, BlockSample out, RillPlan rills) {
        if (out.owned && Double.isFinite(base)) {
            var exact = (out.shape & ColumnComposer.SURVEYED) != 0 ? out.survey : adaptiveFacts.blockFacts().column(x, z, out);
            if (SideSteps.cut(out) && BankContacts.place(this, x, z, base, exact, out, rills)) return;
            if (exact != null) {
                if (exact.overridesPlacement()) applyExact(base, out, exact);
                else if (!exact.materialOnly() || !Double.isFinite(out.water)) out.exactColumn = exact;
            }
        }
    }

    public void sampleWithoutBlockOverrides(int x, int z, double base, BlockSample out) {
        sample(x, z, base, out, false, null, true, true);
    }

    private void applyExact(double base, BlockSample out, BlockFacts.Column exact) {
        int top = exact.solidTopY();
        if (rp.softWaters && exact.wet() == Round6Contracts.WetKind.DRY) {
            if (out.landform == BlockSample.CHANNEL && (out.shape & ColumnComposer.MOVED_RIM) != 0) return;
            // The survey still owns the dry column. The moved water owns its minimum top.
            double seal = out.landform == BlockSample.CHANNEL ? out.water : out.seal;
            if (seal > top) top = Math.max(top, (int) Math.floor((float) seal));
        }
        out.exactColumn = top == exact.solidTopY() ? exact : null;
        if ((int) out.height != top) {
            out.height = top;
            out.absolute = true;
        }
        out.correction = out.height - base;
        if (exact.wet() == Round6Contracts.WetKind.DRY) {
            if (exact.material() == Round6Contracts.Material.OXBOW_WETLAND) out.landform = BlockSample.WETLAND;
            else if (Double.isFinite(out.water) && out.landform != BlockSample.WETLAND) out.landform = BlockSample.NONE;
            out.water = out.bed = Double.NaN;
            if (rp.c4Hydraulics) {
                out.lake = -1;
                switch (exact.material()) {
                    case TERRACE_GRAVEL -> {
                        out.landform = BlockSample.TERRACE;
                        resetOtherShape(out);
                        out.terraceLevel = treadLevel(exact.geometrySource());
                    }
                    case DRY_PALEOCHANNEL, OXBOW_WETLAND -> {
                        out.landform = exact.material() == Round6Contracts.Material.DRY_PALEOCHANNEL
                            ? BlockSample.PALEOCHANNEL : BlockSample.WETLAND;
                        resetOtherShape(out);
                        out.relict = relictIndex(exact.geometrySource());
                    }
                    default -> { }
                }
            }
            return;
        }
        if (!Double.isFinite(out.water) || Math.floor(out.water) != exact.waterTopY() || out.water <= out.height) {
            out.water = exact.waterTopY();
        }
        out.bed = out.height;
        out.absolute = true;
        out.landform = switch (exact.wet()) {
            case RIVER -> BlockSample.CHANNEL;
            case LAKE -> BlockSample.LAKE;
            case SEA -> BlockSample.SEA;
            case OPEN_BRANCH -> BlockSample.OPEN_BRANCH;
            case OXBOW -> BlockSample.OXBOW;
            case WETLAND -> BlockSample.WETLAND;
            case DRY -> throw new IllegalStateException("dry exact block has no wet mark");
        };
        if (rp.c4Hydraulics && (exact.wet() == Round6Contracts.WetKind.OPEN_BRANCH
                || exact.wet() == Round6Contracts.WetKind.OXBOW || exact.wet() == Round6Contracts.WetKind.WETLAND)) {
            resetOtherShape(out);
            out.lake = -1;
            out.relict = relictIndex(exact.geometrySource());
        }
    }

    private static void resetOtherShape(BlockSample out) {
        out.stream = out.entrenched = out.relict = out.geometrySegment = -1;
        out.terraceLevel = 0;
        out.cliffBand = false;
        out.sideCut = 0.0;
    }

    private int relictIndex(long id) {
        var rows = adaptiveFacts.landformFacts().relicts();
        int from = 0, to = rows.size();
        while (from < to) {
            int mid = (from + to) >>> 1;
            long key = rows.get(mid).id();
            if (key == id) return mid;
            if (key < id) from = mid + 1;
            else to = mid;
        }
        return -1;
    }

    private byte treadLevel(long id) {
        var rows = adaptiveFacts.landformFacts().treads();
        int from = 0, to = rows.size();
        while (from < to) {
            int mid = (from + to) >>> 1;
            var tread = rows.get(mid);
            if (tread.surface() == id) return (byte) tread.level();
            if (tread.surface() < id) from = mid + 1;
            else to = mid;
        }
        return 0;
    }

    /** The baseline filter marks are made before the certified post-filter shore is available. */
    public void sampleBeforeShore(int x, int z, double base, BlockSample out) {
        ColumnComposer.sample(this, x, z, base, out, false, null, true, true, true, ShoreRead.BEFORE, null);
        applyDeltas(x, z, base, out);
    }

    /** A classification probe with an approximate base. Certified wet columns supply their own base. */
    public void sampleForClassification(int x, int z, double fallbackBase, BlockSample out) {
        sampleForPlacement(x, z, fallbackBase, out);
    }

    /** The bare pass excludes ocean shoals, surviving land deposits and the sea-stays-sea cap. */
    void sampleBare(int x, int z, double base, BlockSample out) {
        sample(x, z, base, out, true, null, true, false);
    }

    /** The lab gate reads the state of the actual sampled support before classifying ocean contributions. */
    static final class ShoreTrace {
        StoredForm.Tile tile;
        int firstRow;
        boolean coastal, raised, oceanExcluded, floorUsed;
        double dz;
    }

    /** Kept under this name because the island measurements outside the repository look it up reflectively. */
    static double writeSupport(StoredForm.Tile tile, int nearest, double offsetX, double offsetZ) {
        return RasterStencil.writeSupport(tile, nearest, offsetX, offsetZ);
    }

    /** Cheap upper bound before requesting a filtered base. The bare pass can only reduce this depth. */
    boolean supportsDeposit(int x, int z, BlockSample scratch) {
        double u = (x - h.originX) * invSpacing, v = (z - h.originZ) * invSpacing;
        int iu = (int) Math.floor(u), iv = (int) Math.floor(v);
        if (iu < 0 || iv < 0 || iu >= h.width || iv >= h.height) return false;
        int tx = iu / StoredForm.TILE, tz = iv / StoredForm.TILE;
        var tile = tiles.tile(tx, tz);
        if (tile == null || tile.landLaid == null) return false;
        int ox = tx * StoredForm.TILE - StoredForm.APRON_LO, oz = tz * StoredForm.TILE - StoredForm.APRON_LO;
        int nx = (int) Math.floor(u + 0.5), nz = (int) Math.floor(v + 0.5);
        int nearest = (nz - oz) * StoredForm.EDGE + nx - ox;
        double support = RasterStencil.support(rp, tile, nearest, u - nx, v - nz);
        if (support <= 0) return false;
        CubicBSpline.weights(u - iu, scratch.wu);
        CubicBSpline.weights(v - iv, scratch.wv);
        scratch.laidThickness = 0;
        int first = (iv - 1 - oz) * StoredForm.EDGE + iu - 1 - ox;
        RasterStencil.measureDeposit(tile, h.width, first, iu, iv, support, scratch);
        return scratch.laidThickness >= 1.0;
    }

    void sampleWithShoreTrace(int x, int z, double base, BlockSample out, ShoreTrace trace) {
        trace.coastal = false;
        trace.dz = 0.0;
        sample(x, z, base, out, false, trace, true, false);
    }

    void sampleWithoutTerraces(int x, int z, double base, BlockSample out) {
        sample(x, z, base, out, false, null, false, false);
    }

    /** Certification consumes ownership, ground height and wet level from an unjoined form. */
    void sampleForSpill(int x, int z, double base, BlockSample out) {
        sampleForSpill(x, z, base, out, true);
    }

    void sampleForSpill(int x, int z, double base, BlockSample out, boolean withTerraces) {
        sample(x, z, base, out, false, null, withTerraces, false, false);
    }

    private void sample(int x, int z, double base, BlockSample out, boolean bare, ShoreTrace trace,
                        boolean withTerraces, boolean withJoins) {
        sample(x, z, base, out, bare, trace, withTerraces, withJoins, true);
    }

    private void sample(int x, int z, double base, BlockSample out, boolean bare, ShoreTrace trace,
                        boolean withTerraces, boolean withJoins, boolean waterDistance) {
        ColumnComposer.sample(this, x, z, base, out, bare, trace, withTerraces, withJoins, waterDistance, ShoreRead.CHECK_BASE, null);
    }

    /**
     * Revision 5a. How far a valley side at block (x, z) stands as a cliff, 0 (a soil slope) .. 1 (a cliff behind a talus
     * apron): the B-spline of the stored rock values, as {@link #sample} uses it. 0 outside the stored tiles. For the
     * world's surface rules and for audits; one tile fetch.
     */
    public double sideHardness(int x, int z) {
        double u = (x - h.originX) * invSpacing;
        double v0 = (z - h.originZ) * invSpacing;
        int iu = (int) Math.floor(u);
        int iv = (int) Math.floor(v0);
        if (iu < 0 || iv < 0 || iu >= h.width || iv >= h.height) return 0.0;
        int tx = iu / StoredForm.TILE;
        int tz = iv / StoredForm.TILE;
        StoredForm.Tile t = tiles.tile(tx, tz);
        if (t == null || t.rock == null) return 0.0;
        double[] wu = new double[4];
        double[] wv = new double[4];
        CubicBSpline.weights(u - iu, wu);
        CubicBSpline.weights(v0 - iv, wv);
        int firstRow = (iv - 1 - (tz * StoredForm.TILE - StoredForm.APRON_LO)) * StoredForm.EDGE + (iu - 1 - (tx * StoredForm.TILE - StoredForm.APRON_LO));
        return RasterStencil.hardness(t, firstRow, wu, wv);
    }

    /**
     * Water inside the square of blocks [minX, maxX] x [minZ, maxZ] (inclusive), for previews where one pixel covers many
     * blocks: a channel counts when its wetted band (half-width max(w / 2, minHalfWidth)) comes within reach of the square,
     * a lake when one of its nodes lies within 1.5 spacings of the square (conservative), or a certified wet column is inside
     * it. A preview pixel covering the world square [x0, x1) x [z0, z1) in fractional
     * block coordinates asks footprint(floor(x0), floor(z0), ceil(x1) - 1, ceil(z1) - 1); a single fractional point (x, z)
     * is the block sample(floor(x), floor(z)).
     */
    public void footprint(int minX, int minZ, int maxX, int maxZ, WaterFootprint out) {
        ReaderFootprint.read(this, minX, minZ, maxX, maxZ, out);
    }

    static double segmentToBox(double x0, double z0, double x1, double z1, double minX, double minZ, double maxX, double maxZ) {
        return ReaderFootprint.segmentToBox(x0, z0, x1, z1, minX, minZ, maxX, maxZ);
    }

    /** True when some block of the rectangle (inclusive block coordinates) is owned. */
    public boolean touches(int minX, int minZ, int maxX, int maxZ) {
        return ReaderFootprint.touches(this, minX, minZ, maxX, maxZ);
    }
}
