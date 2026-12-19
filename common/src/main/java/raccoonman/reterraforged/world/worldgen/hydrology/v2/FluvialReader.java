package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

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
    /**
     * Revision 4's rules (sideReach 0): distance from a channel's wetted edge within which every segment gives a bank floor,
     * taken at its level one block upstream: a cell's projection moves at most one block between 4-neighbours, so a dry cell
     * beside a wetted one is never below that cell's water, on steep reaches as well. Revision 5a has the ring instead.
     */
    private static final double RING_BLOCKS = 1.5;
    /** A FILLED corner less than this above a lake's level counts as that lake's surface in the outline, blocks. */
    private static final double FLAT_AT_LEVEL = 0.5;
    /** Block offsets within 16 blocks, sorted by distance, then z, then x: the first four are the 4-neighbours. */
    private static final int[] OFFSET_X;
    private static final int[] OFFSET_Z;
    private static final double[] OFFSET_D;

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

    private final StoredForm.Header h;
    private final TileSource tiles;
    private final ChannelVectors v;
    private final ReadParameters rp;
    private final double invSpacing;
    private final boolean sections;
    /** The bank and bend calculations use the same vertex arcs. */
    private final BendRuns runs;
    // A tile-backed reader may memoize one decision per potential lake head.
    // Neither these decisions nor either profile depends on tile visitation order.
    private final Outlet[] pending;
    private final ShorePatch[] shorePatches;
    private final double[] arcAt;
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
    private final int[] streamAt;
    private final int[] sampleStart;
    private final double[] sampleStep;
    private final double[] levelSum;
    /** Revision 5a: per segment (by its first vertex) a level no reference level of a block projecting onto it lies below:
     * the level of the cell at the downstream end of the longest window (levels never rise downstream). */
    private final double[] sideLow;
    /** Amendment 3: how much longer, blocks, a wider segment's bench or cap must be for the side to read it. */
    static final double WIDER_STEP = 2.0;
    /** Amendment 3: per segment (by its first vertex) the distance from its line within which a block can have a 4-neighbour
     * the segment wets: its larger end half-width + RING_REACH. */
    private final double[] ringBand;
    /** Derived from the channel index. A cell can use gorge geometry only with an indexed gorge segment. */
    private final boolean[] gorgeCells;
    /** Revision 5c: per vertex the kind of its stream (ChannelVectors.KIND_*), null when the vectors hold no relict reach;
     * per vertex whether its stream is a dry relict reach (a paleochannel, or a wetland without water), null when none is. */
    private final byte[] kindAt;
    private final boolean[] dryAt;
    /** Revision 5c: per vertex the bend of its stream there, -1 .. 1 (curvature x width / BEND_FULL, positive where the line
     * turns toward the side on which {@code ex * dz - ez * dx} is positive), smoothed over two widths of line either way;
     * null when bendAsymmetry is 0. */
    private final double[] bendAt;
    /** Curvature x width from which a bend counts in full (a radius of four widths). */
    static final double BEND_FULL = 0.25;
    /** Share by which the side's line is flattened on the inner bank of a full bend. */
    static final double BEND_SLIP = 0.6;
    /** The lake strip (lakeStrip above 0): channel water more than this far below a lake's level dries the lake cells beside it. */
    static final double LAKE_STRIP_DROP = 1.0;

    // A reader's tiles, adaptive facts and membership index never enter this cache.
    private final Derived derived;
    record Derived(double[] parameters, BendRuns runs, int[] streamAt, int[] sampleStart, double[] sampleStep,
                   double[] levelSum, double[] levelCorrection, double[] sideLow, double[] ringBand, boolean[] gorgeCells,
                   byte[] kindAt, boolean[] dryAt, double[] bendAt, double[] sectionStart, double[] sectionEnd) {
        long bytes() {
            // arcAt aliases runs.arcAt, water belongs to the vectors.
            return 144 + 96 + doubles(parameters) + doubles(runs.dropChange) + doubles(levelCorrection)
                + doubles(runs.arcAt) + ints(runs.runFrom) + ints(runs.runsOfStream)
                + doubles(runs.runStart) + doubles(runs.runEnd) + doubles(runs.runLevel) + doubles(runs.runDrop)
                + ints(streamAt) + ints(sampleStart) + doubles(sampleStep) + doubles(levelSum) + doubles(sideLow)
                + doubles(ringBand) + (gorgeCells == null ? 0 : AdaptiveLeaves.arrayBytes(gorgeCells.length))
                + (kindAt == null ? 0 : AdaptiveLeaves.arrayBytes(kindAt.length))
                + (dryAt == null ? 0 : AdaptiveLeaves.arrayBytes(dryAt.length)) + doubles(bendAt) + doubles(sectionStart) + doubles(sectionEnd);
        }

        private static long ints(int[] a) { return AdaptiveLeaves.arrayBytes(4L * a.length); }
        private static long doubles(double[] a) { return a == null ? 0 : AdaptiveLeaves.arrayBytes(8L * a.length); }
    }

    // asMap omits optional signed zeroes. Freeze every field for exact comparison.
    private static double[] parameters(ReadParameters r) {
        return new double[]{r.freeboard, r.bankBlendWidths, r.minBankBlocks, r.minHalfWidth, r.edgeDepth,
            r.floorDetailKeep, r.floorHollowDepth, r.landAboveSea, r.lakeMinWeight, r.lakeShoreFall, r.lakeShoreReach,
            r.waterSearch, r.sideReach, r.sideBankSlope, r.sideWallSlope, r.sideRadius, r.sideBenchFrom, r.sideBenchWidths,
            r.sideClimb, r.sideApron, r.leveeSlope, r.levelWindow, r.bendInherit, r.bendAsymmetry, r.lakeStrip,
            r.sameLakeInletBed ? 1 : 0, r.localBankFreeboard ? 1 : 0, r.c4Hydraulics ? 1 : 0,
            r.confinedTerrainWrites ? 1 : 0, r.riserWidth, r.cliffBands, r.layerThickness, r.cliffSlope, r.talusSlope};
    }

    Derived derived() { return derived; }
    public long derivedBytes() {
        long bytes = derived.bytes();
        if (shorePatches != null) bytes += ShorePatch.BYTES;
        if (pending != null) {
            bytes += AdaptiveLeaves.arrayBytes(8L * pending.length);
            for (Outlet head : pending) if (head != null) bytes += Outlet.bytes(head.sum == null ? 0 : head.sum.length);
        }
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

    // A grant follows a single Derived identity. The reader cache holds one reference of its own.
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
            DryBankCut.MODE == DryBankCut.SECTION, building)
            + AdaptiveLeaves.arrayBytes(8L * max) + max * (Outlet.bytes(1) + 8L) + ShorePatch.BYTES;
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
            if (vectors.kind != null && (vectors.kind[s] == ChannelVectors.KIND_PALEOCHANNEL
                    || vectors.kind[s] == ChannelVectors.KIND_WETLAND && end > first && !(vectors.depth[first] > 0.0f))) {
                dry = true;
            }
            // Before the header and bends are available, bound only streams
            // which could have both a lake head and a downstream bend.
            boolean candidate = deferred && interior > 0 && possibleOutlet(read, vectors, s);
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
        return shore + outlets + readerCapacity(vectors.x.length, vectors.streamCount, runs, samples, vectors.cellStart.length - 1, correction,
            vectors.readerCache != null, vectors.kind != null, dry, sides, sides && read.bendAsymmetry > 0,
            vectors.shoulder != null, sides && DryBankCut.MODE == DryBankCut.SECTION && DryBankCut.applies(vectors), building);
    }

    private static long readerCapacity(int vertices, int streams, int runs, int samples, int cells, boolean correction,
            boolean keyed, boolean kinds, boolean dry, boolean sides, boolean bends, boolean gorges, boolean sections, boolean building) {
        // All counts are int array lengths. Even the sum at the representation ceilings fits in long.
        long vertex = AdaptiveLeaves.arrayBytes(8L * vertices);
        long run = AdaptiveLeaves.arrayBytes(8L * runs);
        long starts = AdaptiveLeaves.arrayBytes(4L * Math.addExact(streams, 1));
        long bytes = 192 + 144 + 96 + (keyed ? AdaptiveLeaves.arrayBytes(34L * Double.BYTES) : 0)
            + 2 * vertex + 2 * AdaptiveLeaves.arrayBytes(4L * vertices) + 2 * starts + 4 * run
            + AdaptiveLeaves.arrayBytes(8L * streams) + AdaptiveLeaves.arrayBytes(8L * samples)
            + (sides ? vertex : AdaptiveLeaves.arrayBytes(0)) + (bends ? vertex : 0)
            + (sections ? 2 * vertex : 0) + (gorges ? AdaptiveLeaves.arrayBytes(cells) : 0)
            + (kinds ? AdaptiveLeaves.arrayBytes(vertices) : 0) + (dry ? AdaptiveLeaves.arrayBytes(vertices) : 0);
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

    private final AdaptiveFacts adaptiveFacts;
    private volatile PointMembershipIndex membershipIndex;
    private final LakeShoreRefinement refinedShore;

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

    /** Verification already owns both construction peaks. Do not install a new
     * derivative in the source cache beyond the enclosing verification grant. */
    public static FluvialReader forVerification(StoredForm form) {
        return new FluvialReader(form.header, form.source(), form.vectors, form.adaptiveFacts(),
            lookup(form.header, form.source(), form.vectors), false);
    }

    /** Binds the same stored facts when raster tiles are loaded on demand. */
    public static FluvialReader fromStored(StoredForm.Header header, TileSource tiles, ChannelVectors vectors, AdaptiveFacts facts) {
        facts.requireCompatible(header, vectors);
        return new FluvialReader(header, tiles, vectors, facts);
    }

    private static Derived lookup(StoredForm.Header header, TileSource tiles, ChannelVectors vectors) {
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
                          Derived shared, boolean deferred) {
        if (deferred) checkParameters(header.read, null);
        this.adaptiveFacts = adaptiveFacts;
        this.refinedShore = adaptiveFacts.lakeShore();
        this.h = header;
        this.tiles = tiles;
        this.v = vectors;
        this.rp = header.read;
        this.invSpacing = 1.0 / header.spacing;
        // Only readers bound to a tile source. The solver's materialized
        // forms use the scalar path and never acquire a spatial cache.
        shorePatches = deferred ? ShorePatch.create() : null;
        this.sections = DryBankCut.MODE == DryBankCut.SECTION && DryBankCut.applies(vectors);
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
                boolean none = kd == ChannelVectors.KIND_PALEOCHANNEL || (kd == ChannelVectors.KIND_WETLAND && b > a && !(vectors.depth[a] > 0.0f));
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
        runs = bendRuns(rp, v.start, v.x, v.z, v.water, v.width, outlets);
        arcAt = runs.arcAt;
        streamAt = new int[n];
        sampleStart = new int[vectors.streamCount + 1];
        sampleStep = new double[vectors.streamCount];
        sideLow = new double[n];
        int samples = rp.sideReach > 0.0 ? indexSamples() : 0;
        pending = deferred ? pendingOutlets() : null;
        double[] correction = samples > 0 && runs.dropChange != null ? new double[samples] : null;
        levelSum = new double[samples];
        if (samples > 0) levelSums(correction);
        ringBand = new double[rp.sideReach > 0.0 ? n : 0];
        for (int q = 0; q + 1 < ringBand.length; q++) ringBand[q] = Math.max(0.5 * Math.max(v.width[q], v.width[q + 1]), rp.minHalfWidth) + RING_REACH;
        bendAt = rp.bendAsymmetry > 0.0 && rp.sideReach > 0.0 ? bends() : null;
        gorgeCells = indexGorges();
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
        derived = new Derived(key, runs, streamAt, sampleStart, sampleStep, levelSum, correction, sideLow, ringBand,
            gorgeCells, kindAt, dryAt, bendAt, sectionStart, sectionEnd);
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
    private double bank(int q, double t, int x, int z) {
        double k = bendAt[q] + t * (bendAt[q + 1] - bendAt[q]);
        if (k == 0.0) return 0.0;
        double ex = (double) v.x[q + 1] - v.x[q];
        double ez = (double) v.z[q + 1] - v.z[q];
        double dx = x - (v.x[q] + t * ex);
        double dz = z - (v.z[q] + t * ez);
        double c = ex * dz - ez * dx;
        return c == 0.0 ? 0.0 : (c > 0.0 ? -k : k) * rp.bendAsymmetry;
    }

    /**
     * Revision 5c, the lake strip. True when a channel wets block (x, z) or a block within lakeStrip of it at a level more
     * than LAKE_STRIP_DROP below {@code level}: the lake cell is then not drawn as lake.
     */
    private boolean lowerChannelNear(int x, int z, double level, BlockSample out) {
        if (!channelBandNear(x, z)) return false;
        double limit = level - LAKE_STRIP_DROP;
        double own = channelWater(x, z, out, true);
        if (own > Double.NEGATIVE_INFINITY && own < limit) return true;
        for (int k = 0; k < OFFSET_D.length && OFFSET_D[k] <= rp.lakeStrip; k++) {
            double wl = channelWater(x + OFFSET_X[k], z + OFFSET_Z[k], out, true);
            if (wl > Double.NEGATIVE_INFINITY && wl < limit) return true;
        }
        return false;
    }

    /**
     * The lake still owns its level and mask. Where an admitted same-level inlet overlaps that lake, its
     * existing wetted profile can lower the lake bed. The end cap fades within the original band.
     */
    private double sameLakeInletBed(int x, int z, int lake, double level, double bed, StoredForm.Tile tile) {
        int cx = (int) Math.floor((x - v.indexOriginX) / ChannelVectors.INDEX_CELL);
        int cz = (int) Math.floor((z - v.indexOriginZ) / ChannelVectors.INDEX_CELL);
        if (cx < 0 || cz < 0 || cx >= v.cellsX || cz >= v.cellsZ) return bed;
        int cell = cz * v.cellsX + cx;
        for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
            int q = v.cellSegment[k];
            int stream = streamAt[q];
            if (v.end[stream] != ChannelVectors.END_LAKE || v.receiving[stream] >= 0
                    || (v.kind != null && v.kind[stream] != ChannelVectors.KIND_ACTIVE)
                    || v.water[q] != level || v.water[q + 1] != level) continue;
            int last = v.start[stream + 1] - 1;
            double rx = (double) x - v.x[last], rz = (double) z - v.z[last];
            double reach = Math.max(v.width[last], 2.0 * rp.minHalfWidth);
            if (v.water[last] != level || !rp.c4Hydraulics && rx * rx + rz * rz > reach * reach) continue;
            double t = parameterOn(q, x, z);
            if (rp.c4Hydraulics && arcAt[last] - (arcAt[q] + t * (arcAt[q + 1] - arcAt[q])) > 48.0 + reach) continue;
            double dx = v.x[q] + t * (v.x[q + 1] - v.x[q]) - x;
            double dz = v.z[q] + t * (v.z[q + 1] - v.z[q]) - z;
            double width = v.width[q] + t * (v.width[q + 1] - v.width[q]);
            double half = Math.max(rp.minHalfWidth, 0.5 * width);
            double r2 = (dx * dx + dz * dz) / (half * half);
            if (r2 >= 1.0 || effectiveLevel(q, t) != level
                    || lakeAt(Math.round(v.x[last]), Math.round(v.z[last]), tile) != lake) continue;
            double depth = v.depth[q] + t * (v.depth[q + 1] - v.depth[q]);
            double edge = Math.min(rp.edgeDepth, depth);
            bed = Math.min(bed, level - (edge + (depth - edge) * (1.0 - r2 * r2)));
        }
        return bed;
    }

    /** A lower channel may be indexed only in a cell reached by a neighbouring strip sample. */
    private boolean channelBandNear(int x, int z) {
        double dx = x - v.indexOriginX;
        double dz = z - v.indexOriginZ;
        double strip = rp.lakeStrip;
        int cell = ChannelVectors.INDEX_CELL;
        int minX = Math.max(0, (int) Math.floor((dx - strip) / cell));
        int maxX = Math.min(v.cellsX - 1, (int) Math.floor((dx + strip) / cell));
        int minZ = Math.max(0, (int) Math.floor((dz - strip) / cell));
        int maxZ = Math.min(v.cellsZ - 1, (int) Math.floor((dz + strip) / cell));
        for (int cz = minZ; cz <= maxZ; cz++) {
            for (int cx = minX; cx <= maxX; cx++) {
                int c = cz * v.cellsX + cx;
                for (int k = v.cellStart[c], e = v.cellStart[c + 1]; k < e; k++) {
                    int q = v.cellSegment[k];
                    if (dryAt != null && dryAt[q]) continue;
                    double x0 = v.x[q];
                    double z0 = v.z[q];
                    double ex = v.x[q + 1] - x0;
                    double ez = v.z[q + 1] - z0;
                    double len2 = ex * ex + ez * ez;
                    double t = len2 > 0.0 ? Math.max(0.0, Math.min(1.0, ((x - x0) * ex + (z - z0) * ez) / len2)) : 0.0;
                    double px = x0 + t * ex - x;
                    double pz = z0 + t * ez - z;
                    double halfWidth = Math.max(0.5 * Math.max(v.width[q], v.width[q + 1]), rp.minHalfWidth);
                    if (Math.sqrt(px * px + pz * pz) - halfWidth < strip + 1.0) return true;
                }
            }
        }
        return false;
    }

    /** Ordinary reads use the historical padded AABB's cells. The lake-strip search uses the full packed index. */
    private boolean inOrdinaryCell(int q, int cx, int cz) {
        if (rp.lakeStrip <= 0.0 || rp.waterSearch >= rp.lakeStrip) return true;
        double w = Math.max(v.width[q], v.width[q + 1]);
        double halfWidth = Math.max(0.5 * w, rp.minHalfWidth);
        double reach = ChannelVectors.bankReach(rp, w, halfWidth);
        if (!(halfWidth + rp.lakeStrip > reach)) return true;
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
            && key[27] == (rp.c4Hydraulics ? 1 : 0) && key[28] == (rp.confinedTerrainWrites ? 1 : 0);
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
    private int streamOf(int q) {
        return levelSum != null && levelSum.length != 0 ? streamAt[q] : v.streamOf(q);
    }

    // Keep both endpoints: the float difference in the level formula
    // need not reproduce the next segment's start bit for bit.
    private double sectionLevel(int q, double t) {
        if (derived.sectionStart != null &&
            Double.doubleToRawLongBits(runs.bendInherit) == Double.doubleToRawLongBits(rp.bendInherit)) {
            if (Double.doubleToRawLongBits(t) == 0L) return withLip(q, t, derived.sectionStart[q]);
            if (t == 1.0) return withLip(q, t, derived.sectionEnd[q]);
        }
        return effectiveLevel(q, t);
    }

    private double effectiveLevel(int q, double t) {
        return withLip(q, t, runs.effectiveLevel(streamOf(q), q, t, rp.bendInherit));
    }

    private double withLip(int q, double t, double ordinary) {
        if (pending == null) return ordinary;
        int s = streamOf(q);
        Outlet head = pending[s];
        if (head == null || q >= head.turn) return ordinary;
        double kept = v.water[q] + t * (v.water[q + 1] - v.water[q]);
        return selectLevel(s, head, ordinary, kept);
    }

    private double selectLevel(int stream, Outlet head, double ordinary, double kept) {
        if (Double.doubleToRawLongBits(ordinary) == Double.doubleToRawLongBits(kept)) return ordinary;
        return isOutlet(stream, head) ? kept : ordinary;
    }

    private boolean isOutlet(int stream, Outlet head) {
        Boolean decided = head.confirmed;
        if (decided != null) return decided;
        synchronized (head) {
            // Never cache a failed tile read as a negative answer.
            if (head.confirmed == null) head.confirmed = outletAt(h, tiles, v, stream);
            return head.confirmed;
        }
    }

    // An earlier dry candidate can project onto a lake's approach even
    // when a later segment wets this very block. Before the first unresolved
    // side in a cell, rule out that otherwise entirely unused dependency.
    private boolean wetAhead(int x, int z, int cx, int cz, int from, int end) {
        for (int k = from; k < end; k++) {
            int q = v.cellSegment[k];
            if (!inOrdinaryCell(q, cx, cz) || dryAt != null && dryAt[q]) continue;
            double ex = (double) v.x[q + 1] - v.x[q], ez = (double) v.z[q + 1] - v.z[q];
            double t = projectionT(x - (double) v.x[q], z - (double) v.z[q], ex, ez, ex * ex + ez * ez);
            double dx = v.x[q] + t * ex - x, dz = v.z[q] + t * ez - z;
            double w = v.width[q] + t * (v.width[q + 1] - v.width[q]);
            double half = Math.max(0.5 * w, rp.minHalfWidth);
            if (Math.sqrt(dx * dx + dz * dz) / half < 1.0) return true;
        }
        return false;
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
            double at = arcAt[q] + t * (arcAt[q + 1] - arcAt[q]);
            int last = runsOfStream[stream + 1];
            for (int r = runFrom[q]; r < last; r++) {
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
            int q = a;
            for (int c = 0; c < cells; c++) {
                double mid = (c + 0.5) * step;
                while (q < b - 1 && arcAt[q + 1] <= mid) q++;
                double len = arcAt[q + 1] - arcAt[q];
                double t = len > 0.0 ? Math.max(0.0, Math.min(1.0, (mid - arcAt[q]) / len)) : 0.0;
                double original = runs.level(s, q, t, rp.bendInherit, null);
                sum[first + c + 1] = sum[first + c] + original * step;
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

    private double sideBound(double[] sum, int first, int cells, double step, int k) {
        if (!(step > 0.0)) return Double.NEGATIVE_INFINITY;
        double zone = Math.max(rp.bankBlendWidths * Math.max(v.width[k], v.width[k + 1]), rp.minBankBlocks);
        double end = arcAt[k + 1] + rp.levelWindow * Math.max(rp.sideReach + zone, RING_WINDOW);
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
    private double referenceLevel(int q, double t, double e) {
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


    /** Width of the bench beside a channel w wide (revision 5a): none up to sideBenchFrom, then sideBenchWidths per block of
     * width. At most the bank zone (0.75 widths) the channel index already reaches over. */
    private double bench(double w) {
        return rp.sideBenchWidths * Math.max(0.0, w - rp.sideBenchFrom);
    }

    /** Height of the valley-side profile above the bank top at distance e from the bench's outer edge (revision 5a). */
    private double sideRise(double e) {
        double r = rp.sideRadius;
        if (e <= r) return rp.sideBankSlope * e + (rp.sideWallSlope - rp.sideBankSlope) * e * e / (2.0 * r);
        return rp.sideBankSlope * r + (rp.sideWallSlope - rp.sideBankSlope) * r * 0.5 + rp.sideWallSlope * (e - r);
    }

    /**
     * How far a valley side lowers ground standing {@code above} its profile where the ground keeps {@code share} of that
     * height: the share is the distance from the bench's outer edge over the side's reach, so all of the height goes at
     * that edge, none at the reach, linear between; the ground keeps its relief, growing away from the water, and the side
     * ends without a step.
     */
    private double sideCut(double share, double above) {
        return above * (1.0 - share);
    }

    /**
     * Revision 5a. Upper bound of a bank floor at block (x, z), from the channel water within the reach: each segment
     * within it is taken at two of its points, at its effective level there, the point nearest the block and its downstream
     * end (segments are a few blocks long, so the bound's lowest point inside a segment adds next to nothing). See
     * {@link #cone} for the bound of one point: the floor's own stream bounds it by the cone of leveeSlope, its water along its
     * channel not below its level at the block's projection while the block lies in that stream's bank zone; another stream
     * bounds it only where the block lies between the two channels. Only asked for blocks a bank floor would raise.
     */
    private double floorCap(int x, int z, BlockSample out) {
        int cx = (int) Math.floor((x - v.indexOriginX) / ChannelVectors.INDEX_CELL);
        int cz = (int) Math.floor((z - v.indexOriginZ) / ChannelVectors.INDEX_CELL);
        int c = cz * v.cellsX + cx;
        int fq = out.floorQ;
        double ft = out.floorT;
        out.floorDx = v.x[fq] + ft * ((double) v.x[fq + 1] - v.x[fq]) - x;
        out.floorDz = v.z[fq] + ft * ((double) v.z[fq + 1] - v.z[fq]) - z;
        out.floorLevel = out.floorE < out.floorZone ? effectiveLevel(fq, ft) : Double.NEGATIVE_INFINITY;
        double cap = Double.POSITIVE_INFINITY;
        for (int k = v.cellStart[c], e = v.cellStart[c + 1]; k < e; k++) {
            int q = v.cellSegment[k];
            if (!inOrdinaryCell(q, cx, cz) || (dryAt != null && dryAt[q])) continue;
            double x0 = v.x[q];
            double z0 = v.z[q];
            double ex = v.x[q + 1] - x0;
            double ez = v.z[q + 1] - z0;
            double len2 = ex * ex + ez * ez;
            double tt = len2 > 0.0 ? ((x - x0) * ex + (z - z0) * ez) / len2 : 0.0;
            tt = Math.max(0.0, Math.min(1.0, tt));
            double px = x0 + tt * ex - x;
            double pz = z0 + tt * ez - z;
            double d = Math.sqrt(px * px + pz * pz);
            double w = v.width[q] + tt * (v.width[q + 1] - v.width[q]);
            if (d - Math.max(0.5 * w, rp.minHalfWidth) >= rp.sideReach + bench(w)) continue;
            cap = Math.min(cap, cone(q, tt, x, z, out));
            if (tt < 1.0) cap = Math.min(cap, cone(q, 1.0, x, z, out));
        }
        return cap;
    }

    /**
     * The bound of {@link #floorCap} from the point at parameter t of segment q: its level + freeboard + leveeSlope per
     * block of distance from its wetted edge (the cone), so a raised bank does not stand as a face above water beside it.
     * When the point belongs to the stream whose bank floor (out.floorTop, at out.floorE from its own edge) is bounded and
     * lies on the side of its channel (along it or beyond it, seen from the block), the bound is at least that stream's
     * level at the block's projection while the block lies in its bank zone: on a reach falling faster than leveeSlope
     * the stream's own water a few blocks downstream would otherwise pull the bank below the water beside it; a reach of
     * the same stream across the block (the other leg of a bend) bounds it by the cone alone. When it belongs to another
     * stream, it applies only where the block lies between the two channels (the point does not lie beyond the
     * centreline of the floor's own channel, seen from the block): water on the far side of the block's own channel is
     * not beside the block. There it is at least the even grade from the floor down to the point's bank top, so the
     * ground between two streams at different levels descends evenly from bank to bank instead of dropping at the
     * higher one.
     */
    private double cone(int q, double t, int x, int z, BlockSample out) {
        double px = v.x[q] + t * ((double) v.x[q + 1] - v.x[q]) - x;
        double pz = v.z[q] + t * ((double) v.z[q + 1] - v.z[q]) - z;
        double toward = px * out.floorDx + pz * out.floorDz;
        boolean own = streamAt[q] == out.floorStream;
        if (!own && toward > out.floorDx * out.floorDx + out.floorDz * out.floorDz) return Double.POSITIVE_INFINITY;
        double w = v.width[q] + t * (v.width[q + 1] - v.width[q]);
        double edge = Math.max(0.0, Math.sqrt(px * px + pz * pz) - Math.max(0.5 * w, rp.minHalfWidth));
        double top = effectiveLevel(q, t) + rp.freeboard;
        double cone = top + rp.leveeSlope * edge;
        if (own) return toward < 0.0 ? cone : Math.max(cone, out.floorLevel);
        double bound = between(cone, top, edge, out);
        // The block's nearest channel, when the floor comes from another stream: along or beyond the block's projection its
        // points keep at least its level there, as the floor's own stream does (a higher floor elsewhere must not cost the
        // block the protection of the channel beside it).
        if (streamAt[q] == out.edgeStream && px * out.edgeDx + pz * out.edgeDz >= 0.0) bound = Math.max(bound, out.edgeLevel);
        return bound;
    }

    /** The bound from another stream's point between the two channels: at least the even grade from the floor down to the
     * point's bank top. */
    private static double between(double cone, double top, double edge, BlockSample out) {
        if (!(out.floorTop > top) || !(edge + out.floorE > 0.0)) return cone;
        return Math.max(cone, top + (out.floorTop - top) * edge / (edge + out.floorE));
    }

    /**
     * One stream's part in a dry block (revision 5a), for ground at hgt: its bank floor from its segment nearest by wetted
     * edge among those within their cap (nearQ at parameter nearT, distance nearE, width nearW), returned, and its valley
     * side, the largest lowering over its segments within their cap (amendment 2: before, the nearest segment's alone, so
     * the side jumped where the width changes within a few blocks). Each side refers to the stream's bank top at the
     * nearest segment (its reference level + freeboard), so along a reach of one width the nearest segment's side is the
     * lowest and only the width (bench, bank zone, cap) differs between them. Amendment 3: the wider segments are read
     * (the stream's index entries kFrom .. kTo - 1 again) only where the widest within its cap (wideW) is {@link #wider}
     * than the nearest, and a wider segment's side refers to the higher of that bank top and its own (a wide pool
     * spilling into a narrow falling chute keeps the pool's side). Called only where {@link #sideAt} says the stream can
     * reach the block.
     */
    private double streamSide(int nearQ, double nearT, double nearE, double nearW, double wideW, double hgt, int x, int z,
                              int cx, int cz, int kFrom, int kTo, boolean gorgeCandidates, BlockSample out) {
        boolean floorHere = Math.max(0.0, nearE - bench(nearW)) < rp.sideReach;
        boolean wider = wider(nearW, wideW);
        double ref = referenceLevel(nearQ, nearT, nearE);
        double top = ref + rp.freeboard;
        if (!sections) {
            segmentSide(nearQ, nearT, nearE, nearW, top, hgt, bendAt == null ? 0.0 : bank(nearQ, nearT, x, z),
                x, z, gorgeCandidates, out);
        }
        // A segment no wider than the nearest one lowers the block no more (its bench is no wider, so its far is no less, and
        // its cap no larger, so its reach no larger): only wider ones are read, where the width changes.
        if (!sections && wider) {
            for (int k = kFrom; k < kTo; k++) {
                int q = v.cellSegment[k];
                if (!inOrdinaryCell(q, cx, cz) || (dryAt != null && dryAt[q])) continue;
                double x0 = v.x[q];
                double z0 = v.z[q];
                double ex = v.x[q + 1] - x0;
                double ez = v.z[q + 1] - z0;
                double len2 = ex * ex + ez * ez;
                double tt = len2 > 0.0 ? Math.max(0.0, Math.min(1.0, ((x - x0) * ex + (z - z0) * ez) / len2)) : 0.0;
                double px = x0 + tt * ex - x;
                double pz = z0 + tt * ez - z;
                double d = Math.sqrt(px * px + pz * pz);
                double w = v.width[q] + tt * (v.width[q + 1] - v.width[q]);
                double hw = Math.max(0.5 * w, rp.minHalfWidth);
                if (w > nearW && d >= hw && d - hw < rp.sideReach + Math.max(rp.bankBlendWidths * w, rp.minBankBlocks)) {
                    segmentSide(q, tt, d - hw, w, Math.max(top, referenceLevel(q, tt, d - hw) + rp.freeboard), hgt,
                        bendAt == null ? 0.0 : bank(q, tt, x, z), x, z, gorgeCandidates, out);
                }
            }
        }
        // C4 takes the cardinal water seal below. All side cuts above still participate.
        if (rp.c4Hydraulics || !floorHere) return Double.NEGATIVE_INFINITY;
        double zone = Math.max(rp.bankBlendWidths * nearW, rp.minBankBlocks);
        double floor = nearE < zone ? ref + rp.freeboard * (1.0 - nearE / zone) : ref - rp.leveeSlope * (nearE - zone);
        if (floor > out.floorTop) {
            out.floorTop = floor;
            out.floorE = nearE;
            out.floorStream = streamAt[nearQ];
            out.floorQ = nearQ;
            out.floorT = nearT;
            out.floorZone = zone;
        }
        return floor;
    }

    /**
     * Whether a stream with its nearest segment nearQ at distance nearE, width nearW (its widest within its cap wideW), can
     * reach a block of ground hgt ({@link #streamSide}): within sideReach of the bench (a bank floor), where its wider
     * segments are read,
     * or where the ground stands more than sideClimb x far above the bank top (beyond sideReach a segment's side reaches
     * only so far); the bank top is at least sideLow + freeboard, so most blocks beyond sideReach need no reference level.
     */
    private boolean sideAt(int nearQ, double nearE, double nearW, double wideW, double hgt, boolean gorgeCandidates) {
        double nearFar = Math.max(0.0, nearE - bench(nearW));
        if ((gorgeCandidates && gorge(nearQ)) || nearFar < rp.sideReach || wider(nearW, wideW)) return true;
        boolean ordinary = hgt > sideLow[nearQ] + rp.freeboard + rp.sideClimb * nearFar;
        if (pending == null) return ordinary;
        int s = streamAt[nearQ];
        Outlet head = pending[s];
        if (head == null) return ordinary;
        double low = sideBound(head.sum, 0, head.sum.length - 1, sampleStep[s], nearQ);
        boolean kept = hgt > low + rp.freeboard + rp.sideClimb * nearFar;
        return ordinary != kept && isOutlet(s, head) ? kept : ordinary;
    }

    /** Amendment 3: whether a stream's widest segment within its cap (wideW) has a bench, or a cap (bank zone - bench), longer
     * than its nearest segment's (nearW) by more than WIDER_STEP: a wider segment lowers a block more only through those. */
    private boolean wider(double nearW, double wideW) {
        double more = bench(wideW) - bench(nearW);
        return more > WIDER_STEP
            || Math.max(rp.bankBlendWidths * wideW, rp.minBankBlocks) - Math.max(rp.bankBlendWidths * nearW, rp.minBankBlocks) - more > WIDER_STEP;
    }

    /**
     * One segment's valley side in a dry block (revision 5a): at distance e from its wetted edge, width w there, under the
     * stream's bank top (reference level + freeboard), for ground at hgt. The side counts its distance from the outer edge
     * of the channel's bench ({@link #bench}); its reach beyond that is the ground's height above the bank top / sideClimb,
     * at least sideReach and at most sideReach + the bank zone - the bench (the channel index lists a segment for every
     * block within the bank zone + waterSearch of its wetted edge): a deep cut gets a wide side, a shallow one stays
     * narrow. Within the reach the ground above the line (bank top and the profile's rise) keeps the share distance /
     * reach of its height above it; {@code out.sideMost} takes the largest lowering over the segments and streams, so a
     * block's side is the lowest of the sides around it and does not jump where one of them ends. Where the rock stands
     * as a cliff (hard, 0 .. 1, from the stored rock values) the lowering is, in that proportion, the cliff's instead: all
     * of the height above the line within sideApron of the bench's outer edge, nothing beyond.
     */
    private boolean[] indexGorges() {
        if (v.shoulder == null) return null;
        boolean[] cells = new boolean[v.cellStart.length - 1];
        for (int c = 0; c < cells.length; c++) {
            for (int k = v.cellStart[c], end = v.cellStart[c + 1]; k < end; k++) {
                if (gorge(v.cellSegment[k])) {
                    cells[c] = true;
                    break;
                }
            }
        }
        return cells;
    }

    private boolean gorge(int q) {
        return v.shoulder != null && Float.isFinite(v.shoulder[q]) && Float.isFinite(v.shoulder[q + 1]);
    }

    private void segmentSide(int q, double t, double e, double w, double top, double hgt, double bank, int x, int z,
                             boolean gorgeCandidates, BlockSample out) {
        boolean entrenched = gorgeCandidates && gorge(q);
        double zone = Math.max(rp.bankBlendWidths * w, rp.minBankBlocks);
        double wide = bench(w);
        // Revision 5c: the outer bank of a bend has no bench.
        if (bank > 0.0) wide *= 1.0 - bank;
        if (entrenched) wide *= bank < 0.0 ? -bank : 0.0;
        double far = Math.max(0.0, e - wide);
        double most = rp.sideClimb > 0.0 ? rp.sideReach + zone - wide : rp.sideReach;
        if (!sections && far >= most) return;
        double reach = rp.sideReach;
        if (rp.sideClimb > 0.0 && hgt > top) reach = Math.min(most, Math.max(reach, (hgt - top) / rp.sideClimb));
        if (entrenched) reach = most;
        if (sections) reach = DryBankCut.reach(hgt - top, rp.sideReach, rp.sideReach + zone, rp.sideWallSlope);
        double rise = sideRise(far);
        // Revision 5c: steeper toward the wall slope on the outer bank, flatter on the inner one.
        if (bank > 0.0) rise += bank * Math.max(0.0, rp.sideWallSlope * far - rise);
        else if (bank < 0.0) rise *= 1.0 + BEND_SLIP * bank;
        if (out.softBankSupport && !entrenched && (kindAt == null || kindAt[q] == ChannelVectors.KIND_ACTIVE)) {
            if (out.rockHard < 0.0) out.rockHard = hardness(out.rockTile, out.rockRow, out.wu, out.wv);
            if (out.rockHard < 0.5) {
                double transition = Math.min(reach, Math.max(3.0, zone));
                double soft = 1.0 - Planform.smooth(Math.min(1.0, far / transition));
                rise += soft * (Math.min(rise, far / 3.0) - rise);
            }
        }
        double line = top + rise;
        double cut = 0.0;
        if (far < reach) {
            double share = far / reach;
            if (share < out.sideShare) out.sideShare = share;
            if (hgt > line) cut = sideCut(share, hgt - line);
        }
        if (hgt > line && (cut > 0.0 || far < rp.sideApron)) cut = cliff(cut, far, hgt - line, out);
        boolean hardLayer = false;
        if ((entrenched || (rp.cliffBands > 0.0 && out.rockHard != 0.0)) && hgt > top && far < reach) {
            if (out.rockHard < 0.0) out.rockHard = hardness(out.rockTile, out.rockRow, out.wu, out.wv);
            double hard = entrenched ? Math.max(0.5, out.rockHard) : out.rockHard;
            if (hard > 0.0) {
                double shoulder = entrenched ? v.shoulder[q] + t * ((double) v.shoulder[q + 1] - v.shoulder[q]) : hgt;
                double upper = Math.min(hgt, Math.max(top, shoulder));
                double phase = CliffBands.phase(rp, x, z);
                double profile = CliffBands.line(rp, top, upper, far, reach, hard, phase, entrenched, bank);
                double fade = entrenched ? Planform.smooth((reach - far) / Math.max(1.0, 0.2 * reach)) : 1.0 - far / reach;
                double profileCut = Math.max(0.0, hgt - profile) * fade;
                double amount = entrenched ? Planform.smooth((shoulder - top) / 8.0) : rp.cliffBands * Planform.smooth(hard / 0.25);
                cut += amount * (profileCut - cut);
                hardLayer = (entrenched || rp.cliffBands > 0.0) && far > rp.sideApron
                    && CliffBands.hard(hgt - cut, phase, rp.layerThickness, hard);
            }
        }
        if (rp.c4Hydraulics && !entrenched && (kindAt == null || kindAt[q] == ChannelVectors.KIND_ACTIVE)) {
            int start = v.start[streamAt[q]];
            // The tapered first depth is below the ordinary C4 minimum only at genuine natural heads.
            if (v.depth[start] < 1.5f) {
                double along = arcAt[q] - arcAt[start] + t * (arcAt[q + 1] - arcAt[q]);
                double length = Math.min(16.0, 2.0 * v.width[start] / 0.6);
                if (length > 0.0 && along < length) {
                    cut *= Planform.smooth(Math.clamp(along / length, 0.0, 1.0));
                    hardLayer = false;
                }
            }
        }
        if (DryBankCut.MODE == DryBankCut.BOUNDED && DryBankCut.applies(v)) {
            cut = DryBankCut.bounded(cut, e, rp.sideRadius, rp.sideReach);
        }
        if (cut > out.sideMost) {
            out.sideMost = cut;
            out.sideWide = reach;
            out.entrenched = entrenched ? streamAt[q] : -1;
            out.cliffBand = hardLayer;
        }
    }

    /** Rock: where the side stands as a cliff, the ground goes down to the line over the talus apron and stays beyond. The
     * rock value is read only here, for a block a side would lower ({@code above} the line). */
    private double cliff(double cut, double far, double above, BlockSample out) {
        if (out.rockHard < 0.0) out.rockHard = hardness(out.rockTile, out.rockRow, out.wu, out.wv);
        return out.rockHard > 0.0 ? cut + out.rockHard * ((far < rp.sideApron ? above : 0.0) - cut) : cut;
    }

    // Stream/width and point geometry describe the hydraulic edge. Wall material
    // belongs to the constraint controlling the applied terrain, never a third side.
    private void sectionMaterial(double surface, double ring, int x, int z, BlockSample out) {
        boolean reverse = out.lowBound > out.highBound && out.lowBound == DryBankCut.lower(out, ring, rp);
        int q = reverse ? out.lowSegment : out.highSegment;
        double t = reverse ? out.lowT : out.highT;
        double edge = reverse ? out.lowEdge : out.highEdge;
        double top = reverse ? out.lowTop : out.highTop;
        double w = v.width[q] + t * (v.width[q + 1] - v.width[q]);
        segmentSide(q, t, edge, w, top, surface, bendAt == null ? 0 : bank(q, t, x, z), x, z, gorge(q), out);
    }

    /** Parameter in [0, 1] of the point of segment q nearest to block (x, z). */
    private double parameterOn(int q, int x, int z) {
        double x0 = v.x[q];
        double z0 = v.z[q];
        double ex = v.x[q + 1] - x0;
        double ez = v.z[q + 1] - z0;
        double len2 = ex * ex + ez * ez;
        double tt = len2 > 0.0 ? ((x - x0) * ex + (z - z0) * ez) / len2 : 0.0;
        return Math.max(0.0, Math.min(1.0, tt));
    }

    /**
     * Water level of block (x, z) when a channel wets it, by the decision of {@link #sample} (the segment nearest relative to
     * its half-width, within it; the level under the bend bound), else -infinity. {@code out.candidates} holds every segment
     * whose band can reach the block, in index order; with {@code all} the block's own index cell is scanned instead.
     */
    private double channelWater(int x, int z, BlockSample out, boolean all) {
        int bestQ = -1;
        double bestNd = Double.POSITIVE_INFINITY;
        double bestT = 0.0;
        int count = out.candidateCount;
        int from = 0;
        if (all) {
            int cx = (int) Math.floor((x - v.indexOriginX) / ChannelVectors.INDEX_CELL);
            int cz = (int) Math.floor((z - v.indexOriginZ) / ChannelVectors.INDEX_CELL);
            if (cx < 0 || cz < 0 || cx >= v.cellsX || cz >= v.cellsZ) return Double.NEGATIVE_INFINITY;
            int c = cz * v.cellsX + cx;
            from = v.cellStart[c];
            count = v.cellStart[c + 1];
        }
        for (int k = from; k < count; k++) {
            int q = all ? v.cellSegment[k] : out.candidates[k];
            if (dryAt != null && dryAt[q]) continue;
            double x0 = v.x[q];
            double z0 = v.z[q];
            double ex = v.x[q + 1] - x0;
            double ez = v.z[q + 1] - z0;
            double len2 = ex * ex + ez * ez;
            double tt = len2 > 0.0 ? ((x - x0) * ex + (z - z0) * ez) / len2 : 0.0;
            tt = Math.max(0.0, Math.min(1.0, tt));
            double px = x0 + tt * ex - x;
            double pz = z0 + tt * ez - z;
            double d = Math.sqrt(px * px + pz * pz);
            double w = v.width[q] + tt * (v.width[q + 1] - v.width[q]);
            double hw = Math.max(0.5 * w, rp.minHalfWidth);
            double nd = d / hw;
            if (nd < bestNd) {
                bestNd = nd;
                bestQ = q;
                bestT = tt;
            }
        }
        if (bestQ < 0 || !(bestNd < 1.0)) return Double.NEGATIVE_INFINITY;
        out.waterSegment = bestQ;
        out.waterParameter = bestT;
        return effectiveLevel(bestQ, bestT);
    }

    /**
     * Bend runs (revision 4, round 3). Blocks on the inner side of a bend at vertex j project onto the line within
     * (hw + BEND_MARGIN) tan(theta / 2) of the vertex (theta its turning angle, hw the largest half-width at j - 1 .. j + 1): a
     * block at distance d from the line on the inner side projects onto the segment before the vertex at least d tan(theta / 2)
     * before it, onto the segment after it at least as far after it, and a 1-block step across the bisector moves the
     * projection back by at most 2 tan(theta / 2) more. The zones of all interior vertices, merged where they touch, are the runs
     * over which a wetted block takes the level at the run's downstream end; levels never rise downstream, so no step between
     * blocks of one stream raises the water.
     *
     * At a verified lake origin the straight outflow keeps its stored profile up to the first
     * turn. Extra collinear stations (e.g. depth or width pins) are not hydraulic bends.
     * Beyond that turn the same bend intervals, drops and inheritance rules still apply.
     */
    static BendRuns bendRuns(ReadParameters rp, int[] streamStart, float[] x, float[] z, float[] water, float[] width,
                             boolean[] lakeOutlet) {
        int n = x.length;
        double[] arcAt = new double[n];
        int[] runFrom = new int[n];
        int[] runsOfStream = new int[streamStart.length];
        double[] start = new double[Math.max(1, n)];
        double[] end = new double[Math.max(1, n)];
        int count = 0;
        for (int s = 0; s + 1 < streamStart.length; s++) {
            int a = streamStart[s];
            int b = streamStart[s + 1] - 1;
            runsOfStream[s] = count;
            if (b < a) continue;
            arcAt[a] = 0.0;
            for (int q = a + 1; q <= b; q++) {
                double dx = (double) x[q] - x[q - 1];
                double dz = (double) z[q] - z[q - 1];
                arcAt[q] = arcAt[q - 1] + Math.sqrt(dx * dx + dz * dz);
            }
            int first = count;
            for (int j = a + 1; j < b; j++) {
                double half = bendZone(j, x, z, width, rp.minHalfWidth);
                if (!(half > 0.0)) continue;
                double lo = Math.max(0.0, arcAt[j] - half);
                double hi = Math.min(arcAt[b], arcAt[j] + half);
                // A zone centred after every earlier one ends at or after the last run's start: it merges with each run it reaches.
                while (count > first && lo <= end[count - 1]) {
                    lo = Math.min(lo, start[count - 1]);
                    hi = Math.max(hi, end[count - 1]);
                    count--;
                }
                start[count] = lo;
                end[count] = hi;
                count++;
            }
            int r = first;
            for (int q = a; q <= b; q++) {
                while (r < count && end[r] < arcAt[q]) r++;
                runFrom[q] = r;
            }
            if (lakeOutlet != null && lakeOutlet[s]) {
                java.util.Arrays.fill(runFrom, a, firstTurn(a, b, x, z), count);
            }
        }
        runsOfStream[streamStart.length - 1] = count;
        double[] level = new double[count];
        // Stored level at each run's start (in the end: how far the run lies below it) and the run's own drop.
        double[] head = new double[count];
        double[] own = new double[count];
        boolean changed = false;
        for (int s = 0; s + 1 < streamStart.length; s++) {
            int a = streamStart[s];
            int b = streamStart[s + 1] - 1;
            int k = a;
            for (int r = runsOfStream[s]; r < runsOfStream[s + 1]; r++) {
                while (k < b - 1 && arcAt[k + 1] < end[r]) k++;
                double len = arcAt[k + 1] - arcAt[k];
                double f = len > 0.0 ? Math.max(0.0, Math.min(1.0, (end[r] - arcAt[k]) / len)) : 1.0;
                level[r] = water[k] + f * ((double) water[k + 1] - water[k]);
            }
            k = a;
            for (int r = runsOfStream[s]; r < runsOfStream[s + 1]; r++) {
                while (k < b - 1 && arcAt[k + 1] < start[r]) k++;
                double len = arcAt[k + 1] - arcAt[k];
                double f = len > 0.0 ? Math.max(0.0, Math.min(1.0, (start[r] - arcAt[k]) / len)) : 0.0;
                head[r] = water[k] + f * ((double) water[k + 1] - water[k]);
                own[r] = head[r] - level[r];
            }
            // Keep the existing inheritance limit on each plateau. After its last use,
            // reuse own[r + 1] for the change in allowed lowering through the gap.
            for (int r = runsOfStream[s + 1] - 2; r >= runsOfStream[s]; r--) {
                double led = Math.min(level[r], level[r + 1] + BEND_LEAD_SLOPE * (start[r + 1] - end[r]));
                double change = 0.0;
                if (rp.bendInherit >= 0.0) {
                    double drop = head[r + 1] - level[r + 1];
                    double plateau = Math.max(led, level[r] - Math.min(own[r + 1] + rp.bendInherit, drop));
                    double right = Math.max(led, level[r] - drop);
                    if (plateau > right) {
                        change = drop - (level[r] - plateau);
                        changed = true;
                    }
                    led = plateau;
                }
                own[r + 1] = change;
                level[r] = led;
            }
            if (runsOfStream[s] < runsOfStream[s + 1]) own[runsOfStream[s]] = 0.0;
            for (int r = runsOfStream[s]; r < runsOfStream[s + 1]; r++) head[r] -= level[r];
        }
        return new BendRuns(rp.bendInherit, water, arcAt, runFrom, runsOfStream,
            java.util.Arrays.copyOf(start, count), java.util.Arrays.copyOf(end, count), level, head, changed ? own : null);
    }

    static BendRuns bendRuns(ReadParameters rp, int[] streamStart, float[] x, float[] z, float[] water, float[] width) {
        return bendRuns(rp, streamStart, x, z, water, width, null);
    }

    // Certification still owns the originating reach. A decoded vector has
    // no fromLake, but prependLakeVertex places its first station exactly on
    // the contributing lake control. Match that control, not a nearby shore.
    static boolean lip(ReadParameters read, float head, float origin) {
        return read.bendInherit >= 0 && Float.isFinite(origin) && head == origin;
    }

    private static int firstTurn(int a, int b, float[] x, float[] z) {
        for (int q = a + 1; q < b; q++) {
            double ax = (double) x[q] - x[q - 1], az = (double) z[q] - z[q - 1];
            double bx = (double) x[q + 1] - x[q], bz = (double) z[q + 1] - z[q];
            if (ax * bz != az * bx || ax * bx + az * bz <= 0) return q;
        }
        return b;
    }

    private static final class Outlet {
        final int turn;
        final double[] sum;
        volatile Boolean confirmed;

        Outlet(int turn, int samples) {
            this.turn = turn;
            sum = samples == 0 ? null : new double[samples];
        }

        static long bytes(int samples) {
            return 48L + (samples == 0 ? 0 : AdaptiveLeaves.arrayBytes(8L * samples));
        }
    }

    private Outlet[] pendingOutlets() {
        Outlet[] candidates = null;
        for (int s = 0; s < v.streamCount; s++) {
            if (runs.runsOfStream[s] == runs.runsOfStream[s + 1] || !possibleOutlet(rp, v, s)) continue;
            if (candidates == null) candidates = new Outlet[v.streamCount];
            int turn = firstTurn(v.start[s], v.start[s + 1] - 1, v.x, v.z);
            candidates[s] = new Outlet(turn, sampleStart[s + 1] - sampleStart[s]);
        }
        return candidates;
    }

    private static boolean possibleOutlet(ReadParameters read, ChannelVectors v, int stream) {
        int a = v.start[stream];
        if (v.start[stream + 1] - a < 2 || v.kind != null && v.kind[stream] != ChannelVectors.KIND_ACTIVE) return false;
        for (int id = 0; id < v.lakeCount; id++) if (lip(read, v.water[a], v.lakeLevel[id])) return true;
        return false;
    }

    static boolean outletAt(StoredForm.Header header, TileSource tiles, ChannelVectors v, int stream) {
        if (!possibleOutlet(header.read, v, stream)) return false;
        int a = v.start[stream];
        float level = v.water[a];
        int x = (int) Math.rint((v.x[a] - header.originX) / header.spacing);
        int z = (int) Math.rint((v.z[a] - header.originZ) / header.spacing);
        if (x < 0 || z < 0 || x >= header.width || z >= header.height
            || (float) (header.originX + x * header.spacing) != v.x[a]
            || (float) (header.originZ + z * header.spacing) != v.z[a]) return false;
        var tile = tiles.tile(x / StoredForm.TILE, z / StoredForm.TILE);
        if (tile == null || tile.lake == null) return false;
        int node = (z % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + x % StoredForm.TILE + StoredForm.APRON_LO;
        if ((tile.flags[node] & StoredForm.LAKE) == 0) return false;
        int lake = tile.lake[node] - 1;
        return lake >= 0 && lake < v.lakeCount && v.lakeNodes[lake] > 0 && lip(header.read, level, v.lakeLevel[lake]);
    }

    /** Half-length along the line of the bend zone of interior vertex j: (hw + BEND_MARGIN) tan(theta / 2), tan capped. */
    private static double bendZone(int j, float[] x, float[] z, float[] width, double minHalfWidth) {
        double ax = (double) x[j] - x[j - 1];
        double az = (double) z[j] - z[j - 1];
        double bx = (double) x[j + 1] - x[j];
        double bz = (double) z[j + 1] - z[j];
        double la = Math.sqrt(ax * ax + az * az);
        double lb = Math.sqrt(bx * bx + bz * bz);
        if (la == 0.0 || lb == 0.0) return 0.0;
        double sin = Math.abs(ax * bz - az * bx);
        // tan(theta / 2) = |sin theta| / (1 + cos theta), with the lengths multiplied through.
        double den = la * lb + ax * bx + az * bz;
        double tanHalf = den * BEND_TAN_CAP > sin ? sin / den : BEND_TAN_CAP;
        double hw = Math.max(0.5 * Math.max(width[j - 1], Math.max(width[j], width[j + 1])), minHalfWidth);
        return (hw + BEND_MARGIN) * tanHalf;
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

    /** A distant, unprojected hillslope explicitly owned by this stored product. */
    public boolean unattachedAt(int x, int z) {
        return adaptiveFacts.blockFacts().unattachedAt(x, z);
    }

    /** Caller-owned scratch for one reader thread, reused across detailed point queries. */
    public static final class PointDetail implements AutoCloseable {
        private static final String PART = "point-detail";
        // Wrapper and both BlockSamples, each with two cubic weight rows and a segment buffer.
        private static final long FIXED = 144 + 2 * (480 + 2 * AdaptiveLeaves.arrayBytes(4 * 8) + AdaptiveLeaves.arrayBytes(32 * 4));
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
        out.reset(raw);
        detail.reset();
        BlockSample s = detail.sample;
        sample(x, z, raw, s);
        if (!s.owned) return;
        out.owned = true;
        out.ground = s.height;
        out.alluvium = s.alluvium;
        out.wet = wetKind(s);
        out.material = pointMaterial(s);
        detail.channelWidth = s.channelWidth;
        detail.bed = s.bed;
        detail.water = s.water;
        detail.bank = Double.isFinite(s.floor) ? s.floor
            : s.landform == BlockSample.CHANNEL ? s.water + rp.freeboard : Double.NaN;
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

        LandformFacts facts = adaptiveFacts.landformFacts();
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
        if (unattachedAt(x, z)) return true;
        double u = (x - h.originX) * invSpacing;
        double v0 = (z - h.originZ) * invSpacing;
        int iu = (int) Math.floor(u);
        int iv = (int) Math.floor(v0);
        if (iu < 0 || iv < 0 || iu >= h.width || iv >= h.height) return false;
        int tx = iu / StoredForm.TILE;
        int tz = iv / StoredForm.TILE;
        StoredForm.Tile t = tiles.tile(tx, tz);
        if (t == null) return false;
        int nearest = ((int) Math.floor(v0 + 0.5) - (tz * StoredForm.TILE - StoredForm.APRON_LO)) * StoredForm.EDGE
            + ((int) Math.floor(u + 0.5) - (tx * StoredForm.TILE - StoredForm.APRON_LO));
        return (t.flags[nearest] & StoredForm.OWNED) != 0;
    }

    boolean hasRefinedShore() {
        return refinedShore != null;
    }

    public BlockFacts.Column exactColumn(int x, int z) {
        var column = adaptiveFacts.blockFacts().column(x, z);
        return column != null && owned(x, z) ? column : null;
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
        applyBlockOverrides(x, z, base, out);
    }

    /**
     * Compose a published column. The post-filter shore certificate belongs to the coordinate, even when
     * the caller only has an unfiltered height. Return the effective base for the unencodable-floor path.
     * Preparation still uses sample with its own candidate base, and filter marks still precede refinement.
     */
    public double sampleForPlacement(int x, int z, double terrainBase, BlockSample out) {
        var shore = refinedShore == null ? null : refinedShore.at(x, z);
        double base = shore == null ? terrainBase : shore.base();
        sample(x, z, base, out, false, null, true, true, true, ShoreRead.RESOLVED, shore);
        applyBlockOverrides(x, z, base, out);
        return base;
    }

    private void applyBlockOverrides(int x, int z, double base, BlockSample out) {
        if (out.owned && Double.isFinite(base)) {
            var exact = adaptiveFacts.blockFacts().column(x, z, out);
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
        out.exactColumn = exact;
        if ((int) out.height != exact.solidTopY()) {
            out.height = exact.solidTopY();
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
        sample(x, z, base, out, false, null, true, true, true, ShoreRead.BEFORE, null);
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
        double support = rp.confinedTerrainWrites ? writeSupport(tile, nearest, u - nx, v - nz) : 1.0;
        if (support <= 0) return false;
        CubicBSpline.weights(u - iu, scratch.wu);
        CubicBSpline.weights(v - iv, scratch.wv);
        scratch.laidThickness = 0;
        int first = (iv - 1 - oz) * StoredForm.EDGE + iu - 1 - ox;
        measureDeposit(tile, first, iu, iv, support, scratch);
        return scratch.laidThickness >= 1.0;
    }

    private void measureDeposit(StoredForm.Tile t, int firstRow, int iu, int iv, double support, BlockSample out) {
        double largest = 0;
        for (int b = 0; b < 4; b++) {
            int row = firstRow + b * StoredForm.EDGE;
            for (int a = 0; a < 4; a++) {
                double contribution = out.wu[a] * out.wv[b] * t.landLaid[row + a] * support;
                out.laidThickness += contribution;
                if (contribution > largest) {
                    largest = contribution;
                    out.depositSource = (long) (iv - 1 + b) * h.width + iu - 1 + a;
                }
            }
        }
    }

    private static int footprintFlags(byte[] flags, int first) {
        int union = 0;
        for (int b = 0; b < 4; b++) {
            int row = first + b * StoredForm.EDGE;
            union |= flags[row] | flags[row + 1] | flags[row + 2] | flags[row + 3];
        }
        return union;
    }

    // Preserve the two distinct left folds, including their positive-zero seeds.
    private static double interpolate(short[] data, int first, double[] x, double[] z) {
        double sum = 0.0;
        for (int b = 0; b < 4; b++) {
            int row = first + b * StoredForm.EDGE;
            double value = 0.0;
            value += x[0] * data[row];
            value += x[1] * data[row + 1];
            value += x[2] * data[row + 2];
            value += x[3] * data[row + 3];
            sum += z[b] * value;
        }
        return sum;
    }

    private static boolean writeSupported(StoredForm.Tile tile, int index) {
        return (tile.flags[index] & StoredForm.OCEAN) != 0
            || tile.flags2 != null && (tile.flags2[index] & StoredForm.WRITE_SUPPORT) != 0;
    }

    /** Fade inside the last admitted cell so the restored terrain meets the untouched base continuously. */
    private static double writeSupport(StoredForm.Tile tile, int nearest, double offsetX, double offsetZ) {
        if (!writeSupported(tile, nearest)) return 0.0;
        int acrossX = offsetX < 0.0 ? -1 : 1;
        int acrossZ = offsetZ < 0.0 ? -StoredForm.EDGE : StoredForm.EDGE;
        double fx = 2.0 * Math.abs(offsetX);
        double fz = 2.0 * Math.abs(offsetZ);
        double weight = writeSupported(tile, nearest + acrossX) ? 1.0 : 1.0 - fx;
        if (!writeSupported(tile, nearest + acrossZ)) weight = Math.min(weight, 1.0 - fz);
        if (!writeSupported(tile, nearest + acrossX + acrossZ)) weight = Math.min(weight, 1.0 - fx * fz);
        return weight;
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
        sample(x, z, base, out, bare, trace, withTerraces, withJoins, waterDistance, ShoreRead.CHECK_BASE, null);
    }

    // A placement miss is already resolved. Only ordinary reads still need to check a candidate base.
    private enum ShoreRead { CHECK_BASE, BEFORE, RESOLVED }

    private void sample(int x, int z, double base, BlockSample out, boolean bare, ShoreTrace trace,
                        boolean withTerraces, boolean withJoins, boolean waterDistance, ShoreRead shoreRead,
                        LakeShoreRefinement.WetColumn shore) {
        // A certified hillslope with no owned raster sample keeps its dry base. Where the stored
        // raster does own the point, its normal terrain correction and certified water still apply.
        out.owned = unattachedAt(x, z);
        out.exactColumn = null;
        out.height = base;
        out.absolute = false;
        out.correction = 0.0;
        out.landform = BlockSample.NONE;
        out.water = Double.NaN;
        out.bed = Double.NaN;
        out.channelWidth = Double.NaN;
        out.stream = -1;
        out.lake = -1;
        out.relict = -1;
        out.terraceLevel = 0;
        out.entrenched = -1;
        out.cliffBand = false;
        out.softBankSupport = false;
        out.floor = Double.NaN;
        out.relative = base;
        out.distanceToWater = rp.waterSearch;
        out.sideCut = 0.0;
        out.alluvium = 0.0;
        if (out.pointDetail) {
            out.geometrySegment = -1;
            out.geometryParameter = Double.NaN;
            out.depositSource = -1;
            out.laidThickness = 0;
        }

        double u = (x - h.originX) * invSpacing;
        double v0 = (z - h.originZ) * invSpacing;
        int iu = (int) Math.floor(u);
        int iv = (int) Math.floor(v0);
        if (iu < 0 || iv < 0 || iu >= h.width || iv >= h.height) return;
        int tx = iu / StoredForm.TILE;
        int tz = iv / StoredForm.TILE;
        StoredForm.Tile t = tiles.tile(tx, tz);
        if (t == null) return;
        int ox = tx * StoredForm.TILE - StoredForm.APRON_LO;
        int oz = tz * StoredForm.TILE - StoredForm.APRON_LO;
        int edge = StoredForm.EDGE;
        int nearX = (int) Math.floor(u + 0.5);
        int nearZ = (int) Math.floor(v0 + 0.5);
        int nearest = (nearZ - oz) * edge + (nearX - ox);
        int nearFlags = t.flags[nearest];
        if ((nearFlags & StoredForm.OWNED) == 0) return;
        out.owned = true;
        if (t.alluvium != null) out.alluvium = (t.alluvium[nearest] & 0xff) * StoredForm.ALLUVIUM_QUANTUM;
        if (shoreRead == ShoreRead.CHECK_BASE && refinedShore != null && !bare) {
            shore = refinedShore.at(x, z, base);
        }
        if (shore != null) {
            if (trace != null) trace.floorUsed = true;
            double bed = rp.c4Hydraulics && rp.sameLakeInletBed
                ? sameLakeInletBed(x, z, shore.lake(), shore.level(), shore.bed(), t) : shore.bed();
            wetted(out, base, bed, shore.level(), BlockSample.LAKE);
            out.lake = shore.lake();
            return;
        }

        byte[] flags2 = t.flags2;
        double support = rp.confinedTerrainWrites ? writeSupport(t, nearest, u - nearX, v0 - nearZ) : 1.0;

        double fu = u - iu;
        double fv = v0 - iv;
        double[] wu = out.wu;
        double[] wv = out.wv;
        CubicBSpline.weights(fu, wu);
        long zWeights = Double.doubleToRawLongBits(fv);
        if (!out.hasZWeights || out.zWeightBits != zWeights) {
            CubicBSpline.weights(fv, wv);
            out.zWeightBits = zWeights;
            out.hasZWeights = true;
        }
        double dzq = 0.0;
        double floorW = 0.0;
        double plainWeight = 0.0, plainHeight = 0.0;
        double lakeW = 0.0;
        int firstRow = (iv - 1 - oz) * edge + (iu - 1 - ox);
        if (out.pointDetail && support > 0.0 && t.landLaid != null) {
            measureDeposit(t, firstRow, iu, iv, support, out);
        }
        // Revision 5b: one look at the support's OR of flags2; supports without deposits do no 5b work.
        int g4 = t.support2 == null ? 0 : t.support2[firstRow];
        short[] belt = (g4 & StoredForm.SUPPORT_BELT) == 0 ? null : t.beltCorrection;
        boolean terrace = support > 0.0 && withTerraces && (g4 & StoredForm.TERRACE_MASK) != 0;
        double strength = terrace && h.terraceDrainage != null ? h.terraceDrainage.strength(x, z) : 1.0;
        boolean partialTerrace = strength > 0.0 && strength < 1.0;
        boolean exclusiveFloor = false;
        boolean raised = (g4 & StoredForm.RAISED) != 0;
        boolean deposits = support > 0.0 && !bare && (g4 & StoredForm.DEPOSIT) != 0;
        int floorMask = (deposits ? StoredForm.DEPOSIT : 0) | (terrace && strength > 0.0 ? StoredForm.TERRACE_MASK : 0);
        // Revision 5b: a block whose base is at or above sea level takes no sea node's dz (its shoal): shoals build no beach.
        boolean dryBase = raised && (bare || base >= h.seaLevel);
        int flags = footprintFlags(t.flags, firstRow);
        boolean coastal = (flags & StoredForm.OCEAN) != 0;
        if (belt == null && !(dryBase && coastal)) {
            dzq = interpolate(t.dz, firstRow, wu, wv);
        } else {
            for (int b = 0; b < 4; b++) {
                int row = firstRow + b * edge;
                double rowDz = 0.0;
                for (int a = 0; a < 4; a++) {
                    int e = row + a;
                    if (!dryBase || (t.flags[e] & StoredForm.OCEAN) == 0) {
                        rowDz += wu[a] * (t.dz[e] + (belt == null ? 0 : belt[e]));
                    }
                }
                dzq += wv[b] * rowDz;
            }
        }
        if ((flags & (StoredForm.FLOODPLAIN | StoredForm.FILLED | StoredForm.LAKE)) != 0 || floorMask != 0) {
            for (int b = 0; b < 4; b++) {
                int row = firstRow + b * edge;
                for (int a = 0; a < 4; a++) {
                    int e = row + a;
                    int f = t.flags[e];
                    boolean ordinaryFloor = (f & (StoredForm.FLOODPLAIN | StoredForm.FILLED)) != 0;
                    if (ordinaryFloor || (floorMask != 0 && (flags2[e] & floorMask) != 0)) {
                        double weight = wv[b] * wu[a];
                        floorW += weight;
                        if ((f & StoredForm.FLOODPLAIN) != 0) {
                            plainWeight += weight;
                            plainHeight += weight * t.zFinal[e];
                        }
                        if (partialTerrace && !ordinaryFloor && weight > 0.0
                            && (!deposits || (flags2[e] & StoredForm.DEPOSIT) == 0)) {
                            exclusiveFloor = true;
                        }
                    }
                    if ((f & StoredForm.LAKE) != 0) lakeW += wv[b] * wu[a];
                }
            }
        }
        double dz = dzq * StoredForm.DZ_QUANTUM * support;
        floorW *= support;
        if (trace != null) {
            trace.tile = t;
            trace.firstRow = firstRow;
            trace.coastal = coastal;
            trace.raised = raised;
            trace.oceanExcluded = dryBase;
            trace.floorUsed = floorW > 0.0;
            trace.dz = dz;
        }
        double hgt = base + dz;
        // Subtract the same land deposit from both surfaces that the floor rule can blend.
        double laidHeight = 0.0;
        if (bare && support > 0.0 && t.landLaid != null) {
            for (int b = 0; b < 4; b++) {
                int row = firstRow + b * edge;
                double laidRow = 0.0;
                for (int a = 0; a < 4; a++) laidRow += wu[a] * t.landLaid[row + a];
                laidHeight += wv[b] * laidRow;
            }
            laidHeight *= support;
            hgt -= laidHeight;
        }
        double zf = Double.NaN;
        if (floorW > 0.0 || lakeW > 0.0) {
            zf = interpolate(t.zFinal, firstRow, wu, wv) * StoredForm.Z_QUANTUM;
            if (dryBase) {
                double shoal = 0.0;
                if (coastal) {
                    for (int b = 0; b < 4; b++) {
                        int row = firstRow + b * edge;
                        for (int a = 0; a < 4; a++) if ((t.flags[row + a] & StoredForm.OCEAN) != 0) shoal += wv[b] * wu[a] * t.dz[row + a];
                    }
                }
                zf -= shoal * StoredForm.DZ_QUANTUM + laidHeight;
            }
        }
        if (floorW > 0.0) {
            double w = Math.min(1.0, floorW * 1.5);
            // In a narrow spillway the full stencil also samples the high
            // sides. The floodplain's share of the reference cannot exceed
            // the contribution of its own controls. Apply one reference to
            // cuts and lifts alike, so a low point and its drainage path see
            // the same surface. Water keeps the original bed reference.
            double target = zf;
            if (rp.c4Hydraulics && plainWeight > 0) {
                double excess = plainWeight * (zf + laidHeight) - plainHeight * StoredForm.Z_QUANTUM;
                target -= Math.max(0, excess);
            }
            double damped = hgt + w * (1.0 - rp.floorDetailKeep) * (target - hgt);
            // Below the planed surface a floor keeps at most floorHollowDepth of the base's detail: a floodplain buries hollows,
            // and the world's base carries its tile filters' cut, which the lattice base the solver planed from does not.
            if (hgt < target) damped = Math.max(damped, hgt + w * (target - rp.floorHollowDepth - hgt));
            hgt = damped;
        }

        double maxLevel = Double.NEGATIVE_INFINITY;
        if (lakeW > 0.0) {
            int wet = lakeWet(t, u, v0, iu, iv, ox, oz);
            if (wet >= 0 && !(rp.lakeStrip > 0.0 && lowerChannelNear(x, z, v.lakeLevel[wet], out))) {
                if (trace != null) trace.floorUsed = true;
                double level = v.lakeLevel[wet];
                double bed = Math.min(zf, level - rp.edgeDepth);
                if (rp.sameLakeInletBed) bed = sameLakeInletBed(x, z, wet, level, bed, t);
                wetted(out, base, bed, level, BlockSample.LAKE);
                out.lake = wet;
                return;
            }
            maxLevel = maxLakeLevel(t, iu, iv, ox, oz);
        }
        double lakeDistance = waterDistance ? lakeDistance(t, u, v0, iu, iv, ox, oz) : 0.0;
        out.softBankSupport = support > 0.0 && rp.c4Hydraulics && lakeW == 0.0
            && (nearFlags & (StoredForm.FLOODPLAIN | StoredForm.FILLED | StoredForm.WALL)) == StoredForm.FLOODPLAIN
            && (t.flags2 == null || (t.flags2[nearest] & (StoredForm.TERRACE_MASK | StoredForm.ENTRENCHED)) == 0);

        // Channels: the nearest segment relative to its wetted half-width decides wetting, level and the relative bank blend.
        // Bank floors: per stream its nearest segment, plus every segment within RING_BLOCKS of its wetted edge.
        // Revision 5a (sideReach > 0): per stream the bank floor of its segment nearest by wetted edge, from the smoothed long
        // profile; the ring floor after the loop from the wetted 4-neighbours' own levels; the valley side from the nearest
        // segment and, where the width grows within reach, the wider ones within their cap, the largest lowering of all.
        boolean side = rp.sideReach > 0.0;
        boolean section = side && sections;
        boolean ordinarySides = !section || !rp.c4Hydraulics;
        double floorAbs = Double.NEGATIVE_INFINITY;
        int bestQ = -1;
        double bestNd = Double.POSITIVE_INFINITY;
        double bestT = 0.0;
        double bestD = 0.0;
        double bestHw = 0.0;
        int edgeQ = -1;
        double edgeE = Double.POSITIVE_INFINITY;
        double edgeT = 0.0;
        double edgeW = 0.0;
        boolean manyCandidates = false;
        int grooveQ = -1;
        double grooveNd = Double.POSITIVE_INFINITY;
        double grooveT = 0.0;
        out.candidateCount = 0;
        out.sideMost = 0.0;
        out.sideShare = Double.POSITIVE_INFINITY;
        out.sideWide = 0.0;
        out.floorTop = Double.NEGATIVE_INFINITY;
        out.floorE = 0.0;
        out.floorStream = -1;
        double channelDistance = rp.waterSearch;
        boolean gorgeCandidates = false;
        int cx = (int) Math.floor((x - v.indexOriginX) / ChannelVectors.INDEX_CELL);
        int cz = (int) Math.floor((z - v.indexOriginZ) / ChannelVectors.INDEX_CELL);
        if (cx >= 0 && cz >= 0 && cx < v.cellsX && cz < v.cellsZ) {
            int c = cz * v.cellsX + cx;
            gorgeCandidates = gorgeCells != null && gorgeCells[c];
            if (section) DryBankCut.begin(out, hgt);
            if (out.rockTile != t) out.supportCenter = -1;
            out.rockTile = t;
            out.rockRow = firstRow;
            out.rockHard = t.rock == null ? 0.0 : -1.0;
            int streamEnd = -1;
            double nearE = Double.POSITIVE_INFINITY;
            double nearWl = 0.0;
            double nearS = 1.0;
            double ringFloor = Double.NEGATIVE_INFINITY;
            int nearQ = -1;
            double wideW = 0.0;
            double nearT = 0.0;
            double nearW = 0.0;
            int streamFrom = v.cellStart[c];
            boolean checkWet = pending != null && side;
            boolean skipDry = false;
            for (int k = v.cellStart[c], e = v.cellStart[c + 1]; k < e; k++) {
                int q = v.cellSegment[k];
                if (!inOrdinaryCell(q, cx, cz)) continue;
                if (dryAt != null && dryAt[q]) {
                    // Revision 5c: a dry relict reach is no water: it gives no level, floor or side, only its band.
                    double gx0 = v.x[q];
                    double gz0 = v.z[q];
                    double gex = v.x[q + 1] - gx0;
                    double gez = v.z[q + 1] - gz0;
                    double glen2 = gex * gex + gez * gez;
                    double gt = projectionT(x - gx0, z - gz0, gex, gez, glen2);
                    double gpx = gx0 + gt * gex - x;
                    double gpz = gz0 + gt * gez - z;
                    double gw = v.width[q] + gt * (v.width[q + 1] - v.width[q]);
                    double gnd = Math.sqrt(gpx * gpx + gpz * gpz) / Math.max(0.5 * gw, rp.minHalfWidth);
                    if (gnd < grooveNd) {
                        grooveNd = gnd;
                        grooveQ = q;
                        grooveT = gt;
                    }
                    continue;
                }
                if (checkWet) {
                    Outlet head = pending[streamAt[q]];
                    if (head != null && head.confirmed == null) {
                        skipDry = bestNd < 1.0 || wetAhead(x, z, cx, cz, k, e);
                        checkWet = false;
                    }
                }
                if (!skipDry && ordinarySides && q >= streamEnd) {
                    if (!side) floorAbs = Math.max(floorAbs, streamFloor(nearWl, nearS, ringFloor));
                    else if (nearQ >= 0 && sideAt(nearQ, nearE, nearW, wideW, hgt, gorgeCandidates)) {
                        floorAbs = Math.max(floorAbs, streamSide(nearQ, nearT, nearE, nearW, wideW, hgt, x, z,
                            cx, cz, streamFrom, k, gorgeCandidates, out));
                    }
                    streamEnd = v.start[streamOf(q) + 1];
                    nearE = Double.POSITIVE_INFINITY;
                    nearS = 1.0;
                    ringFloor = Double.NEGATIVE_INFINITY;
                    nearQ = -1;
                    wideW = 0.0;
                    streamFrom = k;
                }
                double x0 = v.x[q];
                double z0 = v.z[q];
                double ex = v.x[q + 1] - x0;
                double ez = v.z[q + 1] - z0;
                double len2 = ex * ex + ez * ez;
                double tt = projectionT(x - x0, z - z0, ex, ez, len2);
                double px = x0 + tt * ex - x;
                double pz = z0 + tt * ez - z;
                double d = Math.sqrt(px * px + pz * pz);
                double w = v.width[q] + tt * (v.width[q + 1] - v.width[q]);
                double hw = Math.max(0.5 * w, rp.minHalfWidth);
                // The normalized winner in side mode is only used to wet the block.
                // The older bank blend also needs its dry winner.
                if (!side || !(hw > 0.0) || d < hw) {
                    double nd = d / hw;
                    if (nd < bestNd) {
                        bestNd = nd;
                        bestQ = q;
                        bestT = tt;
                        bestD = d;
                        bestHw = hw;
                    }
                }
                // Once certainly wet, no dry profile is consumed. Still test
                // every subsequent segment for a strictly better wet winner.
                if (skipDry || section && bestNd < 1.0) continue;
                if (waterDistance && d - hw < channelDistance) channelDistance = Math.max(0.0, d - hw);
                if (side && d < ringBand[q]) {
                    if (out.candidateCount < out.candidates.length) out.candidates[out.candidateCount++] = q;
                    else manyCandidates = true;
                }
                if (d >= hw) {
                    double edgeDist = d - hw;
                    if (side) {
                        // Revision 5a: a segment further than its own cap takes no part, so a stream's nearest segment is the
                        // same in every index cell (the index lists a segment for all blocks within that cap).
                        double cap = rp.sideReach + Math.max(rp.bankBlendWidths * w, rp.minBankBlocks);
                        if (edgeDist < cap) {
                            if (section) {
                                double top = sectionLevel(q, tt) + rp.freeboard;
                                DryBankCut.include(out, rp, q, tt, edgeDist, hgt, top, cap);
                            }
                            if (ordinarySides && w > wideW) wideW = w;
                            if (ordinarySides && edgeDist < nearE) {
                                nearE = edgeDist;
                                nearQ = q;
                                nearT = tt;
                                nearW = w;
                            }
                        }
                    } else {
                        double s = edgeDist / Math.max(rp.bankBlendWidths * w, rp.minBankBlocks);
                        if (edgeDist < nearE) {
                            nearE = edgeDist;
                            nearS = s;
                            nearWl = v.water[q] + tt * (v.water[q + 1] - v.water[q]);
                        }
                        if (edgeDist < RING_BLOCKS && s < 1.0) {
                            double up = len2 > 0.0 ? Math.max(0.0, tt - 1.01 / Math.sqrt(len2)) : 0.0;
                            double wl = v.water[q] + up * (v.water[q + 1] - v.water[q]);
                            ringFloor = Math.max(ringFloor, wl + rp.freeboard * (1.0 - s));
                        }
                    }
                    if (edgeDist < edgeE) {
                        edgeE = edgeDist;
                        edgeQ = q;
                        edgeT = tt;
                        edgeW = w;
                    }
                }
            }
            if (!side) floorAbs = Math.max(floorAbs, streamFloor(nearWl, nearS, ringFloor));
            else if (!skipDry && nearQ >= 0 && sideAt(nearQ, nearE, nearW, wideW, hgt, gorgeCandidates)) {
                floorAbs = Math.max(floorAbs, streamSide(nearQ, nearT, nearE, nearW, wideW, hgt, x, z,
                    cx, cz, streamFrom, v.cellStart[c + 1], gorgeCandidates, out));
            }
        }
        if (bestQ >= 0) {
            int q = bestQ;
            double wl = v.water[q] + bestT * (v.water[q + 1] - v.water[q]);
            double w = v.width[q] + bestT * (v.width[q + 1] - v.width[q]);
            if (bestNd < 1.0) {
                // Revision 4: within a bend run the level is the run's downstream one; near a vertex a block on the inner side
                // projects behind its downstream neighbour, and a sloped level there would rise from one block to the next.
                wl = effectiveLevel(q, bestT);
                double depth = v.depth[q] + bestT * (v.depth[q + 1] - v.depth[q]);
                double e = Math.min(rp.edgeDepth, depth);
                double r2 = bestNd * bestNd;
                double bed = wl - (e + (depth - e) * (1.0 - r2 * r2));
                // Revision 4: where the composed ground lies below the water (a mouth over a deeper sea or lake floor), the bed
                // follows that ground instead of raising it.
                if (hgt < wl) bed = Math.min(bed, hgt);
                byte kd = kindAt == null ? ChannelVectors.KIND_ACTIVE : kindAt[q];
                wetted(out, base, bed, wl, kd == ChannelVectors.KIND_ACTIVE ? BlockSample.CHANNEL : kd == ChannelVectors.KIND_OXBOW ? BlockSample.OXBOW
                    : kd == ChannelVectors.KIND_WETLAND ? BlockSample.WETLAND : BlockSample.OPEN_BRANCH);
                out.channelWidth = w;
                out.stream = streamOf(q);
                chosenGeometry(out, q, bestT);
                if (gorgeCandidates) out.entrenched = gorge(q) ? out.stream : -1;
                out.cliffBand = false;
                if (kd != ChannelVectors.KIND_ACTIVE) out.relict = out.stream;
                if (t.joins != null && withJoins) t.joins.apply(x, z, base, out);
                return;
            }
            double s = (bestD - bestHw) / Math.max(rp.bankBlendWidths * w, rp.minBankBlocks);
            if (!side && support > 0.0 && s < 1.0 && hgt >= h.seaLevel) {
                double smooth = s * s * (3.0 - 2.0 * s);
                double top = wl + rp.freeboard;
                double blended = top + (hgt - top) * smooth;
                if (rp.c4Hydraulics) blended = Math.min(blended, hgt);
                hgt = support == 1.0 ? blended : hgt + support * (blended - hgt);
                out.landform = BlockSample.BANK;
                out.channelWidth = w;
                out.stream = v.streamOf(q);
                chosenGeometry(out, q, bestT);
            }
        }
        if (side && edgeQ >= 0) {
            double zone = Math.max(rp.bankBlendWidths * edgeW, rp.minBankBlocks);
            // The ring: a dry block beside channel water takes that water, at the wetted 4-neighbours' own levels, as its
            // reference and its floor; the bank floors of other reaches and streams do not reach into it.
            double ring = Double.NEGATIVE_INFINITY;
            if (out.candidateCount > 0) {
                for (int k = 0; k < 4; k++) {
                    int nx = x + OFFSET_X[k];
                    int nz = z + OFFSET_Z[k];
                    double wl = channelWater(nx, nz, out, manyCandidates);
                    if (wl > ring && !(lakeW > 0.0 && lakeAt(nx, nz, t) >= 0)) {
                        ring = wl;
                        out.ringSegment = out.waterSegment;
                        out.ringParameter = out.waterParameter;
                    }
                }
            }
            boolean ringed = ring > Double.NEGATIVE_INFINITY;
            double ringFloor = Double.NEGATIVE_INFINITY;
            double ringLimit = Double.POSITIVE_INFINITY;
            // Beside a step of the water the bank does not step with it: it is at least the smoothed level of that reach.
            if (ringed) {
                double reference = referenceLevel(out.ringSegment, parameterOn(out.ringSegment, x, z), 0.0);
                ringFloor = Math.max(ring, reference) + rp.freeboard * (1.0 - Math.min(1.0, edgeE / zone));
                double localTop = ring + rp.freeboard;
                // A low bank already beside its own water needs only freeboard or the bounded valley-side floor.
                if (rp.localBankFreeboard && ringFloor > localTop && hgt >= ring && hgt <= localTop
                        && lakeW == 0.0 && !gorge(edgeQ)) {
                    ringLimit = localTop;
                }
            }
            boolean activeSide = section ? out.highSegment >= 0 : out.sideShare < 1.0;
            if ((support > 0.0 || ringed || section) && activeSide && hgt >= h.seaLevel) {
                // The valley side: the lowest of the sides of the streams around (a ring block is then held by its ring
                // floor). Ground below the profile is left as it is.
                if (section) {
                    out.sideCut = DryBankCut.section(out, rp, hgt, support, ring, t, nearest,
                        u - nearX, v0 - nearZ, h.spacing, h, tiles);
                    if (rp.c4Hydraulics && rp.confinedTerrainWrites && out.sideCut < out.sideMost) {
                        out.sideCut = Math.max(out.sideCut, DryBankCut.toe(out, rp, hgt, ring));
                    }
                    out.sideMost = 0;
                    if (out.sideCut > 0) sectionMaterial(hgt, ring, x, z, out);
                    hgt -= out.sideCut;
                } else if (out.sideMost > 0.0) {
                    out.sideCut = DryBankCut.MODE == DryBankCut.OFF && DryBankCut.applies(v)
                        ? 0.0 : out.sideMost * support;
                    hgt -= out.sideCut;
                }
                if (edgeE < zone) {
                    out.landform = BlockSample.BANK;
                    out.channelWidth = edgeW;
                    out.stream = v.streamOf(edgeQ);
                    chosenGeometry(out, edgeQ, edgeT);
                }
            }
            if (floorAbs > (ringed ? ringLimit : hgt)) {
                out.edgeStream = streamAt[edgeQ];
                out.edgeLevel = edgeE < zone ? effectiveLevel(edgeQ, edgeT) : Double.NEGATIVE_INFINITY;
                out.edgeDx = v.x[edgeQ] + edgeT * ((double) v.x[edgeQ + 1] - v.x[edgeQ]) - x;
                out.edgeDz = v.z[edgeQ] + edgeT * ((double) v.z[edgeQ + 1] - v.z[edgeQ]) - z;
                floorAbs = Math.min(floorAbs, floorCap(x, z, out));
            }
            if (rp.c4Hydraulics) {
                // Optional bank crowns require a paid exact row. Keep the seal of the actual cardinal water.
                floorAbs = ringed ? Math.min(ringFloor, ring + rp.freeboard) : Double.NEGATIVE_INFINITY;
            } else if (ringed) {
                floorAbs = ringFloor > ringLimit ? Math.min(ringFloor, Math.max(ringLimit, floorAbs)) : ringFloor;
            } else if (support < 1.0) {
                floorAbs = support == 0.0 || floorAbs <= hgt ? Double.NEGATIVE_INFINITY : hgt + support * (floorAbs - hgt);
            }
        }
        if (!side && rp.c4Hydraulics) floorAbs = Double.NEGATIVE_INFINITY;
        // Revision 5c: inside the band of a dry relict reach. A paleochannel is a groove in the dry ground, its depth at the
        // centre falling to nothing at the band's edge, cut before the floors and the land guard (a bank or shore floor
        // still raises the block, land stays land); a dry wetland keeps the ground and gives the surface class.
        boolean groove = grooveQ >= 0 && grooveNd < 1.0 && hgt >= h.seaLevel;
        if (groove) {
            if (kindAt[grooveQ] == ChannelVectors.KIND_PALEOCHANNEL) {
                double depth = v.depth[grooveQ] + grooveT * (v.depth[grooveQ + 1] - v.depth[grooveQ]);
                double r2 = 1.0 - grooveNd * grooveNd;
                hgt -= depth * r2 * r2;
            }
            out.relict = v.streamOf(grooveQ);
            if (out.pointDetail && out.geometrySegment < 0) chosenGeometry(out, grooveQ, grooveT);
        }
        if (waterDistance) out.distanceToWater = Math.min(channelDistance, lakeDistance);
        out.relative = hgt;
        // Land stays land: a dry block whose base is at or above sea level is not lowered below it (the solver never puts land
        // below sea level; only block-scale detail and the B-spline near ocean nodes can); it is set to sea level + landAboveSea.
        boolean land = rp.landAboveSea != 0.0 && base >= h.seaLevel;
        if (section && rp.c4Hydraulics && lakeW > 0 && maxLevel > Double.NEGATIVE_INFINITY
            && hgt > Math.max(h.seaLevel, maxLevel + rp.freeboard)) {
            double cut = shoreCut(x, z, hgt, t);
            if (cut > 0) {
                hgt -= cut;
                out.sideCut += cut;
                out.relative = hgt;
            }
        }
        if ((hgt >= h.seaLevel || land) && maxLevel > hgt) floorAbs = Math.max(floorAbs, shoreFloor(x, z, hgt, maxLevel, t, out));
        if ((hgt >= h.seaLevel || land) && floorAbs > Double.NEGATIVE_INFINITY) {
            out.floor = floorAbs;
            if (floorAbs > hgt) {
                hgt = floorAbs;
                out.absolute = true;
                out.landform = BlockSample.BANK;
            }
        }
        if (land && hgt < h.seaLevel) {
            hgt = h.seaLevel + rp.landAboveSea;
            out.absolute = true;
        }
        // Revision 5b, sea stays sea: next to sediment (a shoal, a fan at the coast) a block whose base lies below sea level is
        // not raised above sea level - edgeDepth (nor above its base, where that is higher): deposits build no new land at sea.
        // Land that the reading without the sediment already has (a floor at a mouth) stays land, and so does every block with
        // no sea node in its support (a hollow below sea level inland is not the sea).
        if (raised && coastal && !bare && base < h.seaLevel) {
            double cap = Math.max(Math.min(base, hgt), h.seaLevel - rp.edgeDepth);
            if (hgt > cap && (hgt < h.seaLevel || bareSea(x, z, base, out))) {
                hgt = cap;
                out.absolute = true;
            }
        }
        out.height = hgt;
        out.correction = hgt - base;
        if (hgt < h.seaLevel) {
            out.landform = BlockSample.SEA;
            out.water = h.seaLevel;
            out.bed = hgt;
            out.distanceToWater = 0.0;
            return;
        }
        if (terrace && !groove && out.landform != BlockSample.BANK) {
            TerraceRiser.apply(t, firstRow + edge + 1, fu, fv, invSpacing, rp.riserWidth, bare, base, exclusiveFloor ? 1.0 : strength, out);
        }
        if (exclusiveFloor) limitTerraceFloor(x, z, base, bare, strength, out, shoreRead);
        if (groove && out.landform != BlockSample.BANK) {
            out.landform = kindAt[grooveQ] == ChannelVectors.KIND_PALEOCHANNEL ? BlockSample.PALEOCHANNEL : BlockSample.WETLAND;
        }
        if (out.landform == BlockSample.NONE) {
            if (deposits && (flags2[nearest] & StoredForm.DEPOSIT) != 0) out.landform = BlockSample.DEPOSIT;
            else if ((nearFlags & StoredForm.FLOODPLAIN) != 0) out.landform = BlockSample.FLOODPLAIN;
            else if ((nearFlags & StoredForm.FILLED) != 0) out.landform = BlockSample.FILLED;
            else if ((nearFlags & StoredForm.WALL) != 0) out.landform = BlockSample.WALL;
        }
        if (t.joins != null && withJoins) t.joins.apply(x, z, base, out);
    }

    /** The certificate limits the whole added dry lift when a terrace alone supplies part of the floor. */
    private void limitTerraceFloor(int x, int z, double base, boolean bare, double strength, BlockSample out, ShoreRead shoreRead) {
        BlockSample reference = out.withoutTerraces;
        if (reference == null) out.withoutTerraces = reference = new BlockSample();
        // A hit returned above. Reuse the miss for this same-coordinate reference, except when
        // pre-filter marking skipped the outer lookup and the reference still needs its original check.
        sample(x, z, base, reference, bare, null, false, false, false,
            shoreRead == ShoreRead.BEFORE ? ShoreRead.CHECK_BASE : ShoreRead.RESOLVED, null);
        if (Double.isNaN(reference.water) && out.height > reference.height) {
            out.height = TerraceDrainage.blend(reference.height, out.height, strength);
            out.relative = TerraceDrainage.blend(reference.relative, out.relative, strength);
            out.correction = out.height - base;
            out.absolute |= reference.absolute;
        }
    }

    private static void chosenGeometry(BlockSample out, int segment, double parameter) {
        if (out.pointDetail) {
            out.geometrySegment = segment;
            out.geometryParameter = parameter;
        }
    }

    /** The old clamped quotient, with the two finite-length endpoint cases decided before division. */
    private static double projectionT(double x, double z, double ex, double ez, double length2) {
        if (!(length2 > 0.0)) return 0.0;
        double dot = x * ex + z * ez;
        if (dot > 0.0 && dot < length2) return dot / length2;
        if (length2 < Double.POSITIVE_INFINITY) {
            if (dot <= 0.0) return 0.0;
            if (dot >= length2) return 1.0;
        }
        return Math.max(0.0, Math.min(1.0, dot / length2));
    }

    private boolean bareSea(int x, int z, double base, BlockSample out) {
        BlockSample s = out.bare;
        if (s == null) out.bare = s = new BlockSample();
        sampleBare(x, z, base, s);
        return s.landform == BlockSample.SEA;
    }

    /** B-spline of the tile's rock values over the 4 x 4 support starting at firstRow, 0 .. 1. */
    private static double hardness(StoredForm.Tile t, int firstRow, double[] wu, double[] wv) {
        double sum = 0.0;
        for (int b = 0; b < 4; b++) {
            int row = firstRow + b * StoredForm.EDGE;
            double r = 0.0;
            for (int a = 0; a < 4; a++) r += wu[a] * (t.rock[row + a] & 0xFF);
            sum += wv[b] * r;
        }
        return sum / 255.0;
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
        return hardness(t, firstRow, wu, wv);
    }

    /** Bank floor of one stream: its nearest segment's when the cell is in that segment's bank zone, and the ring floors. */
    private double streamFloor(double nearWl, double nearS, double ringFloor) {
        return nearS < 1.0 ? Math.max(ringFloor, nearWl + rp.freeboard * (1.0 - nearS)) : ringFloor;
    }

    private static void wetted(BlockSample out, double base, double bed, double level, byte landform) {
        out.height = bed;
        out.absolute = true;
        out.correction = bed - base;
        out.water = level;
        out.bed = bed;
        out.relative = Double.NaN;
        out.landform = landform;
        out.distanceToWater = 0.0;
    }

    /**
     * Lake of a wetted lake cell at (u, v) in lattice cell (iu, iv), or -1. The lake is that of the nearest lake corner of the
     * cell (first in row order on ties); the cell is wetted where the bilinear interpolation of g over the cell's corners is
     * negative, g = zFinal - level on that lake's corners and max(zFinal - level, 0) on every other corner.
     */
    private int lakeWet(StoredForm.Tile t, double u, double v0, int iu, int iv, int ox, int oz) {
        if (t.lake == null) return -1;
        int e00 = (iv - oz) * StoredForm.EDGE + (iu - ox);
        double fu = u - iu;
        double fv = v0 - iv;
        int best = -1;
        double bestD = Double.POSITIVE_INFINITY;
        for (int c = 0; c < 4; c++) {
            int e = e00 + (c & 1) + (c >> 1) * StoredForm.EDGE;
            if ((t.flags[e] & StoredForm.LAKE) == 0 || t.lake[e] == 0) continue;
            double du = (c & 1) - fu;
            double dv = (c >> 1) - fv;
            double d = du * du + dv * dv;
            if (d < bestD) {
                bestD = d;
                best = t.lake[e] - 1;
            }
        }
        if (best < 0) return -1;
        double level = v.lakeLevel[best];
        if (Double.isNaN(level)) return -1;
        double g00 = cornerG(t, e00, best, level);
        double g10 = cornerG(t, e00 + 1, best, level);
        double g01 = cornerG(t, e00 + StoredForm.EDGE, best, level);
        double g11 = cornerG(t, e00 + StoredForm.EDGE + 1, best, level);
        double g = (g00 * (1.0 - fu) + g10 * fu) * (1.0 - fv) + (g01 * (1.0 - fu) + g11 * fu) * fv;
        return g < 0.0 ? best : -1;
    }

    private static double cornerG(StoredForm.Tile t, int e, int lake, double level) {
        double g = t.zFinal[e] * StoredForm.Z_QUANTUM - level;
        int f = t.flags[e];
        if ((f & StoredForm.LAKE) != 0 && t.lake[e] == lake + 1) return g;
        // A filled flat at the level (for example an epsilon-graded breach path across the lake) is lake surface: without
        // this its nodes, a hair above the level, would stand as single dry blocks in the water.
        if ((f & StoredForm.FILLED) != 0) return g - FLAT_AT_LEVEL;
        return Math.max(g, 0.0);
    }

    /** Highest level of the lakes with a node in the 4 x 4 support, or -infinity. */
    private double maxLakeLevel(StoredForm.Tile t, int iu, int iv, int ox, int oz) {
        double best = Double.NEGATIVE_INFINITY;
        if (t.lake == null) return best;
        for (int j = iv - 1; j <= iv + 2; j++) {
            for (int i = iu - 1; i <= iu + 2; i++) {
                int e = (j - oz) * StoredForm.EDGE + (i - ox);
                if ((t.flags[e] & StoredForm.LAKE) == 0 || t.lake[e] == 0) continue;
                double level = v.lakeLevel[t.lake[e] - 1];
                if (level > best) best = level;
            }
        }
        return best;
    }

    /** Lattice lake used by neighbouring floor and inlet rules. Certified shore facts affect their own columns. */
    private int lakeAt(int x, int z, StoredForm.Tile hint) {
        double u = (x - h.originX) * invSpacing;
        double v0 = (z - h.originZ) * invSpacing;
        int iu = (int) Math.floor(u);
        int iv = (int) Math.floor(v0);
        if (iu < 0 || iv < 0 || iu >= h.width || iv >= h.height) return -1;
        int tx = iu / StoredForm.TILE;
        int tz = iv / StoredForm.TILE;
        StoredForm.Tile t = hint.tx == tx && hint.tz == tz ? hint : tiles.tile(tx, tz);
        if (t == null) return -1;
        int ox = tx * StoredForm.TILE - StoredForm.APRON_LO;
        int oz = tz * StoredForm.TILE - StoredForm.APRON_LO;
        int nearest = ((int) Math.floor(v0 + 0.5) - oz) * StoredForm.EDGE + ((int) Math.floor(u + 0.5) - ox);
        if ((t.flags[nearest] & StoredForm.OWNED) == 0) return -1;
        return lakeWet(t, u, v0, iu, iv, ox, oz);
    }

    // One 16x16 field of nearest wet offsets. Each row, including the
    // search halo, fits in 48 bits. A hit pairs the 10-bit offset index
    // (796 offsets) with the lake number from this raster. No terrain
    // heights, tile references or results of applying a floor are cached.
    private static final class ShorePatch {
        static final int SLOTS = 64;
        static final long BYTES = AdaptiveLeaves.arrayBytes(8L * SLOTS)
            + SLOTS * (64L + AdaptiveLeaves.arrayBytes(8L * 48) + AdaptiveLeaves.arrayBytes(4L * 256));
        final long[] wet = new long[48];
        final int[] nearest = new int[256];
        int x, z;
        double reach;

        static ShorePatch[] create() {
            ShorePatch[] patches = new ShorePatch[SLOTS];
            for (int i = 0; i < patches.length; i++) patches[i] = new ShorePatch();
            return patches;
        }
    }

    private static final int SCALAR_SHORE = -2;
    private static final int OFFSET_MASK = 1023;

    // At a seam even a speculative probe past the first hit could decode
    // a damaged tile. Batch only if the entire halo belongs to the hint.
    private boolean localShore(int x, int z, StoredForm.Tile tile) {
        int i = (int) Math.floor((x - h.originX) * invSpacing);
        int j = (int) Math.floor((z - h.originZ) * invSpacing);
        return i >= 0 && j >= 0 && i < h.width && j < h.height
            && i / StoredForm.TILE == tile.tx && j / StoredForm.TILE == tile.tz;
    }

    private int nearestShore(int x, int z, StoredForm.Tile tile) {
        if (shorePatches == null) return SCALAR_SHORE;
        int left = x & ~15, top = z & ~15;
        double reach = Math.clamp(rp.lakeShoreReach, 1.0, 16.0);
        int hash = (x >> 4) * 0x9e3779b9 + (z >> 4) * 0x85ebca6b;
        ShorePatch patch = shorePatches[hash >>> 26];
        synchronized (patch) {
            if (patch.x != left || patch.z != top || patch.reach != reach) {
                int r = (int) reach;
                if (left < Integer.MIN_VALUE + r || top < Integer.MIN_VALUE + r
                        || left > Integer.MAX_VALUE - 15 - r || top > Integer.MAX_VALUE - 15 - r
                        || !localShore(left - r, top - r, tile) || !localShore(left + 15 + r, top + 15 + r, tile)) {
                    return SCALAR_SHORE;
                }
                patch.reach = 0;
                fillShore(patch, left, top, r, reach, tile);
                patch.x = left;
                patch.z = top;
                patch.reach = reach;
            }
            return patch.nearest[(z & 15) * 16 + (x & 15)];
        }
    }

    private void fillShore(ShorePatch patch, int left, int top, int r, double reach, StoredForm.Tile tile) {
        int span = 16 + 2 * r;
        for (int row = 0; row < span; row++) {
            long wet = 0;
            for (int col = 0; col < span; col++) {
                if (lakeAt(left - r + col, top - r + row, tile) >= 0) wet |= 1L << col;
            }
            patch.wet[row] = wet;
        }
        java.util.Arrays.fill(patch.nearest, -1);
        for (int row = 0; row < 16; row++) {
            int remaining = 0xffff;
            // Match 16 searches at once, in the original distance, z, x
            // order. Never replace an earlier hit, even for a higher lake.
            for (int k = 0; remaining != 0 && k < OFFSET_D.length && OFFSET_D[k] <= reach; k++) {
                int hit = remaining & (int) (patch.wet[row + r + OFFSET_Z[k]] >>> (r + OFFSET_X[k]));
                remaining ^= hit;
                for (; hit != 0; hit &= hit - 1) {
                    int col = Integer.numberOfTrailingZeros(hit);
                    int lake = lakeAt(left + col + OFFSET_X[k], top + row + OFFSET_Z[k], tile);
                    patch.nearest[16 * row + col] = (lake << 10) | k;
                }
            }
        }
    }

    // Use the same wetted columns as the lower shore constraint. A lake at
    // another elevation never gets to cut through the closest shore.
    private double shoreCut(int x, int z, double surface, StoredForm.Tile t) {
        int first = nearestShore(x, z, t);
        if (first == -1) return 0;
        int from = first == SCALAR_SHORE ? 0 : first & OFFSET_MASK;
        for (int k = from; k < OFFSET_D.length && OFFSET_D[k] <= rp.lakeShoreReach; k++) {
            int id = first == SCALAR_SHORE ? lakeAt(x + OFFSET_X[k], z + OFFSET_Z[k], t) : first >>> 10;
            if (id < 0) continue;
            return DryBankCut.contact(surface, v.lakeLevel[id] + rp.freeboard,
                OFFSET_D[k] - 1, rp.lakeShoreReach, rp.sideWallSlope);
        }
        return 0;
    }

    /**
     * Lake shore floor of a dry block lower than maxLevel: the highest level of a wetted lake 4-neighbour; without one, the
     * level of the nearest wetted lake cell within lakeShoreReach less lakeShoreFall per block beyond the first; else none.
     * Sets out.lake to the lake that gives the floor.
     */
    private double shoreFloor(int x, int z, double hgt, double maxLevel, StoredForm.Tile t, BlockSample out) {
        int first = nearestShore(x, z, t);
        if (first == -1) return Double.NEGATIVE_INFINITY;
        int from = first == SCALAR_SHORE ? 0 : first & OFFSET_MASK;
        double best = Double.NEGATIVE_INFINITY;
        int lake = -1;
        for (int k = from; k < 4; k++) {
            int id = first >= 0 && k == from ? first >>> 10 : lakeAt(x + OFFSET_X[k], z + OFFSET_Z[k], t);
            if (id >= 0 && v.lakeLevel[id] > best) {
                best = v.lakeLevel[id];
                lake = id;
            }
        }
        if (lake < 0) {
            for (int k = Math.max(4, from); k < OFFSET_D.length && OFFSET_D[k] <= rp.lakeShoreReach; k++) {
                double drop = rp.lakeShoreFall * (OFFSET_D[k] - 1.0);
                if (maxLevel - drop <= hgt) break;
                int id = first >= 0 && k == from ? first >>> 10 : lakeAt(x + OFFSET_X[k], z + OFFSET_Z[k], t);
                if (id >= 0) {
                    best = v.lakeLevel[id] - drop;
                    lake = id;
                    break;
                }
            }
        }
        if (lake >= 0) out.lake = lake;
        return best;
    }

    /**
     * Approximate distance to a lake: the distance to the nearest lake node within nodes floor(u) - 2 .. floor(u) + 3 less half
     * a spacing (the lake edge lies about half a spacing beyond its outer nodes), capped at waterSearch. Lakes beyond that
     * window are at least 1.5 spacings away and are not seen.
     */
    private double lakeDistance(StoredForm.Tile t, double u, double v0, int iu, int iv, int ox, int oz) {
        if (t.lake == null) return rp.waterSearch;
        double best = Double.POSITIVE_INFINITY;
        for (int j = iv - 2; j <= iv + 3; j++) {
            for (int i = iu - 2; i <= iu + 3; i++) {
                int e = (j - oz) * StoredForm.EDGE + (i - ox);
                if ((t.flags[e] & StoredForm.LAKE) == 0) continue;
                double d = (i - u) * (i - u) + (j - v0) * (j - v0);
                if (d < best) best = d;
            }
        }
        if (best == Double.POSITIVE_INFINITY) return rp.waterSearch;
        return Math.min(rp.waterSearch, Math.max(0.0, (Math.sqrt(best) - 0.5) * h.spacing));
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
        out.owned = touches(minX, minZ, maxX, maxZ);
        out.channel = false;
        out.lake = false;
        out.water = BlockSample.NONE;
        out.level = Double.NaN;
        out.width = Double.NaN;
        out.stream = -1;
        out.lakeIndex = -1;
        if (!out.owned) return;
        double cx = 0.5 * (minX + maxX);
        double cz = 0.5 * (minZ + maxZ);
        // Lakes: lake nodes within 1.5 spacings of the square; the one nearest the centre gives the level.
        double half = 1.5 * h.spacing;
        int i0 = Math.max(0, (int) Math.ceil((minX - half - h.originX) * invSpacing));
        int i1 = Math.min(h.width - 1, (int) Math.floor((maxX + half - h.originX) * invSpacing));
        int j0 = Math.max(0, (int) Math.ceil((minZ - half - h.originZ) * invSpacing));
        int j1 = Math.min(h.height - 1, (int) Math.floor((maxZ + half - h.originZ) * invSpacing));
        double bestLake = Double.POSITIVE_INFINITY;
        if (refinedShore != null) {
            var shore = refinedShore.nearest(minX, minZ, maxX, maxZ, cx, cz);
            if (shore != null && owned(shore.x(), shore.z())) {
                out.lake = true;
                out.lakeIndex = shore.lake();
                double dx = shore.x() - cx, dz = shore.z() - cz;
                bestLake = dx * dx + dz * dz;
            }
        }
        for (int j = j0; j <= j1; j++) {
            for (int i = i0; i <= i1; i++) {
                StoredForm.Tile t = tiles.tile(i / StoredForm.TILE, j / StoredForm.TILE);
                if (t == null || t.lake == null) continue;
                int e = (j - (t.tz * StoredForm.TILE - StoredForm.APRON_LO)) * StoredForm.EDGE
                    + (i - (t.tx * StoredForm.TILE - StoredForm.APRON_LO));
                if ((t.flags[e] & StoredForm.LAKE) == 0 || t.lake[e] == 0) continue;
                double dx = h.originX + i * h.spacing - cx;
                double dz = h.originZ + j * h.spacing - cz;
                double d = dx * dx + dz * dz;
                if (d < bestLake && !Double.isNaN(v.lakeLevel[t.lake[e] - 1])) {
                    bestLake = d;
                    out.lake = true;
                    out.lakeIndex = t.lake[e] - 1;
                }
            }
        }
        // Channels: segments of the index cells under the square whose wetted band reaches it.
        int ca = Math.max(0, (int) Math.floor((minX - v.indexOriginX) / ChannelVectors.INDEX_CELL));
        int cb = Math.min(v.cellsX - 1, (int) Math.floor((maxX - v.indexOriginX) / ChannelVectors.INDEX_CELL));
        int za = Math.max(0, (int) Math.floor((minZ - v.indexOriginZ) / ChannelVectors.INDEX_CELL));
        int zb = Math.min(v.cellsZ - 1, (int) Math.floor((maxZ - v.indexOriginZ) / ChannelVectors.INDEX_CELL));
        double bestCentre = Double.POSITIVE_INFINITY;
        for (int cz2 = za; cz2 <= zb; cz2++) {
            for (int cx2 = ca; cx2 <= cb; cx2++) {
                int c = cz2 * v.cellsX + cx2;
                for (int k = v.cellStart[c], e = v.cellStart[c + 1]; k < e; k++) {
                    int q = v.cellSegment[k];
                    if (dryAt != null && dryAt[q]) continue;
                    double hw = Math.max(0.5 * Math.max(v.width[q], v.width[q + 1]), rp.minHalfWidth);
                    if (segmentToBox(v.x[q], v.z[q], v.x[q + 1], v.z[q + 1], minX, minZ, maxX, maxZ) >= hw) continue;
                    out.channel = true;
                    double ex = v.x[q + 1] - v.x[q];
                    double ez = v.z[q + 1] - v.z[q];
                    double len2 = ex * ex + ez * ez;
                    double tt = len2 > 0.0 ? ((cx - v.x[q]) * ex + (cz - v.z[q]) * ez) / len2 : 0.0;
                    tt = Math.max(0.0, Math.min(1.0, tt));
                    double px = v.x[q] + tt * ex - cx;
                    double pz = v.z[q] + tt * ez - cz;
                    double d = px * px + pz * pz;
                    double w = v.width[q] + tt * (v.width[q + 1] - v.width[q]);
                    if (Double.isNaN(out.width) || w > out.width) out.width = w;
                    if (d < bestCentre) {
                        bestCentre = d;
                        out.stream = v.streamOf(q);
                        out.level = v.water[q] + tt * (v.water[q + 1] - v.water[q]);
                    }
                }
            }
        }
        if (out.lake) {
            out.water = BlockSample.LAKE;
            out.level = v.lakeLevel[out.lakeIndex];
        } else if (out.channel) {
            out.water = BlockSample.CHANNEL;
        }
    }

    /** Distance from segment (x0, z0)-(x1, z1) to the box [minX, maxX] x [minZ, maxZ]; 0 when they meet. */
    static double segmentToBox(double x0, double z0, double x1, double z1, double minX, double minZ, double maxX, double maxZ) {
        if (inside(x0, z0, minX, minZ, maxX, maxZ) || inside(x1, z1, minX, minZ, maxX, maxZ)) return 0.0;
        if (crosses(x0, z0, x1, z1, minX, minZ, minX, maxZ) || crosses(x0, z0, x1, z1, maxX, minZ, maxX, maxZ)
            || crosses(x0, z0, x1, z1, minX, minZ, maxX, minZ) || crosses(x0, z0, x1, z1, minX, maxZ, maxX, maxZ)) {
            return 0.0;
        }
        double d = Math.min(pointToBox(x0, z0, minX, minZ, maxX, maxZ), pointToBox(x1, z1, minX, minZ, maxX, maxZ));
        d = Math.min(d, pointToSegment(minX, minZ, x0, z0, x1, z1));
        d = Math.min(d, pointToSegment(maxX, minZ, x0, z0, x1, z1));
        d = Math.min(d, pointToSegment(minX, maxZ, x0, z0, x1, z1));
        return Math.min(d, pointToSegment(maxX, maxZ, x0, z0, x1, z1));
    }

    private static boolean inside(double x, double z, double minX, double minZ, double maxX, double maxZ) {
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    private static double pointToBox(double x, double z, double minX, double minZ, double maxX, double maxZ) {
        double dx = Math.max(Math.max(minX - x, 0.0), x - maxX);
        double dz = Math.max(Math.max(minZ - z, 0.0), z - maxZ);
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static double pointToSegment(double px, double pz, double x0, double z0, double x1, double z1) {
        double ex = x1 - x0;
        double ez = z1 - z0;
        double len2 = ex * ex + ez * ez;
        double t = len2 > 0.0 ? ((px - x0) * ex + (pz - z0) * ez) / len2 : 0.0;
        t = Math.max(0.0, Math.min(1.0, t));
        double dx = x0 + t * ex - px;
        double dz = z0 + t * ez - pz;
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static boolean crosses(double ax, double az, double bx, double bz, double cx, double cz, double dx, double dz) {
        double d1 = orient(cx, cz, dx, dz, ax, az);
        double d2 = orient(cx, cz, dx, dz, bx, bz);
        double d3 = orient(ax, az, bx, bz, cx, cz);
        double d4 = orient(ax, az, bx, bz, dx, dz);
        return ((d1 > 0) != (d2 > 0)) && ((d3 > 0) != (d4 > 0));
    }

    private static double orient(double ax, double az, double bx, double bz, double cx, double cz) {
        return (bx - ax) * (cz - az) - (bz - az) * (cx - ax);
    }

    /** True when some block of the rectangle (inclusive block coordinates) is owned. */
    public boolean touches(int minX, int minZ, int maxX, int maxZ) {
        if (adaptiveFacts.blockFacts().touchesUnattached(minX, minZ,
                maxX == Integer.MAX_VALUE ? maxX : maxX + 1, maxZ == Integer.MAX_VALUE ? maxZ : maxZ + 1)) return true;
        int i0 = Math.max(0, (int) Math.floor((minX - h.originX) * invSpacing + 0.5));
        int i1 = Math.min(h.width - 1, (int) Math.floor((maxX - h.originX) * invSpacing + 0.5));
        int j0 = Math.max(0, (int) Math.floor((minZ - h.originZ) * invSpacing + 0.5));
        int j1 = Math.min(h.height - 1, (int) Math.floor((maxZ - h.originZ) * invSpacing + 0.5));
        for (int j = j0; j <= j1; j++) {
            for (int i = i0; i <= i1; i++) {
                StoredForm.Tile t = tiles.tile(i / StoredForm.TILE, j / StoredForm.TILE);
                if (t == null) continue;
                int e = (j - (t.tz * StoredForm.TILE - StoredForm.APRON_LO)) * StoredForm.EDGE
                    + (i - (t.tx * StoredForm.TILE - StoredForm.APRON_LO));
                if ((t.flags[e] & StoredForm.OWNED) != 0) return true;
            }
        }
        return false;
    }
}
