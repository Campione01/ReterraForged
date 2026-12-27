package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CanonicalSettingsFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

/**
 * Opens a stored REALISTIC result (manifest v3, one raster and one vectors file per island) as one {@link RealisticFluvialOverlay}.
 * <p>
 * Every open verifies every file the manifest names in full, streaming: the manifest and the vectors are decoded whole, each raster
 * envelope is hashed end to end and its tile index checked. Then each raster header must agree with its manifest entry and with
 * the expected identity, the vectors must belong to the raster, and the islands are built in manifest order, each with its reader
 * over a {@link RasterTileCache}, the manifest's owned box and river continents. Tiles are not decoded here; they load on first
 * use. Nothing is registered anywhere, nothing in the store is written, repaired or removed (the store is opened read-only).
 * <p>
 * Failures carry the reason a player can act on: BOUND_ELSEWHERE when the files belong to another seed, preset, settings or world
 * height; UNSUPPORTED_VERSION for a stored-form, producer or profile version this build does not read; CORRUPT for anything missing,
 * damaged or inconsistent, with the file and the check in the message. A read refused for heap is NOT_ENOUGH_MEMORY for this session.
 * <p>
 * No file stays open: each raster is verified once and only its header and tile index are kept; a tile load opens the file, reads
 * its tile and closes it again. So the store's files can be replaced or removed while an overlay lives (on Windows an open handle
 * prevents both), and a world folder is never pinned by the overlay.
 */
public final class FluvialRepository {
	public static final ArtifactLimits LIMITS = ArtifactLimits.PREVIEW;

	/**
	 * What the files must have been made for: the world's full seed, the preset's fingerprints and its Levels (units per normalised
	 * height and the sea level in blocks, {@link #seaLevelBlocks}).
	 */
	public record Identity(long seed, ArtifactFingerprint inputFingerprint, ArtifactFingerprint settingsFingerprint, int unitsPerNormalized,
		double seaLevel) {
		/** The identity of a world generating {@code preset} with {@code seed}; heights as the generator's Levels has them. */
		public static Identity of(Preset preset, long seed) {
			return ofWorld(preset, seed, StoredFormFiles.PROD_ALGORITHM_VERSION);
		}

		/**
		 * The terrain and shaping keys carried by a sealed world of this producer, including its ordered strata.
		 *
		 * @throws IllegalArgumentException this build opens no world of that producer
		 */
		public static Identity ofWorld(Preset preset, long seed, int producer) {
			var identity = producer > StoredFormFiles.PROD_ALGORITHM_VERSION ? null : forProducer(preset, seed, producer);
			if (identity == null) throw new IllegalArgumentException("This build opens no world of producer " + producer);
			return identity;
		}

		/** Project both keys from the same preset and producer. */
		public static @Nullable Identity forProducer(Preset preset, long seed, int producer) {
			ArtifactFingerprint settings = CanonicalSettingsFingerprint.ofWorld(preset.fluvialErosion(), producer);
			if (settings == null) return null;
			var strata = FluvialInputFingerprint.strata(preset, seed, ignored -> {});
			var levels = new Levels(preset.world().properties.terrainScaler(), preset.world().properties.seaLevel);
			return new Identity(seed, FluvialInputFingerprint.forProducer(preset, strata, producer), settings, levels.worldHeight, seaLevelBlocks(levels));
		}

		public Identity withSettings(ArtifactFingerprint settings) {
			return new Identity(this.seed, this.inputFingerprint, settings, this.unitsPerNormalized, this.seaLevel);
		}

		/**
		 * The sea level in blocks, the one definition for the solver's input, the raster header and this identity: RTF's land test is
		 * cell.height > Levels.water, so the shoreline lies at Levels.water x worldHeight (62 for a preset sea level of 63), not at
		 * Levels.waterLevel. Exactly this expression (float times int, then widened), so writer and reader agree bit for bit.
		 */
		public static double seaLevelBlocks(Levels levels) {
			return levels.water * levels.worldHeight;
		}
	}

