package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.nio.file.Path;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;

/**
 * Reads the stored form of one stored-form version. A landmass is read by the reader of the version its entry names, whatever the
 * build's own solver writes: terrain generated from a landmass must keep meaning what it meant. So when a core revision changes the
 * stored form, the reader of every released version stays in the build (with the read layer it was frozen with) and
 * {@link StoredFormReaders} gains one for the new version; a version without a reader is refused, never computed again.
 */
public interface StoredFormReader {
	int storedFormVersion();

	/** Whether this reader reads what that revision of the solver wrote. */
	boolean reads(int prodAlgorithmVersion);

	/** What a full verification found: the raster's verified index, and the box of owned blocks (null when no node is owned). */
	record Content(RasterContainer.VerifiedIndex raster, @Nullable LandmassEntry.OwnedBox ownedBox) {
	}

	/**
	 * Verifies the raster and the vectors in full (envelopes, every tile, the vectors' schema), decodes them and requires the content
	 * hash the raster header names.
	 */
	Content verifyContent(HydrologyArtifactStore artifacts, Path raster, ArtifactKey rasterKey, ArtifactKey vectorsKey) throws IOException;

	/**
	 * Builds the read layer of one landmass over a raster index that was already verified: its tiles load on demand through a cache
	 * of {@code cacheTiles}; the vectors are read and verified whole.
	 */
	RealisticFluvialOverlay.Island open(HydrologyArtifactStore artifacts, Path raster, RasterContainer.VerifiedIndex index, LandmassEntry entry, int cacheTiles)
		throws StoredLandmassException;
}
