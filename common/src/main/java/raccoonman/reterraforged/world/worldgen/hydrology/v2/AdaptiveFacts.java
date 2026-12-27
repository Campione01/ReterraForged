package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Adaptive coverage, epoch history, detailed geometry and exact block facts carried by the stored form. */
public final class AdaptiveFacts {
    public static final int VERSION = 4;
    public static final AdaptiveFacts EMPTY = new AdaptiveFacts(null, List.of(), null, EpochHistoryFacts.EMPTY,
        LandformFacts.EMPTY, BlockFacts.EMPTY);

    private static final int LEGACY_VERSION = 1;
    private static final int EPOCH_HISTORY_VERSION = 2;
    static final int LANDFORM_VERSION = 3;
    private static final int HEADER_BYTES = 4 * Integer.BYTES;
    private static final int WET_COLUMN_BYTES = 3 * Integer.BYTES + 3 * Double.BYTES;
    static final int SPAN_HEADER_BYTES = 3 * Long.BYTES + 2 * Integer.BYTES;
    static final int MIN_SPAN_BYTES = SPAN_HEADER_BYTES + (2 * FineCorridor.Span.STRIDE + 1) * Double.BYTES;

    private final LakeShoreRefinement lakeShore;
    private final List<FineCorridor.Span> fineCorridors;
    private final AdaptiveCoverage coverage;
    // Regular publication owns its frozen columns independently of the live drainage graph.
    private final boolean independentCoverage;
    private final EpochHistoryFacts epochHistory;
    private final LandformFacts landformFacts;
    private final BlockFacts blockFacts;
    private volatile long retained;
    /** Encoded length of the landforms, 0 until it is known. Every piece of a payload asks for it, and counting them takes long. */
    private int landformLength;

    private AdaptiveFacts(LakeShoreRefinement lakeShore, List<FineCorridor.Span> fineCorridors, AdaptiveCoverage coverage,
                          EpochHistoryFacts epochHistory, LandformFacts landformFacts, BlockFacts blockFacts) {
        this(lakeShore, fineCorridors, coverage, epochHistory, landformFacts, blockFacts, false);
    }

    private AdaptiveFacts(LakeShoreRefinement lakeShore, List<FineCorridor.Span> fineCorridors, AdaptiveCoverage coverage,
                          EpochHistoryFacts epochHistory, LandformFacts landformFacts, BlockFacts blockFacts,
                          boolean independentCoverage) {
        this.independentCoverage = independentCoverage;
        this.lakeShore = lakeShore;
        this.fineCorridors = List.copyOf(fineCorridors);
        this.coverage = coverage;
        this.epochHistory = epochHistory;
        this.landformFacts = landformFacts;
        this.blockFacts = blockFacts;
        var owners = new HashSet<Long>();
        long previous = -1;
        for (var span : this.fineCorridors) {
            if (span.reach() <= previous || !owners.add(span.from())) {
                throw new IllegalArgumentException("fine corridors must be sorted with unique reaches and disjoint owning supports");
            }
            previous = span.reach();
        }
    }

    static AdaptiveFacts of(LakeShoreRefinement shore, List<FineCorridor.Span> fineCorridors, AdaptiveDrainage.Snapshot snapshot) {
        return of(shore, fineCorridors, snapshot, null);
    }

    static AdaptiveFacts of(LakeShoreRefinement shore, List<FineCorridor.Span> fineCorridors, AdaptiveDrainage.Snapshot snapshot,
                            CoverageProbes probes) {
        if (shore != null && shore.size() == 0) shore = null;
        if (shore == null && fineCorridors.isEmpty() && snapshot == null) return EMPTY;
        if (snapshot instanceof RegularFlow grid) {
            var published = ParallelCoverage.publish(grid, fineCorridors, probes);
            return new AdaptiveFacts(shore, published.corridors(), published.coverage(), EpochHistoryFacts.EMPTY,
                LandformFacts.EMPTY, BlockFacts.EMPTY, true);
        }
        return new AdaptiveFacts(shore, fineCorridors.stream().sorted(Comparator.comparingLong(FineCorridor.Span::reach)).toList(),
            snapshot == null ? null : AdaptiveCoverage.of(snapshot), EpochHistoryFacts.EMPTY, LandformFacts.EMPTY, BlockFacts.EMPTY);
    }