	/** The overlay over the files, the identity it was checked against and the manifest it was built from. */
	public record Opened(RealisticFluvialOverlay overlay, Identity identity, WorldFluvialManifest.V3 manifest) implements AutoCloseable {
		/**
		 * Drops the decoded tiles; idempotent. There is no file handle to close (tiles are read with a handle per load), so the overlay
		 * stays usable and loads tiles again if it is read afterwards.
		 */
		@Override
		public void close() {
			if (this.overlay != null) {
				this.overlay.release();
			}
		}
	}

	private FluvialRepository() {
	}

	enum Part { MANIFEST, IDENTITY, PAYLOAD, RASTER, VECTORS }

	@FunctionalInterface
	interface Read<T> {
		T run() throws IOException, FluvialOverlayUnavailableException;
	}

	/** The same failure classification for opening, verifying and checking a cached island. */
	static class Reader {
		<T> T read(Part part, ArtifactKey key, @Nullable String island, Read<T> source) throws FluvialOverlayUnavailableException {
			try {
				return source.run();
			} catch (IOException | RuntimeException | OutOfMemoryError failure) {
				LandmassStore.checkOpenMemory(failure);
				if (failure instanceof UnsupportedArtifactVersionException version) {
					if (part == Part.RASTER) throw unsupportedRaster(key, version);
					if (part == Part.VECTORS) throw unsupportedVersion(version.getMessage(), version);
				}
				String detail = switch (part) {
					case MANIFEST -> "the landscape manifest " + key.fileName() + " is missing or damaged: ";
					case IDENTITY, PAYLOAD -> "the landscape manifest " + key.fileName() + " is damaged: ";
					case RASTER -> "the landscape file " + key.fileName() + " is damaged: ";
					case VECTORS -> "the channel vectors " + key.fileName() + " of island " + island + " cannot be used: ";
				};
				throw corrupt(detail + failure.getMessage(), failure);
			}
		}
	}

	private static final Reader FILES = new Reader();

	/**
	 * @param storeRoot the store's root; the files are in its {@code v1/} directory
	 * @param cacheTiles decoded tiles each island's cache may hold
	 */
	public static Opened open(Path storeRoot, ArtifactKey manifestKey, Identity expected, int cacheTiles) throws FluvialOverlayUnavailableException {
		return load(storeRoot, manifestKey, expected, cacheTiles, true, FILES);
	}

	/** Every check of {@link #open}, then everything is closed again; nothing is kept. */
	public static WorldFluvialManifest.V3 verify(Path storeRoot, ArtifactKey manifestKey, Identity expected) throws FluvialOverlayUnavailableException {
		return load(storeRoot, manifestKey, expected, 1, false, FILES).manifest();
	}

	static Opened load(Path storeRoot, ArtifactKey manifestKey, Identity expected, int cacheTiles, boolean keep, Reader files)
		throws FluvialOverlayUnavailableException {
		if (manifestKey == null || manifestKey.kind() != ArtifactKind.MANIFEST || manifestKey.semanticVersion() != WorldFluvialManifest.V3.SEMANTIC_VERSION) {
			throw new FluvialOverlayUnavailableException(Reason.UNSUPPORTED_VERSION, "the landscape names a manifest "
				+ (manifestKey == null ? "of no kind" : manifestKey.kind() + " version " + manifestKey.semanticVersion()) + " (this build reads MANIFEST version "
				+ WorldFluvialManifest.V3.SEMANTIC_VERSION + ")");
		}
		HydrologyArtifactStore store;
		try {
			store = new HydrologyArtifactStore(storeRoot, LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.NONE, HydrologyArtifactStore.Mode.WORLD);
		} catch (RuntimeException | OutOfMemoryError failure) {
			LandmassStore.checkOpenMemory(failure);
			throw failure;
		} catch (IOException failure) {
			LandmassStore.checkOpenMemory(failure);
			throw corrupt("the landscape store " + storeRoot + " cannot be opened: " + failure.getMessage(), failure);
		}
		WorldFluvialManifest.V3 manifest = readManifest(store, manifestKey, expected, files);
		List<RealisticFluvialOverlay.Island> islands = new ArrayList<>();
		for (WorldFluvialManifest.IslandEntryV3 entry : manifest.islands()) {
			var verified = verifyIsland(store, manifest, entry, expected, files);
			if (keep) {
				RasterTileCache tiles = new RasterTileCache(verified.path(), verified.raster(), cacheTiles);
				var reader = verified.reader();
				islands.add(new RealisticFluvialOverlay.Island(reader.reader(tiles), entry.ownedMinX(), entry.ownedMinZ(),
					entry.ownedMaxX(), entry.ownedMaxZ(), entry.riverContinents(), tiles, verified.rills()));
			}
		}
		RealisticFluvialOverlay overlay = keep ? new RealisticFluvialOverlay(islands, expected.unitsPerNormalized()) : null;
		return new Opened(overlay, expected, manifest);
	}

