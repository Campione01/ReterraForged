package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.nio.file.Path;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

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

	/** What {@link #verifyWritten} found, and what the block rows take when the same workers {@link #open} the files. */
	record WrittenContent(Content content, StoredFormFiles.RowsRoom rows) {
	}

	/**
	 * Verifies the raster and the vectors in full (envelopes, every tile, the vectors' schema), decodes them and requires the content
	 * hash the raster header names.
	 */
	Content verifyContent(HydrologyArtifactStore artifacts, Path raster, ArtifactKey rasterKey, ArtifactKey vectorsKey) throws IOException;

	/**
	 * The verdict of {@link #verifyContent} for files that must hold this form. Every page is read back and compared with the form in
	 * memory, so no second copy of the landmass is built, and the workers share the pages.
	 *
	 * @param files the keys of the two files; the raster may still lie at a place of its own
	 * @throws IOException a file is damaged or holds something else than the form
	 */
	WrittenContent verifyWritten(HydrologyArtifactStore artifacts, Path raster, StoredFormFiles.Written files, StoredForm form,
		HydrologyParallelism workers) throws IOException;

	/**
	 * Builds the read layer of one landmass over a raster index that was already verified: its tiles load on demand through a cache
	 * of {@code cacheTiles}; the vectors are read and verified whole, with the help of the workers.
	 */
	RealisticFluvialOverlay.Island open(HydrologyArtifactStore artifacts, Path raster, RasterContainer.VerifiedIndex index, LandmassEntry entry, int cacheTiles,
		HydrologyParallelism workers) throws StoredLandmassException;
}