    AdaptiveFacts withEpochHistory(EpochHistoryFacts history) {
        Objects.requireNonNull(history, "epoch history");
        if (history == epochHistory || history.isEmpty() && epochHistory.isEmpty()) return this;
        return new AdaptiveFacts(lakeShore, fineCorridors, coverage, history, landformFacts, blockFacts, independentCoverage);
    }

    AdaptiveFacts withLandformFacts(LandformFacts facts) {
        Objects.requireNonNull(facts, "landform facts");
        if (facts == landformFacts || facts.isEmpty() && landformFacts.isEmpty()) return this;
        return new AdaptiveFacts(lakeShore, fineCorridors, coverage, epochHistory, facts, blockFacts, independentCoverage);
    }

    AdaptiveFacts withBlockFacts(BlockFacts facts) {
        Objects.requireNonNull(facts, "block facts");
        if (facts == blockFacts || facts.isEmpty() && blockFacts.isEmpty()) return this;
        return new AdaptiveFacts(lakeShore, fineCorridors, coverage, epochHistory, landformFacts, facts, independentCoverage);
    }

    AdaptiveFacts forSurface(ReadParameters read) {
        var rows = blockFacts.columns;
        if (!GeometryRows.enabled(read) || rows.geometryOnly || rows.isEmpty()) return this;
        // An unmarked compact index or a table of placements alone can already have the right descriptions.
        for (var row : rows) {
            if (GeometryRows.project(row).equals(row)) continue;
            try (var writer = new DressedRows.Writer(rows.size(), BlockCompositionAssembly.Lease.none(), true)) {
                rows.forEach(writer::geometry);
                return withBlockFacts(blockFacts.withRows(writer.finish().columns));
            }
        }
        return this;
    }

    public LakeShoreRefinement lakeShore() {
        return lakeShore;
    }

    public List<FineCorridor.Span> fineCorridors() {
        return fineCorridors;
    }

    public AdaptiveCoverage coverage() {
        return coverage;
    }

    public EpochHistoryFacts epochHistory() {
        return epochHistory;
    }

    public LandformFacts landformFacts() {
        return landformFacts;
    }

    public BlockFacts blockFacts() {
        return blockFacts;
    }

    /** All of these facts but the block rows, which a vectors file holds apart. The unattached runs stay. */
    public AdaptiveFacts withoutRows() {
        return blockFacts.columns().isEmpty() ? this : withBlockFacts(blockFacts.ownershipOnly());
    }

    /** These facts, which have no block rows, with those of the others. */
    public AdaptiveFacts withRows(BlockFacts rows) {
        if (!blockFacts.columns().isEmpty()) throw new IllegalArgumentException("duplicate exact block columns");
        return withBlockFacts(blockFacts.withColumns(rows.columns()));
    }

    /** WP19 side stream. The canonical unattached spans stay independent of the exact columns. */
    public AdaptiveFacts withoutExactColumns() {
        if (lakeShore == null && blockFacts.columns().isEmpty()) return this;
        return new AdaptiveFacts(null, fineCorridors, coverage, epochHistory, landformFacts,
            blockFacts.ownershipOnly(), independentCoverage);
    }

    /** For a reader, which asks whether there is a coverage but never for a leaf. Only requireCompatible needs them, before this. */
    AdaptiveFacts withoutCoverageLeaves() {
        if (coverage == null) return this;
        return new AdaptiveFacts(lakeShore, fineCorridors, coverage.withoutLeaves(), epochHistory, landformFacts, blockFacts, independentCoverage);
    }

    /** Only the compact frame carries coverage separately. Restore the support map
     * before constructing a StoredForm, so corridor certification still runs. */
    public AdaptiveFacts compactRemainder() {
        if (coverage == null) return withoutExactColumns();
        return new AdaptiveFacts(null, fineCorridors, null, epochHistory, landformFacts, blockFacts.ownershipOnly());
    }

    public AdaptiveFacts restoreCoverage(AdaptiveCoverage published) {
        if (coverage != null || published.exactColumns() == null)
            throw new IllegalArgumentException("Expected a single exact coverage section");
        return new AdaptiveFacts(lakeShore, fineCorridors, published, epochHistory, landformFacts, blockFacts, true);
    }

