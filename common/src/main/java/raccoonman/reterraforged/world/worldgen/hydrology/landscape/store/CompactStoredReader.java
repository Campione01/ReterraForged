package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.util.function.BooleanSupplier;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ChunkedVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.MaterialSnapshot;

/**
 * One verified island. The owner keeps the immutable vectors channel open while serving cold page copies.
 * A game reader holds only the materialized data and can outlive both channels and this directory.
 */
public final class CompactStoredReader {
    private final FileChannel vectors;
    private final ChunkedVectors.Verified verified;
    private final FluvialReader reader;

    private CompactStoredReader(FileChannel vectors, ChunkedVectors.Verified verified, int units) {
        this.vectors = vectors;
        this.verified = verified;
        this.reader = FluvialReader.fromPublished(verified.form(), verified.facts().columns().bases(), units);
    }

    public static CompactStoredReader open(FileChannel vectors, ArtifactFingerprint expected, ArtifactKey key,
                                           RasterContainer raster, ChangeSet.Identity identity, ArtifactLimits limits,
                                           BooleanSupplier cancelled) throws IOException {
        var verified = ChunkedVectors.readVerified(vectors, expected, key, raster, identity, limits, cancelled);
        return new CompactStoredReader(vectors, verified, raster.header().unitsPerNormalized());
    }

    /** Shared by overlay, preview and prediction. Each caller supplies its own sample scratch. */
    public FluvialReader reader() {
        return reader;
    }

    /**
     * Stream the verified 32 by 32 column page containing a world coordinate, including any continuation blocks.
     * A sparse miss writes nothing. Base and coverage pages are independent of this directory.
     */
    public long copyPage(int x, int z, OutputStream target, BooleanSupplier cancelled) throws IOException {
        var index = verified.facts().columns().index();
        long key = MaterialSnapshot.columnOrder(x >> 5, z >> 5);
        int lo = 0, hi = index.pageCount();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            long found = index.pageKey(mid);
            if (found < key) lo = mid + 1;
            else if (found > key) hi = mid;
            else {
                verified.copyPage(vectors, mid, target, cancelled);
                return index.pageLength(mid);
            }
        }
        return 0;
    }
}
