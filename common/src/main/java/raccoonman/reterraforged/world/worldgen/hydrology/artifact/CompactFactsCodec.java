package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptiveCoverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveCoverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BaseOverridePage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * Independent WP19 facts section. No producer number or artifact key is assigned here.
 * The owner supplies the matching core (raster, vectors, captures and read parameters).
 * WP20 is responsible for the physical envelope and block checksums.
 */
public final class CompactFactsCodec {
    private static final int MARKER = 0x434F4C3F; // COL? provisional, never a released producer
    private static final int WITH_COVERAGE = 0x434F563F; // COV? also provisional
    private static final int HEADER = 4 * Integer.BYTES + 2 * Long.BYTES + 32;
    private static final int COVERAGE_HEADER = 2 * Long.BYTES + 32;

    private CompactFactsCodec() {}

    public static final class Section {
        private final ChangeSet.Identity identity;
        private final AdaptiveFacts metadata;
        private final CompactColumnCodec columns;
        private final byte[] hash;
        private final AdaptiveCoverage coverage;
        private final byte[] coverageHash;

        private Section(ChangeSet.Identity identity, AdaptiveFacts metadata, CompactColumnCodec columns, byte[] hash,
                        AdaptiveCoverage coverage, byte[] coverageHash) {
            this.identity = identity;
            this.metadata = metadata;
            this.columns = columns;
            this.hash = hash;
            this.coverage = coverage;
            this.coverageHash = coverageHash;
        }

        public CompactColumnCodec columns() { return columns; }
        public CoveragePageCodec pages() {
            return coverage == null ? null : (CoveragePageCodec) coverage.exactColumns();
        }
        public long coverageOffset() { return coverage == null ? -1 : HEADER + COVERAGE_HEADER; }
        public long columnsOffset() {
            long offset = HEADER + metadata.encodedBytes();
            if (coverage != null) offset = Math.addExact(offset + COVERAGE_HEADER + coverage.supportBytes(), pages().encodedBytes());
            return offset;
        }
        public long encodedBytes() { return Math.addExact(columnsOffset(), columns.encodedBytes()); }
        public byte[] canonicalHash() { return hash.clone(); }
        public byte[] exactCoverageHash() { return coverageHash == null ? null : coverageHash.clone(); }

        /** The section retains no original packed column table. */
        public void write(OutputStream target) throws IOException {
            var out = new DataOutputStream(target);
            out.writeInt(coverage == null ? MARKER : WITH_COVERAGE);
            out.writeInt(identity.algorithm());
            out.writeInt(identity.canonicalVersion());
            out.writeInt(identity.transportVersion());
            out.writeLong(metadata.encodedBytes());
            out.writeLong(columns.encodedBytes());
            out.write(hash);
            if (coverage != null) {
                out.writeLong(pages().encodedBytes());
                out.writeLong(coverage.supportBytes());
                out.write(coverageHash);
                pages().write(out);
                coverage.writeSupports(out);
            }
            if (!metadata.isEmpty()) metadata.writeTo(out);
            columns.write(out);
        }
    }

    public record Decoded(StoredForm form, Section section) {}

    public static Section prepare(StoredForm original, ChangeSet.Identity identity, List<BaseOverridePage> bases) {
        var facts = original.adaptiveFacts();
        var coverage = facts.coverage();
        if (coverage != null && !(coverage.exactColumns() instanceof CoveragePageCodec))
            throw new IllegalArgumentException("A published leaf summary needs the original census runs");
        var columns = CompactColumnCodec.build(facts, bases);
        var hash = ContentHash.canonical(original, identity, columns.bases());
        var proof = coverage == null ? null
            : ContentHash.coverage(hash, coverage.bounds(), facts.blockFacts(), coverage.exactColumns());
        return new Section(identity, facts.compactRemainder(), columns, hash, coverage, proof);
    }

    /** Call at the publication barrier while the F9 runs and final support map are both live.
     * Neither the census nor the original frozen leaf pages escape via the section. */
    public static Section prepare(StoredForm original, ChangeSet.Identity identity, List<BaseOverridePage> bases,
                                  NativeAdaptiveCoverage source) {
        var facts = original.adaptiveFacts();
        var legacy = facts.coverage();
        if (legacy == null) throw new IllegalArgumentException("Missing published coverage supports");
        var pages = CoveragePageCodec.build(source, legacy.bounds());
        var coverage = legacy.compact(pages);
        var columns = CompactColumnCodec.build(facts, bases);
        var hash = ContentHash.canonical(original, identity, columns.bases());
        var proof = ContentHash.coverage(hash, legacy.bounds(), facts.blockFacts(),
            (box, runs) -> source.visitRuns(box, runs::accept));
        return new Section(identity, facts.compactRemainder(), columns, hash, coverage, proof);
    }