    public AdaptiveFacts restoreExactColumns(CompactColumnIndex index, List<LakeShoreRefinement.WetColumn> shore) {
        if (lakeShore != null || !blockFacts.columns().isEmpty())
            throw new IllegalArgumentException("Duplicate exact column source");
        return new AdaptiveFacts(shore.isEmpty() ? null : new LakeShoreRefinement(shore), fineCorridors,
            coverage, epochHistory, landformFacts, blockFacts.withCompactColumns(index), independentCoverage);
    }

    public boolean isEmpty() {
        return lakeShore == null && fineCorridors.isEmpty() && coverage == null && epochHistory.isEmpty()
            && landformFacts.isEmpty() && blockFacts.isEmpty();
    }

    /**
     * Retained upper charge for this immutable product, shared by the stored form and its readers.
     * Charge once per product, excluding global empty sentinels, enums, build scratch and reader indexes.
     * Fixed objects allow a 16-byte header, 8-byte references and rounding to 16 bytes.
     */
    public long bytes() {
        long cached = retained;
        if (this == EMPTY || cached != 0) return cached;
        // Leave unobserved solves and reads free of the column scan. Concurrent first calls
        // can compute the same immutable charge independently.
        long bytes = actualRetainedBytes(this, false);
        retained = bytes;
        return bytes;
    }

    /** Native graph handoff. Covers the adaptive shell, coverage, shore and retained fine corridors. */
    public static long aprioriBaseBytes(AdaptiveDrainage.GraphSize graph, AdaptiveDrainage.Profile profile,
                                        long columnLimit, boolean graphLive) {
        long bytes = shellUpper(graph, graphLive);
        bytes = Math.addExact(bytes, LakeShoreRefinement.aprioriShoreBytes(graph.owned(), columnLimit));
        return Math.addExact(bytes, FineCorridor.aprioriCorridorBytes(graph.ownedLeaves(), profile));
    }

    private static long shellUpper(AdaptiveDrainage.GraphSize graph, boolean graphLive) {
        if (graph.leaves() <= 0 || graph.ownedLeaves() < 0 || graph.ownedLeaves() > graph.leaves()) {
            throw new IllegalArgumentException("invalid native leaf counts");
        }
        long view = AdaptiveCoverage.aprioriLeafViewBytes(graph.leaves(), graph.frame(), graphLive);
        return Math.addExact(80L + 176, view);
    }

    /** Available after shore certification and corridor selection, before adding history or final blocks. */
    public static long actualBaseBytes(AdaptiveFacts facts, boolean graphLive) {
        if (facts == EMPTY) return 0;
        long bytes = Math.addExact(80L, FineCorridor.actualCorridorBytes(facts.fineCorridors));
        bytes = Math.addExact(bytes, LakeShoreRefinement.actualShoreBytes(facts.lakeShore));
        // Coverage, Bounds, Profile and Coverage totals, plus the frozen view or decoded pages.
        if (facts.coverage == null) return bytes;
        long view = AdaptiveCoverage.actualLeafViewBytes(facts.coverage, graphLive && !facts.independentCoverage);
        return Math.addExact(bytes, Math.addExact(176L, view));
    }

    /**
     * Upper charge for a successfully encodable native product with the original frozen leaf view.
     * AdaptiveSegments checks its signed-int limit AFTER construction. This cannot admit earlier
     * builders, an arbitrary caller's independently allocated domain strings, or a decoded leaf copy.
     *
     * One remaining wire budget pays for all sections. A List.copyOf directory costs at most
     * 32 bytes per row. Including those slots, a shore row takes at most 176 per 36 wire bytes,
     * a corridor 192+56h per 24+56h. History uses one domain String (192+3d including the UTF-8
     * frame and shell), at most 208 per 69-byte event, 192 per 56-byte phase and 96+32h per
     * 4+32h archive. Landform records stay within five times their wire width plus 136 for the
     * shell and capture directory: each borrowed receipt costs 40 per 12, each trace 80 per 17,
     * and even the shortest tread station costs at most 64 per 16. Block accounting is below.
     */
    public static long aprioriRetainedBytes(AdaptiveDrainage.GraphSize graph, boolean graphLive) {
        long shell = Math.addExact(shellUpper(graph, graphLive), 192L + 136 + PACKED_OVERHEAD);
        return Math.addExact(shell, variableUpper(graph.leaves()));
    }