	/** Applies the same raster and vector admission as the READY reader to one checked preview manifest member. */
	public static RasterContainer.Header verifyCachedIsland(HydrologyArtifactStore store, WorldFluvialManifest.V3 manifest,
		WorldFluvialManifest.IslandEntryV3 entry, Identity expected) throws FluvialOverlayUnavailableException {
		return verifyIsland(store, manifest, entry, expected, FILES).raster().header();
	}

	private record VerifiedIsland(Path path, RasterContainer.VerifiedIndex raster, StoredFormFiles.ReaderData reader, RillPlan rills) {}

	private static VerifiedIsland verifyIsland(HydrologyArtifactStore store, WorldFluvialManifest.V3 manifest,
		WorldFluvialManifest.IslandEntryV3 entry, Identity expected, Reader files) throws FluvialOverlayUnavailableException {
		ArtifactKey rasterKey = entry.rasterKey();
		Path path = store.directory().resolve(rasterKey.fileName());
		if (!Files.isRegularFile(path)) {
			throw corrupt("the landscape file " + rasterKey.fileName() + " of island " + entry.domainId() + " is missing", null);
		}
		var raster = files.read(Part.RASTER, rasterKey, entry.domainId(), () -> {
			var index = RasterContainer.openIndex(path, rasterKey, HydrologyArtifactCodecs.production(), LIMITS);
			store.markUsed(rasterKey);
			return index;
		});
		RasterContainer.Header header = raster.header();
		requireRaster(manifest, entry, header, expected);
		return files.read(Part.VECTORS, entry.vectorsKey(), entry.domainId(), () -> {
			var stored = StoredFormFiles.readHeader(header);
			var rills = entry.rills() == null ? RillPlan.EMPTY : RillPlanArtifact.forIsland(entry).readFrom(store);
			return new VerifiedIsland(path, raster, StoredFormFiles.readReaderData(store, rasterKey, entry.vectorsKey(), header, stored), rills);
		});
	}

	// The identity fields are read before the payload is interpreted, so another world's or a newer build's manifest is reported
	// as such and not as damage.
	private static WorldFluvialManifest.V3 readManifest(HydrologyArtifactStore store, ArtifactKey key, Identity expected, Reader files)
		throws FluvialOverlayUnavailableException {
		byte[] payload = files.read(Part.MANIFEST, key, null, () -> store.readRequired(key, RAW));
		files.read(Part.IDENTITY, key, null, () -> {
			requireIdentity(payload, expected);
			return null;
		});
		return files.read(Part.PAYLOAD, key, null,
			() -> new WorldFluvialManifestSerializer.V3(key, expected.seed(), expected.inputFingerprint(), expected.settingsFingerprint()).deserialize(payload));
	}

