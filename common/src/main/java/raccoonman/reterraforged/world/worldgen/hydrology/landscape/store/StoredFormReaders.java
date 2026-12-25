package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * The readers of this build, one per stored-form version it reads. Algorithm 11 writes stored form 5 with channel planform,
 * terraces and certified drainage. Under decision 19, entries, seeds and editor bundles of older versions, including
 * stored form 5 of algorithm 10, are stale and their landmasses can be prepared again.
 * A newer version is refused.
 */
public final class StoredFormReaders {
	private static final List<StoredFormReader> READERS = List.of(new Version5());

	private StoredFormReaders() {
	}

	/**
	 * The reader of a stored form.
	 *
	 * @throws StoredLandmassException UNSUPPORTED_VERSION, with its direction, when this build has no reader for it
	 */
	public static StoredFormReader require(String domainId, int storedFormVersion, int prodAlgorithmVersion) throws StoredLandmassException {
		for (StoredFormReader reader : READERS) {
			if (reader.storedFormVersion() == storedFormVersion && reader.reads(prodAlgorithmVersion)) {
				return reader;
			}
		}
		throw new StoredLandmassException(domainId, StoredLandmassException.Reason.UNSUPPORTED_VERSION, StoredLandmassException.Part.RASTER,
			"the landmass holds stored form " + storedFormVersion + " of algorithm " + prodAlgorithmVersion + ", which this build does not read",
			newer(storedFormVersion, prodAlgorithmVersion) ? VersionDirection.NEWER : VersionDirection.OLDER, null);
	}

	/** Whether this build has a reader for the stored form. */
	public static boolean reads(int storedFormVersion, int prodAlgorithmVersion) {
		for (StoredFormReader reader : READERS) {
			if (reader.storedFormVersion() == storedFormVersion && reader.reads(prodAlgorithmVersion)) return true;
		}
		return false;
	}

	/** Decision 19: a stored form this build does not read was written by an older build unless this says newer. */
	public static boolean newer(int storedFormVersion, int prodAlgorithmVersion) {
		return storedFormVersion != StoredFormFiles.STORED_FORM_VERSION ? storedFormVersion > StoredFormFiles.STORED_FORM_VERSION
			: prodAlgorithmVersion > StoredFormFiles.PROD_ALGORITHM_VERSION;
	}

	static StoredFormReader.Content content(RasterContainer.VerifiedIndex raster, StoredForm form) {
		int[] box = RealisticFluvialOverlay.ownedBox(form);
		return new StoredFormReader.Content(raster, box == null ? null : new LandmassEntry.OwnedBox(box[0], box[1], box[2], box[3]));
	}

	/** Stored form 5: the read layer in {@code hydrology.v2} as frozen with core revisions 5c and 5d. */
	private static final class Version5 implements StoredFormReader {
		@Override
		public int storedFormVersion() {
			return 5;
		}

		@Override
		public boolean reads(int prodAlgorithmVersion) {
			return prodAlgorithmVersion == StoredFormFiles.PROD_ALGORITHM_VERSION;
		}

		@Override
		public Content verifyContent(HydrologyArtifactStore artifacts, Path raster, ArtifactKey rasterKey, ArtifactKey vectorsKey) throws IOException {
			try (RasterContainer container = RasterContainer.open(raster, rasterKey, HydrologyArtifactCodecs.production(), LandmassStore.LIMITS)) {
				StoredForm form = StoredFormFiles.read(artifacts, container, rasterKey, vectorsKey, () -> false);
				return content(container.index(), form);
			}
		}

		@Override
		public RealisticFluvialOverlay.Island open(HydrologyArtifactStore artifacts, Path raster, RasterContainer.VerifiedIndex index, LandmassEntry entry,
			int cacheTiles) throws StoredLandmassException {
			LandmassEntry.StoredFormRef stored = entry.storedForm();
			StoredForm.Header header;
			try {
				header = StoredFormFiles.readHeader(index.header());
			} catch (IOException | RuntimeException failure) {
				throw new StoredLandmassException(entry.domainId(), StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.RASTER,
					"the raster header of " + stored.raster().fileName() + " cannot be used: " + failure.getMessage(), failure);
			}
			StoredFormFiles.ReaderData reader;
			try {
				reader = StoredFormFiles.readReaderData(artifacts, stored.raster(), stored.vectors(), index.header(), header);
			} catch (IOException | RuntimeException failure) {
				throw new StoredLandmassException(entry.domainId(), StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.VECTORS,
					"the channel vectors " + stored.vectors().fileName() + " cannot be used: " + failure.getMessage(), failure);
			}
			RasterTileCache tiles = new RasterTileCache(raster, index, cacheTiles);
			LandmassEntry.OwnedBox box = entry.ownedBox();
			return new RealisticFluvialOverlay.Island(new FluvialReader(reader.header(), tiles, reader.channels()), box.minX(), box.minZ(), box.maxX(), box.maxZ(),
				entry.riverContinents(), tiles);
		}
	}
}