    /** Pure retained charge. The final product includes material spans, ownership runs and capture traces. */
    public static long actualRetainedBytes(AdaptiveFacts facts, boolean graphLive) {
        long bytes = actualBaseBytes(facts, graphLive);
        bytes = Math.addExact(bytes, EpochHistoryFacts.actualHistoryBytes(facts.epochHistory));
        bytes = Math.addExact(bytes, LandformFacts.actualLandformBytes(facts.landformFacts, facts.epochHistory));
        return Math.addExact(bytes, actualBlockBytes(facts.blockFacts));
    }

    /** While the graph owns the frozen leaf columns, only their view is additional. */
    public long additionalBytes() {
        long borrowed = coverage == null || independentCoverage ? 0
            : Math.subtractExact(coverage.bytes(), coverage.additionalBytes());
        return Math.subtractExact(bytes(), borrowed);
    }

    // JDK 21 List.copyOf: shared empty, two inline slots for one or two elements, otherwise
    // one list object and its exact-length reference array. The element objects are charged separately.
    static long listBytes(int count) {
        if (count < 0) throw new IllegalArgumentException("negative immutable list size");
        if (count <= 2) return count == 0 ? 0 : 32;
        return Math.addExact(32L, AdaptiveLeaves.arrayBytes(Math.multiplyExact(8L, count)));
    }

    // Serializable packed products only. A first page may grow to 256 KiB for a
    // single wide row. Allow one unused page tail plus shells and initial directories.
    // Thereafter each group of <=4096 columns has <=4 bytes of offsets per 47 wire
    // bytes plus one sentinel and page metadata. Data page views and doubled
    // directories cost <1% of full pages. Run pages hold 12 wire bytes per run.
    // Together these stay below the shared five-times wire allowance plus this tail.
    private static final long PACKED_OVERHEAD = (1L << 18) + 2048;

    public static long aprioriBlockBytes(int leaves) {
        return Math.addExact(PACKED_OVERHEAD, variableUpper(leaves));
    }

    private static long variableUpper(int leaves) {
        if (leaves < 0) throw new IllegalArgumentException("negative adaptive leaf count");
        long fixed = Math.addExact((long) HEADER_BYTES, AdaptiveCoverage.encodedBytes(leaves));
        long remaining = Math.subtractExact(aprioriEncodedBytes(), fixed);
        if (remaining < 0) throw new IllegalArgumentException("coverage exceeds adaptive frame");
        return Math.multiplyExact(5L, remaining);
    }

    /** Available once SurfaceMaterial and the ownership handoff have produced the final columns. */
    public static long actualBlockBytes(BlockFacts blocks) {
        return blocks.bytes();
    }

    /** Checks the geometry and lake planes against the corresponding raster and vectors. */
    public void requireCompatible(StoredForm.Header header, ChannelVectors vectors) {
        if (isEmpty()) return;
        int minimumVersion = !blockFacts.isEmpty() ? StoredForm.VERSION
            : !landformFacts.isEmpty() ? StoredForm.PREVIOUS_VERSION
            : !epochHistory.isEmpty() ? StoredForm.EPOCH_HISTORY_VERSION : StoredForm.ADAPTIVE_VERSION;
        if (header.version < minimumVersion) {
            throw new IllegalArgumentException("adaptive facts cannot be carried by stored form " + header.version);
        }
        landformFacts.requireCompatible(epochHistory, header, vectors);
        blockFacts.requireCompatible(header);
        if (lakeShore != null) {
            for (var column : lakeShore.columns()) {
                if (!inLattice(header, column.x(), column.z()) || column.lake() >= vectors.lakeLevel.length
                        || Double.doubleToRawLongBits(column.level()) != Double.doubleToRawLongBits(vectors.lakeLevel[column.lake()])) {
                    throw new IllegalArgumentException("certified shore does not match the stored lattice or lake plane");
                }
            }
        }
        for (var span : fineCorridors) {
            if (coverage != null) {
                int last = span.size() - 1;
                int owningArea = coverage.ownedAtAnchor(span.from(), span.x(0), span.z(0));
                if (owningArea <= 0 || coverage.ownedAtAnchor(span.to(), span.x(last), span.z(last)) < 0) {
                    throw new IllegalArgumentException("fine corridor anchors do not match their coverage leaves");
                }
                double support = 0;
                for (int i = 0; i < last; i++) support += span.area(i);
                if (Math.abs(support - owningArea) > 4 * Math.ulp((double) owningArea)) {
                    throw new IllegalArgumentException("fine corridor area does not match its owning leaf");
                }
            }
            for (int i = 0; i < span.size(); i++) {
                if (!inLattice(header, span.x(i), span.z(i))) {
                    throw new IllegalArgumentException("fine corridor falls outside the stored lattice");
                }
            }
        }
    }

