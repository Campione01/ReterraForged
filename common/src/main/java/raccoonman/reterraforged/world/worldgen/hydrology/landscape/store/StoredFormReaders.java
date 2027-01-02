package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.stream.Stream;

import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities.World;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * Readers for the current stored form and published earlier producers. Decision 19 governs preparation reuse.
 */
public final class StoredFormReaders {
	private static final List<Versioned> READERS = Stream.of(
		new Versioned(StoredForm.LEGACY_VERSION, StoredFormFiles.LEGACY_PROD_ALGORITHM_VERSION),
		new Versioned(StoredForm.ADAPTIVE_VERSION, StoredFormFiles.ADAPTIVE_PROD_ALGORITHM_VERSION),
		new Versioned(StoredForm.EPOCH_HISTORY_VERSION, StoredFormFiles.EPOCH_HISTORY_PROD_ALGORITHM_VERSION),
		new Versioned(StoredForm.PREVIOUS_VERSION, StoredFormFiles.PREVIOUS_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.BLOCK_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.PORTABLE_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.COVERAGE_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.SEGMENTED_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.CONFLUENCE_PROD_ALGORITHM_VERSION),
		// Keep 22 readable and skip both unpublished producers, 23 and 24.
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.BANK_AND_LAKE_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.NATURAL_RIVERS_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.FINER_RIVERS_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.WATERFALLS_PROD_ALGORITHM_VERSION),
		new Versioned(StoredFormFiles.STORED_FORM_VERSION, StoredFormFiles.ICE_SHORE_PROD_ALGORITHM_VERSION)
	).filter(reader -> reader.algorithm() <= StoredFormFiles.PROD_ALGORITHM_VERSION).toList();

	private StoredFormReaders() {
	}

	/** Only releases between the seal and today's writer need another projection. Producers through 28 used the seal. */
	static Map<Integer, FluvialRepository.Identity> earlierWriters(int founding, IntFunction<World> identities) {
		var writers = new HashMap<Integer, FluvialRepository.Identity>();
		for (var reader : READERS) {
			int producer = reader.algorithm();
			if (producer <= founding || producer <= StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION
				|| producer == StoredFormFiles.PROD_ALGORITHM_VERSION) continue;
			var world = identities.apply(producer);
			if (world != null) writers.put(producer, world.repository());
		}
		return Map.copyOf(writers);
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
		int newestAlgorithm = 0;
		for (var reader : READERS) {
			if (reader.storedFormVersion() == storedFormVersion) newestAlgorithm = Math.max(newestAlgorithm, reader.algorithm());
		}
		return newestAlgorithm == 0 ? storedFormVersion > StoredFormFiles.STORED_FORM_VERSION : prodAlgorithmVersion > newestAlgorithm;
	}

	static StoredFormReader.Content content(RasterContainer.VerifiedIndex raster, StoredForm form) {
		int[] box = RealisticFluvialOverlay.ownedBox(form);
		return new StoredFormReader.Content(raster, box == null ? null : new LandmassEntry.OwnedBox(box[0], box[1], box[2], box[3]));
	}

	@FunctionalInterface
	interface PartRead<T> {
		T read() throws IOException;
	}

	/** The header and vectors share a failure boundary. Only a failed data check can mark the part corrupt. */
	static <T> T readPart(LandmassEntry entry, StoredLandmassException.Part part, PartRead<T> read) throws StoredLandmassException {
		try {
			return read.read();
		} catch (IOException | RuntimeException failure) {
			LandmassStore.rethrowReadAbort(failure);
			if (part == StoredLandmassException.Part.VECTORS && failure instanceof UnsupportedArtifactVersionException version) {
				throw new StoredLandmassException(entry.domainId(), StoredLandmassException.Reason.UNSUPPORTED_VERSION, part,
					version.getMessage(), version.foundVersion() > version.supportedVersion() ? VersionDirection.NEWER : VersionDirection.OLDER, failure);
			}
			var stored = entry.storedForm();
			String file = part == StoredLandmassException.Part.RASTER ? "raster header of " + stored.raster().fileName()
				: "channel vectors " + stored.vectors().fileName();
			throw new StoredLandmassException(entry.domainId(), StoredLandmassException.Reason.CORRUPT, part,
				"the " + file + " cannot be used: " + failure.getMessage(), failure);
		}
	}

	private record Versioned(int storedFormVersion, int algorithm) implements StoredFormReader {
		@Override
		public boolean reads(int prodAlgorithmVersion) {
			return prodAlgorithmVersion == algorithm;
		}

		@Override
		public Content verifyContent(HydrologyArtifactStore artifacts, Path raster, ArtifactKey rasterKey, ArtifactKey vectorsKey) throws IOException {
			try (RasterContainer container = RasterContainer.open(raster, rasterKey, HydrologyArtifactCodecs.production(), LandmassStore.LIMITS)) {
				requireRecordedProducer(container.header());
				StoredForm form = StoredFormFiles.read(artifacts, container, rasterKey, vectorsKey, () -> false);
				return content(container.index(), form);
			}
		}

		@Override
		public WrittenContent verifyWritten(HydrologyArtifactStore artifacts, Path raster, StoredFormFiles.Written files, StoredForm form,
			HydrologyParallelism workers) throws IOException {
			try (RasterContainer container = RasterContainer.open(raster, files.raster(), HydrologyArtifactCodecs.production(), LandmassStore.LIMITS)) {
				requireRecordedProducer(container.header());
				var read = StoredFormFiles.checkWritten(artifacts, container, files, form, () -> false, StoredFormFiles.GrantObserver.NONE, workers);
				return new WrittenContent(content(container.index(), read.view()), read.rows());
			}
		}

		@Override
		public RealisticFluvialOverlay.Island open(HydrologyArtifactStore artifacts, Path raster, RasterContainer.VerifiedIndex index, LandmassEntry entry,
			int cacheTiles, HydrologyParallelism workers) throws StoredLandmassException {
			LandmassEntry.StoredFormRef stored = entry.storedForm();
			var header = readPart(entry, StoredLandmassException.Part.RASTER, () -> {
				requireRecordedProducer(index.header());
				return StoredFormFiles.readHeader(index.header());
			});
			var reader = readPart(entry, StoredLandmassException.Part.VECTORS,
				() -> StoredFormFiles.readReaderData(artifacts, stored.raster(), stored.vectors(), index.header(), header, workers));
			RasterTileCache tiles = new RasterTileCache(raster, index, cacheTiles);
			LandmassEntry.OwnedBox box = entry.ownedBox();
			return new RealisticFluvialOverlay.Island(reader.reader(tiles), box.minX(), box.minZ(), box.maxX(), box.maxZ(),
				entry.riverContinents(), tiles);
		}

		private void requireRecordedProducer(RasterContainer.Header header) throws RequiredArtifactException {
			if (header.storedFormVersion() != storedFormVersion || header.prodAlgorithmVersion() != algorithm) {
				throw new RequiredArtifactException("Raster producer " + header.storedFormVersion() + "/" + header.prodAlgorithmVersion()
					+ " differs from recorded producer " + storedFormVersion + "/" + algorithm);
			}
		}
	}
}