    public static Decoded read(InputStream source, long length, StoredForm core, ChangeSet.Identity identity)
        throws IOException {
        if (length < HEADER) throw new IOException("Truncated compact header");
        var in = new DataInputStream(source);
        int marker = in.readInt();
        if ((marker != MARKER && marker != WITH_COVERAGE) || in.readInt() != identity.algorithm()
            || in.readInt() != identity.canonicalVersion() || in.readInt() != identity.transportVersion())
            throw new IOException("Wrong compact content or transport identity");
        long metadataSize = in.readLong(), columnSize = in.readLong();
        if (metadataSize < 0 || metadataSize > length - HEADER || columnSize < Long.BYTES
            || columnSize > length - HEADER - metadataSize) throw new IOException("Invalid compact frame length");
        long extra = length - HEADER - metadataSize - columnSize;
        if (marker == MARKER ? extra != 0 : extra < COVERAGE_HEADER) throw new IOException("Wrong coverage frame extent");
        byte[] expected = new byte[32];
        in.readFully(expected);
        try {
            AdaptiveCoverage coverage = null;
            byte[] proof = null;
            if (marker == WITH_COVERAGE) {
                long pageBytes = in.readLong(), topologyBytes = in.readLong();
                if (pageBytes <= 0 || pageBytes > extra - COVERAGE_HEADER || topologyBytes != extra - COVERAGE_HEADER - pageBytes)
                    throw new IOException("Invalid coverage section length");
                proof = new byte[32];
                in.readFully(proof);
                var pageFrame = new Frame(in, pageBytes);
                var pages = CoveragePageCodec.read(new DataInputStream(pageFrame), pageBytes);
                if (pageFrame.left != 0) throw new IOException("Trailing coverage pages");
                var layout = new Frame(in, topologyBytes);
                coverage = AdaptiveCoverage.readSupports(new DataInputStream(layout), topologyBytes, pages);
                if (layout.left != 0) throw new IOException("Trailing support data");
            }
            var metadata = metadataSize == 0 ? AdaptiveFacts.EMPTY : AdaptiveFacts.readFrom(in, metadataSize);
            if (metadata.coverage() != null) throw new IOException("Embedded legacy coverage in compact section");
            var frame = new Frame(in, columnSize);
            var columns = CompactColumnCodec.read(new DataInputStream(frame), columnSize);
            var section = new Section(identity, metadata, columns, expected, coverage, proof);
            if (frame.left != 0 || length != section.encodedBytes()) throw new IOException("Wrong compact section extent");
            var result = core.withDecodedFacts(columns.restore(coverage == null ? metadata : metadata.restoreCoverage(coverage)));
            if (!MessageDigest.isEqual(expected, ContentHash.canonical(result, identity, columns.bases())))
                throw new IOException("Canonical column digest mismatch");
            if (coverage != null && !MessageDigest.isEqual(proof, ContentHash.coverage(expected, coverage.bounds(),
                    result.blockFacts(), coverage.exactColumns())))
                throw new IOException("Exact coverage digest mismatch");
            return new Decoded(result, section);
        } catch (IllegalArgumentException | ArithmeticException | IndexOutOfBoundsException invalid) {
            throw new IOException("Invalid compact facts", invalid);
        }
    }

    /** The next section belongs to the enclosing reader, even when a page descriptor is malformed. */
    private static final class Frame extends InputStream {
        private final InputStream in;
        private long left;

        Frame(InputStream in, long length) {
            this.in = in;
            left = length;
        }

        @Override public int read() throws IOException {
            if (left == 0) return -1;
            int b = in.read();
            if (b >= 0) left--;
            return b;
        }

        @Override public int read(byte[] dest, int at, int size) throws IOException {
            if (size == 0) return 0;
            if (left == 0) return -1;
            int n = in.read(dest, at, (int) Math.min(left, size));
            if (n > 0) left -= n;
            return n;
        }
    }
}