    private static boolean inLattice(StoredForm.Header header, double x, double z) {
        double invSpacing = 1.0 / header.spacing;
        double u = (x - header.originX) * invSpacing, v = (z - header.originZ) * invSpacing;
        return u >= 0 && u < header.width && v >= 0 && v < header.height;
    }

    /** Logical frame limit enforced by AdaptiveSegments and FactsInput, independent of heap charge. */
    public static long aprioriEncodedBytes() { return Integer.MAX_VALUE; }

    /** Final canonical length after capture traces and ownership have joined the product. */
    public static long actualEncodedBytes(AdaptiveFacts facts) {
        long length = facts.encodedBytes();
        if (length < 0 || length > aprioriEncodedBytes()) throw new IllegalArgumentException("adaptive frame is too large");
        return length;
    }

    /** Size of the canonical extension, or zero when the extension is absent. */
    public long encodedBytes() {
        if (isEmpty()) return 0;
        long bytes = HEADER_BYTES;
        if (lakeShore != null) bytes = Math.addExact(bytes, Math.multiplyExact((long) lakeShore.size(), WET_COLUMN_BYTES));
        if (coverage != null) bytes = Math.addExact(bytes, AdaptiveCoverage.encodedBytes(coverage.size()));
        for (var span : fineCorridors) bytes = Math.addExact(bytes, Math.addExact(SPAN_HEADER_BYTES, spanBytes(span.size())));
        if (!epochHistory.isEmpty()) bytes = Math.addExact(bytes, epochHistory.encodedBytes());
        if (!landformFacts.isEmpty()) bytes = Math.addExact(bytes, landformBytes());
        if (!blockFacts.isEmpty()) bytes = Math.addExact(bytes, Math.addExact(2 * Integer.BYTES, blockFacts.encodedBytes()));
        else if (!landformFacts.isEmpty()) bytes = Math.addExact(bytes, Integer.BYTES);
        return bytes;
    }

    /** Of the payload, by the last section that it has. */
    private int payloadVersion() {
        return !blockFacts.isEmpty() ? VERSION
            : !landformFacts.isEmpty() ? LANDFORM_VERSION : epochHistory.isEmpty() ? LEGACY_VERSION : EPOCH_HISTORY_VERSION;
    }

    // Any thread. Concurrent first calls count the same length.
    private long landformBytes() {
        int known = landformLength;
        if (known != 0 || landformFacts.isEmpty()) return known;
        long bytes = landformFacts.encodedBytes();
        if (bytes <= Integer.MAX_VALUE) landformLength = (int) bytes;
        return bytes;
    }

    /**
     * Bytes that an AdaptiveFactsAssembly of these facts holds beside them: the sections in front of the blocks, whole pages, and the
     * runs. Zero for a payload that only readFrom reads.
     */
    public long assemblyBytes() {
        int version = payloadVersion();
        if (version < LANDFORM_VERSION) return 0;
        long sections = encodedBytes() - Head.bytes(version) - (blockFacts.isEmpty() ? 0 : blockFacts.encodedBytes())
            - (coverage == null ? 0 : AdaptiveCoverage.encodedBytes(coverage.size()));
        long pages = Math.addExact(sections, 2L * BlockFacts.PAGE_BYTES);
        return Math.addExact(pages, (long) BlockFacts.RUN_BYTES * blockFacts.unattachedRunCount());
    }