	private static void requireIdentity(byte[] payload, Identity expected) throws IOException, FluvialOverlayUnavailableException {
		try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
			input.readInt();
			int version = input.readInt();
			if (version != WorldFluvialManifest.V3.SEMANTIC_VERSION) {
				throw new FluvialOverlayUnavailableException(Reason.UNSUPPORTED_VERSION, "the landscape manifest has version " + version + " (this build reads "
					+ WorldFluvialManifest.V3.SEMANTIC_VERSION + ")");
			}
			input.readUnsignedByte();
			long seed = input.readLong();
			byte[] inputHex = new byte[input.readUnsignedShort()];
			input.readFully(inputHex);
			byte[] settings = new byte[ArtifactFingerprint.BYTE_LENGTH];
			input.readFully(settings);
			if (seed != expected.seed()) {
				throw boundElsewhere("the landscape was prepared for seed " + seed + ", this world's seed is " + expected.seed());
			}
			if (!new String(inputHex, StandardCharsets.US_ASCII).equals(expected.inputFingerprint().value())) {
				throw boundElsewhere("the landscape was prepared for another terrain preset than the one this world generates with");
			}
			if (!ArtifactFingerprint.ofBytes(settings).equals(expected.settingsFingerprint())) {
				throw boundElsewhere("the landscape was prepared with other REALISTIC hydrology settings than this world's");
			}
		}
	}

	private static void requireRaster(WorldFluvialManifest.V3 manifest, WorldFluvialManifest.IslandEntryV3 island, RasterContainer.Header raster,
		Identity expected) throws FluvialOverlayUnavailableException {
		String name = island.rasterKey().fileName();
		try {
			raster.profile().requireSupported("Fluvial raster");
			StoredFormFiles.requireReadableProducer("Fluvial raster", raster.storedFormVersion(), raster.prodAlgorithmVersion());
		} catch (UnsupportedArtifactVersionException failure) {
			throw unsupportedRaster(island.rasterKey(), failure);
		}
		ArtifactFingerprint fingerprint = StoredFormFiles.rasterFingerprint(manifest.worldSeed(), manifest.inputFingerprint(),
			manifest.settingsFingerprint(), raster);
		if (!raster.domainId().equals(island.domainId()) || !raster.storedFormHash().equals(island.storedFormHash()) || raster.originX() != island.originX()
			|| raster.originZ() != island.originZ() || raster.spacing() != island.spacing() || raster.width() != island.width()
			|| raster.height() != island.height() || !island.rasterFingerprint().equals(fingerprint)
			|| (raster.profile().isFast() && !island.enclosed())) {
			throw corrupt("the landscape file " + name + " does not match its manifest entry for island " + island.domainId(), null);
		}
		if (raster.unitsPerNormalized() != expected.unitsPerNormalized()) {
			throw boundElsewhere("the landscape was prepared for a terrain height of " + raster.unitsPerNormalized() + " blocks, this world's is "
				+ expected.unitsPerNormalized());
		}
		if (raster.seaLevel() != expected.seaLevel()) {
			throw boundElsewhere("the landscape was prepared for sea level " + raster.seaLevel() + ", this world's is " + expected.seaLevel());
		}
	}

	private static FluvialOverlayUnavailableException unsupportedRaster(ArtifactKey key, UnsupportedArtifactVersionException failure) {
		return unsupportedVersion("the landscape file " + key.fileName() + ": " + failure.getMessage(), failure);
	}

	private static FluvialOverlayUnavailableException unsupportedVersion(String detail, UnsupportedArtifactVersionException failure) {
		VersionDirection direction = failure.foundVersion() > failure.supportedVersion() ? VersionDirection.NEWER : VersionDirection.OLDER;
		return FluvialOverlayUnavailableException.unsupportedVersion(detail, direction);
	}

	private static FluvialOverlayUnavailableException corrupt(String detail, Throwable cause) {
		return cause == null ? new FluvialOverlayUnavailableException(Reason.CORRUPT, detail)
			: new FluvialOverlayUnavailableException(Reason.CORRUPT, detail, cause);
	}

	private static FluvialOverlayUnavailableException boundElsewhere(String detail) {
		return new FluvialOverlayUnavailableException(Reason.BOUND_ELSEWHERE, detail);
	}

	private static final ArtifactSerializer<byte[]> RAW = new ArtifactSerializer<>() {
		@Override
		public byte[] serialize(byte[] value) {
			return value;
		}

		@Override
		public byte[] deserialize(byte[] payload) {
			return payload;
		}
	};
}
