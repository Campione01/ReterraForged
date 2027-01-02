package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.security.DigestOutputStream;
import java.util.List;
import java.util.function.BooleanSupplier;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptiveCoverage;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BaseOverridePage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** Sidecar only. The matched current raster is shared, but no production vectors key names this file. */
public final class ChunkedVectors {
    public static final int PROVISIONAL = 0x4446313F; // DF1? pending transport assignment

    private ChunkedVectors() {}

    public record Verified(StoredForm form, CompactFactsCodec.Section facts, ChunkDirectory directory) {
        public long columnsOffset() {
            return Math.addExact(directory.factsOffset(), facts.columnsOffset());
        }

        public long pageOffset(int page) {
            return Math.addExact(columnsOffset(), facts.columns().pageOffset(page));
        }

        /** Use the same immutable file as readVerified. A page may span any number of blocks. */
        public void copyPage(FileChannel file, int page, OutputStream target, BooleanSupplier cancelled) throws IOException {
            VerifiedBlockReader.copy(file, directory, pageOffset(page), facts.columns().index().pageLength(page),
                target, cancelled);
        }
    }

    private static void requireVersion(ChangeSet.Identity id, ArtifactKey raster, int stored, boolean reading) throws IOException {
        if (id.transportVersion() != PROVISIONAL)
            throw new UnsupportedArtifactVersionException("Chunked vectors", "transport", id.transportVersion(), PROVISIONAL);
        boolean released = id.algorithm() == StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION
            || id.algorithm() == StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION
            || id.algorithm() == StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION
            || id.algorithm() == StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION
            || id.algorithm() == StoredFormFiles.FINER_RIVERS_PROD_ALGORITHM_VERSION
            || id.algorithm() == StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION
            || id.algorithm() == StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION;
        if (id.algorithm() != StoredFormFiles.PROD_ALGORITHM_VERSION && !(reading && released))
            throw new UnsupportedArtifactVersionException("Chunked vectors", "algorithm", id.algorithm(),
                StoredFormFiles.PROD_ALGORITHM_VERSION);
        if (stored != StoredForm.VERSION || raster.kind() != ArtifactKind.RASTER
                || raster.semanticVersion() != RasterContainer.SEMANTIC_VERSION)
            throw new IOException("Incompatible chunked raster");
    }

    /** For forms without coverage or with already decoded exact coverage pages. */
    public static ArtifactFingerprint write(FileChannel file, String domain, ArtifactKey raster, StoredForm original,
            ChangeSet.Identity id, List<BaseOverridePage> bases, ArtifactLimits limits, HydrologyParallelism workers,
            BooleanSupplier cancelled) throws IOException {
        return write(file, domain, raster, original, id, bases, null, limits, workers, cancelled);
    }

    /** Borrow the native runs while preparing published supports. Write to a fresh private file and return its SHA-256. */
    public static ArtifactFingerprint write(FileChannel file, String domain, ArtifactKey raster, StoredForm original,
            ChangeSet.Identity id, List<BaseOverridePage> bases, NativeAdaptiveCoverage census, ArtifactLimits limits,
            HydrologyParallelism workers, BooleanSupplier cancelled) throws IOException {
        requireVersion(id, raster, original.header.version, false);
        if (file.size() != 0 || file.position() != 0) throw new IOException("Expected empty chunked vectors file");
        var facts = census == null ? CompactFactsCodec.prepare(original, id, bases)
            : CompactFactsCodec.prepare(original, id, bases, census);
        var physical = ArtifactFingerprint.sha256();
        var out = new DataOutputStream(new BufferedOutputStream(
            new DigestOutputStream(Channels.newOutputStream(file), physical)));
        ChunkDirectory.writePrefix(out, id);
        var blocks = new ChunkedDeflateCodec(out, limits, workers, cancelled);
        int arrays = serialize(blocks, domain, raster, original, facts);
        blocks.finish(arrays, facts);
        out.flush();
        file.force(true);
        return ArtifactFingerprint.ofBytes(physical.digest());
    }

    /** Decode once, then re-encode from the restored values in memory. The caller owns both open files. */
    public static Verified readVerified(FileChannel file, ArtifactFingerprint expected, ArtifactKey key,
            RasterContainer raster, ChangeSet.Identity id, ArtifactLimits limits, BooleanSupplier cancelled) throws IOException {
        var header = raster.header();
        requireVersion(id, key, header.storedFormVersion(), true);
        if (header.prodAlgorithmVersion() != id.algorithm()) throw new IOException("Mismatched raster producer");
        var physical = ArtifactFingerprint.sha256();
        var directory = ChunkDirectory.read(file, id, limits, physical);
        var blocks = new VerifiedBlockReader(file, directory, cancelled, physical);
        var arrays = new VectorsArtifactSerializer().readFrom(blocks, directory.factsOffset());
        var core = StoredFormFiles.chunkedCore(arrays, key, raster, cancelled);
        var decoded = CompactFactsCodec.read(blocks, directory.logicalBytes() - directory.factsOffset(), core, id);
        blocks.verify(expected);
        var form = decoded.form();
        if (directory.columnCount() != form.blockFacts().columns().size()
                || !header.storedFormHash().value().equals(ContentHash.of(form)))
            throw new IOException("Chunked vectors disagree with stored content");

        var digest = ArtifactFingerprint.sha256();
        var target = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
        int offset = serialize(target, header.domainId(), key, form, decoded.section());
        if (offset != directory.factsOffset() || target.size() != directory.logicalBytes()
                || !directory.logicalHash().equals(ArtifactFingerprint.ofBytes(digest.digest())))
            throw new IOException("Chunked vectors did not round-trip");
        return new Verified(form, decoded.section(), directory);
    }

    private static int serialize(OutputStream target, String domain, ArtifactKey raster, StoredForm form,
                                 CompactFactsCodec.Section facts) throws IOException {
        var stream = new DataOutputStream(new BufferedOutputStream(target));
        new VectorsArtifactSerializer().writeTo(StoredFormFiles.chunkedArrays(domain, raster.fingerprint(), form), stream);
        int offset = stream.size();
        facts.write(stream);
        stream.flush();
        return offset;
    }
}