    /** Canonical vectors extension payload. An empty product omits the extension. */
    public byte[] encode() {
        var output = new ByteArrayOutputStream(Math.toIntExact(encodedBytes())) {
            byte[] finish() {
                // This stream is local to one encode; the caller can own its exactly sized storage.
                return count == buf.length ? buf : toByteArray();
            }
        };
        write(output);
        return output.finish();
    }

    /** Gives a digest exactly the bytes of writeTo, in their order, as digestPayload does on the calling thread alone. */
    @FunctionalInterface
    public interface PayloadDigest {
        void update(AdaptiveFacts facts, MessageDigest digest) throws IOException;
    }

    /** Gives a digest the bytes of writeTo in one pass. */
    public void digestPayload(MessageDigest digest) {
        write(new BufferedOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest)));
    }

    void hash(MessageDigest digest, PayloadDigest payload) {
        if (isEmpty()) return;
        digest.update((byte) 'K');
        try {
            payload.update(this, digest);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void write(OutputStream target) {
        try {
            writeTo(target);
            target.flush();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Writes the canonical payload without flushing or closing the caller's stream. */
    public void writeTo(OutputStream target) throws IOException {
        writeSections(new Range(target, 0, Long.MAX_VALUE));
    }

    /**
     * Whether writeRange can start near any offset and run on several threads at once. External rows, compact
     * dictionaries and support maps only have the one ordered pass of writeTo.
     */
    public boolean addressable() {
        return blockFacts.addressable() && (coverage == null || coverage.exactColumns() == null);
    }

    /** Writes the bytes [from, to) of the canonical payload of encodedBytes() without flushing or closing the target. */
    public void writeRange(OutputStream target, long from, long to) throws IOException {
        long total = encodedBytes();
        Objects.checkFromToIndex(from, to, total);
        var range = new Range(target, from, to);
        writeSections(range);
        if (range.position != total) throw new IOException("Adaptive section length changed");
    }

    /** Hands on the bytes [from, to) of a payload. What lies outside can be dropped, or skipped by its encoded size. */
    static final class Range extends OutputStream {
        private final OutputStream target;
        private final long from, to;
        private long position;

        Range(OutputStream target, long from, long to) {
            this.target = target;
            this.from = from;
            this.to = to;
        }

        /** True when the next bytes overlap the range. Otherwise they count as written. */
        boolean reaches(long bytes) {
            if (Math.max(from, position) < Math.min(to, position + bytes)) return true;
            position += bytes;
            return false;
        }

        /** Where the range starts within the next bytes. */
        long first(long bytes) { return Math.clamp(from - position, 0, bytes); }

        /** Where the range ends within the next bytes. */
        long last(long bytes) { return Math.clamp(to - position, 0, bytes); }

        void skip(long bytes) { position += bytes; }

        @Override public void write(int value) throws IOException {
            if (position >= from && position < to) target.write(value);
            position++;
        }

        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            long start = Math.max(from, position), end = Math.min(to, position + length);
            if (start < end) target.write(bytes, offset + (int) (start - position), (int) (end - start));
            position += length;
        }
    }

    private void writeSections(Range range) throws IOException {
        if (isEmpty()) throw new IllegalStateException("empty adaptive facts have no stored payload");
        var output = new DataOutputStream(range);
        int version = payloadVersion();
        output.writeInt(version);
        output.writeInt(lakeShore == null ? 0 : lakeShore.size());
        output.writeInt(fineCorridors.size());
        output.writeInt(coverage == null ? 0 : coverage.size());
        if (version >= LANDFORM_VERSION) {
            output.writeInt(epochHistory.isEmpty() ? 0 : Math.toIntExact(epochHistory.encodedBytes()));
        }
        if (version == VERSION) {
            output.writeInt(Math.toIntExact(landformBytes()));
        }
        if (coverage != null && range.reaches(AdaptiveCoverage.encodedBytes(coverage.size()))) coverage.write(output, range);
        if (lakeShore != null && range.reaches((long) lakeShore.size() * WET_COLUMN_BYTES)) {
            for (var column : lakeShore.columns()) {
                output.writeInt(column.x());
                output.writeInt(column.z());
                output.writeDouble(column.base());
                output.writeDouble(column.bed());
                output.writeDouble(column.level());
                output.writeInt(column.lake());
            }
        }
        for (var span : fineCorridors) {
            if (!range.reaches(SPAN_HEADER_BYTES + spanBytes(span.size()))) continue;
            output.writeLong(span.reach());
            output.writeLong(span.from());
            output.writeLong(span.to());
            output.writeInt(span.spacing());
            output.writeInt(span.size());
            for (int i = 0; i < span.size(); i++) {
                output.writeDouble(span.x(i));
                output.writeDouble(span.z(i));
                output.writeDouble(span.ground(i));
                output.writeDouble(span.water(i));
                output.writeDouble(span.width(i));
                output.writeDouble(span.along(i));
            }
            for (int i = 0; i < span.size() - 1; i++) output.writeDouble(span.area(i));
        }
        if (!epochHistory.isEmpty() && range.reaches(epochHistory.encodedBytes())) epochHistory.write(output);
        if (!landformFacts.isEmpty() && range.reaches(landformBytes())) landformFacts.write(output);
        if (!blockFacts.isEmpty()) blockFacts.write(output, range);
    }

    public static final class UnsupportedVersionException extends IllegalArgumentException {
        private final int version;

        private UnsupportedVersionException(int version) {
            super("unsupported adaptive facts version " + version);
            this.version = version;
        }

        public int version() {
            return version;
        }
    }

    /** Reads the versioned extension and rejects incomplete and noncanonical payloads. */
    public static AdaptiveFacts decode(byte[] payload) {
        try {
            return readFrom(new ByteArrayInputStream(payload), payload.length);
        } catch (IOException failure) {
            throw new IllegalArgumentException("truncated adaptive facts payload", failure);
        }
    }

    /** Reads exactly one declared payload. The caller owns the stream and any following bytes. */
    public static AdaptiveFacts readFrom(InputStream source, long length) throws IOException {
        return readFrom(source, length, null);
    }

    /**
     * As readFrom, for a landmass on this lattice of which only single positions will be asked: its block rows take a fraction of the
     * heap, and to ask for them by index is slow. Null keeps them as they are stored.
     */
    public static AdaptiveFacts readFrom(InputStream source, long length, StoredForm.Header lattice) throws IOException {
        var input = FactsInput.open(source, length);
        var head = Head.read(input, 0);
        AdaptiveCoverage coverage = head.leaves == 0 ? null : AdaptiveCoverage.read(input, head.leaves);
        var shore = readShore(input, head);
        var spans = readCorridors(input, head, 0);
        var history = readHistory(input, head);
        var facts = readLandforms(input, head, history);
        var blocks = head.version == VERSION ? BlockFacts.read(input, lattice) : BlockFacts.EMPTY;
        if (input.hasRemaining()) throw trailing();
        return of(shore, spans, coverage, history, facts, blocks);
    }

    static IllegalArgumentException trailing() { return new IllegalArgumentException("trailing adaptive facts data"); }

    static AdaptiveFacts of(LakeShoreRefinement shore, List<FineCorridor.Span> spans, AdaptiveCoverage coverage,
                            EpochHistoryFacts history, LandformFacts landforms, BlockFacts blocks) {
        return new AdaptiveFacts(shore, spans, coverage, history, landforms, blocks);
    }

    /** The version and the counts in front of the sections. The byte counts are zero where the version does not state them. */
    record Head(int version, int wetColumns, int spans, int leaves, int historyBytes, int landformBytes) {
        static final int CURRENT_BYTES = bytes(VERSION);

        /** The bytes in front of the sections of such a payload. */
        static int bytes(int version) { return HEADER_BYTES + Math.max(0, version - EPOCH_HISTORY_VERSION) * Integer.BYTES; }

        boolean hasBlocks() { return version == VERSION; }

        /** So many bytes of the payload lie behind the end of the input. */
        static Head read(FactsInput input, long behind) throws IOException {
            if (input.remaining() < Integer.BYTES) throw new IllegalArgumentException("missing adaptive facts version");
            int version = input.getInt();
            if (version < LEGACY_VERSION || version > VERSION) {
                throw new UnsupportedVersionException(version);
            }
            if (input.remaining() < bytes(version) - Integer.BYTES) {
                throw new IllegalArgumentException("truncated adaptive facts counts");
            }
            var head = new Head(version, input.getInt(), input.getInt(), input.getInt(),
                version >= LANDFORM_VERSION ? input.getInt() : 0, version == VERSION ? input.getInt() : 0);
            head.requireFit(input.remaining() + behind);
            return head;
        }

        private void requireFit(long remaining) {
            if (wetColumns < 0 || spans < 0 || leaves < 0
                    || (historyBytes != 0 && historyBytes < EpochHistoryFacts.MIN_BYTES)
                    || (landformBytes != 0 && landformBytes < LandformFacts.MIN_BYTES)
                    || (version == LEGACY_VERSION && wetColumns == 0 && spans == 0 && leaves == 0)
                    || shoreBytes() + (long) spans * MIN_SPAN_BYTES
                        + AdaptiveCoverage.encodedBytes(leaves) + behindCorridors() > remaining) {
                throw new IllegalArgumentException("invalid adaptive facts count");
            }
        }

        long shoreBytes() { return (long) wetColumns * WET_COLUMN_BYTES; }

        /** The least number of bytes behind the corridors. */
        long behindCorridors() {
            return switch (version) {
                case EPOCH_HISTORY_VERSION -> EpochHistoryFacts.MIN_BYTES;
                case LANDFORM_VERSION -> (long) historyBytes + LandformFacts.MIN_BYTES;
                case VERSION -> (long) historyBytes + landformBytes + BlockFacts.MIN_BYTES;
                default -> 0;
            };
        }

        /** The bytes of this corridor behind its header. They and the least behind them have to fit into what remains there. */
        long corridorBytes(int corridor, int stations, long remaining) {
            long least = (long) (spans - corridor - 1) * MIN_SPAN_BYTES + behindCorridors();
            if (stations < 2 || spanBytes(stations) + least > remaining) {
                throw new IllegalArgumentException("invalid fine corridor station count");
            }
            return spanBytes(stations);
        }
    }

    static LakeShoreRefinement readShore(FactsInput input, Head head) throws IOException {
        var columns = new ArrayList<LakeShoreRefinement.WetColumn>(FactsInput.initialSize(head.wetColumns));
        for (int i = 0; i < head.wetColumns; i++) {
            columns.add(new LakeShoreRefinement.WetColumn(input.getInt(), input.getInt(), input.getDouble(),
                input.getDouble(), input.getDouble(), input.getInt()));
        }
        return columns.isEmpty() ? null : new LakeShoreRefinement(columns);
    }

    /** So many bytes of the payload lie behind the end of the input. */
    static List<FineCorridor.Span> readCorridors(FactsInput input, Head head, long behind) throws IOException {
        var spans = new ArrayList<FineCorridor.Span>(FactsInput.initialSize(head.spans));
        for (int i = 0; i < head.spans; i++) {
            long reach = input.getLong(), from = input.getLong(), to = input.getLong();
            int spacing = input.getInt(), size = input.getInt();
            head.corridorBytes(i, size, input.remaining() + behind);
            double[] stations = input.doubles(Math.multiplyExact(size, FineCorridor.Span.STRIDE));
            double[] area = input.doubles(size - 1);
            spans.add(FineCorridor.Span.restore(reach, from, to, spacing, stations, area));
        }
        return spans;
    }

    static EpochHistoryFacts readHistory(FactsInput input, Head head) throws IOException {
        if (head.version == EPOCH_HISTORY_VERSION) return EpochHistoryFacts.read(input);
        if (head.historyBytes == 0) return EpochHistoryFacts.EMPTY;
        var section = input.section(head.historyBytes);
        var history = EpochHistoryFacts.read(section);
        if (section.hasRemaining()) throw new IllegalArgumentException("trailing epoch history data");
        return history;
    }

    static LandformFacts readLandforms(FactsInput input, Head head, EpochHistoryFacts history) throws IOException {
        if (head.version == LANDFORM_VERSION) return LandformFacts.read(input, history);
        if (head.landformBytes == 0) return LandformFacts.EMPTY;
        var section = input.section(head.landformBytes);
        var facts = LandformFacts.read(section, history);
        if (section.hasRemaining()) throw new IllegalArgumentException("trailing landform facts data");
        return facts;
    }

    private static long spanBytes(int size) {
        return ((long) size * (FineCorridor.Span.STRIDE + 1) - 1) * Double.BYTES;
    }
}
