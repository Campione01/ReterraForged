package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.mojang.serialization.Lifecycle;
import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.TagKey;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.PresetTerrainTypeNoise;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.CanonicalRepositoryFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBundleExporter;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * Pins the world-facing expression of the historical payload. The generator reproduces that payload in current-format artifact files.
 * Regenerate explicitly using this class's main on the test runtime classpath with
 * {@code -Dreterraforged.updateStoredWorldExpression=<fresh absolute directory>}. The committed store-v1 resources are historical.
 */
public final class StoredWorldExpressionTest {
	private static final String ROOT = "/fluvial/stored-world-expression-5-11-d10/";
	private static final String INTERIM_ROOT = "/fluvial/stored-world-expression-5-11/";
	private static final String PIN = "overlay.sha256";
	private static final Map<Integer, String> BINDING_SHA256 = Map.ofEntries(
		Map.entry(StoredFormFiles.MATERIAL_PROD_ALGORITHM_VERSION, "60dab06259e1c30f63e189c140899ff0370d0e221663236ab297d3d85ec0d6e5"),
		Map.entry(StoredFormFiles.SEGMENTED_PROD_ALGORITHM_VERSION, "ebd36f175d8988fca76989c0d64c51ebb48c66edf525aad12fade9685a328a68"),
		Map.entry(StoredFormFiles.CONFLUENCE_PROD_ALGORITHM_VERSION, "4ee5e6609de95c9fc81e4e74d1a6b8d4f84f7fb1a139d16b81382557cbb970c6"),
		Map.entry(StoredFormFiles.RETREAT_PROD_ALGORITHM_VERSION, "a53be151129704c4b42046ae1f4cde31359d9090bcc0f1c33de14a303b2ce4c8"),
		Map.entry(StoredFormFiles.LAYERED_BANKS_PROD_ALGORITHM_VERSION, "055d32e948cfcf26f03cfa6ab625f1f31e42e62737beeb6890bcd6ec6f78c7c6"),
		Map.entry(StoredFormFiles.BANK_AND_LAKE_PROD_ALGORITHM_VERSION, "64a5bcb14755f185dff4f38dfd2b0e48cb5bb69a7a688ce3bef9447236a2ffaf"),
		Map.entry(StoredFormFiles.NATURAL_RIVERS_PROD_ALGORITHM_VERSION, "f661eed600e6273e8f4d267a02765dc0c1c33c5e7edaab50c0137a5adca63ff4"),
		Map.entry(StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION, "ef5f17674ff019602c66e0850d89e14db9b4e0132cb7309414ab02f62e5db75c"),
		Map.entry(StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION, "c284fea3f4b2e041ed6ed7a377afd18bd9ae61114c867ba08fa3e8b0b28ebb21"),
		Map.entry(StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION, "7133adecb7c1ad7d0338b5accc42ebe91c90688fef09cb9e9ba5e3e1b0b001b3"),
		Map.entry(StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION, "b89230219a639f7070eb97a0cb66c6f607c88e94f57a81c3198c5a6972b7962b"),
		Map.entry(StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION, "47b822afba1fb225d07eef371ef0140e40e356b9a31701add0381edaa525e3ed"),
		Map.entry(StoredFormFiles.FINER_RIVERS_PROD_ALGORITHM_VERSION, "061588a97f312b083112c357c0b4af82761803994e8c2e2a74d38e9c2f5c67ed"),
		Map.entry(StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION, "6375dffd15aeede66781fb50b5e5a2e282c3be4cfe6a4d078662aed0e6fc6eb8"),
		// The two unpublished producers bind the placement filter even without ice. Overlay pins stay unchanged.
		Map.entry(StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION, "41bf6bfbece61e05e51c92aed64be1a8e3113d33f173ae302959321e38cb86bc"),
		Map.entry(StoredFormFiles.WATERFALLS_PROD_ALGORITHM_VERSION, "54945d9f4d0960e63d794df7a6274a96d43d8ee17dc7a6c32549c41eb8cf0a90"));
	// Keep the historical LEGACY expression immutable. The same verified payload
	// rekeyed for the current reader uses the SECTION expression.
	private static final Map<Integer, String> OVERLAY_SHA256 = overlayPins();

	private static Map<Integer, String> overlayPins() {
		var pins = new java.util.HashMap<>(Map.of(
		StoredFormFiles.CONFLUENCE_PROD_ALGORITHM_VERSION, "7dd60a11a2e90d787d2bfb274b245f2bcd9a6447e3a65833983378d3609923ba",
		StoredFormFiles.LAYERED_BANKS_PROD_ALGORITHM_VERSION, "cfffda9e50ae8b9063414e87258fdae1de540959fbddf7de9f8dc6c3fc18869d",
		StoredFormFiles.BANK_AND_LAKE_PROD_ALGORITHM_VERSION, "cfffda9e50ae8b9063414e87258fdae1de540959fbddf7de9f8dc6c3fc18869d",
		StoredFormFiles.NATURAL_RIVERS_PROD_ALGORITHM_VERSION, "cfffda9e50ae8b9063414e87258fdae1de540959fbddf7de9f8dc6c3fc18869d",
		StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION, "cfffda9e50ae8b9063414e87258fdae1de540959fbddf7de9f8dc6c3fc18869d",
		StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION, "cfffda9e50ae8b9063414e87258fdae1de540959fbddf7de9f8dc6c3fc18869d",
		StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION, "cfffda9e50ae8b9063414e87258fdae1de540959fbddf7de9f8dc6c3fc18869d",
		StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION, "cfffda9e50ae8b9063414e87258fdae1de540959fbddf7de9f8dc6c3fc18869d",
		StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION, "cfffda9e50ae8b9063414e87258fdae1de540959fbddf7de9f8dc6c3fc18869d",
		StoredFormFiles.FINER_RIVERS_PROD_ALGORITHM_VERSION, "cfffda9e50ae8b9063414e87258fdae1de540959fbddf7de9f8dc6c3fc18869d"));
		pins.put(StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION, "cfffda9e50ae8b9063414e87258fdae1de540959fbddf7de9f8dc6c3fc18869d");
		pins.put(StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION, "cfffda9e50ae8b9063414e87258fdae1de540959fbddf7de9f8dc6c3fc18869d");
		pins.put(StoredFormFiles.WATERFALLS_PROD_ALGORITHM_VERSION, pins.get(StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION));
		pins.put(StoredFormFiles.ICE_SHORE_PROD_ALGORITHM_VERSION, pins.get(StoredFormFiles.WATERFALLS_PROD_ALGORITHM_VERSION));
		return Map.copyOf(pins);
	}
	private static final String UPDATE = "reterraforged.updateStoredWorldExpression";
	private static final String BUMP = "bump PROD_ALGORITHM_VERSION first, then regenerate: ";
	private static final int STORE_VERSION_OFFSET = 2 * Integer.BYTES;
	private static final int STORED_FORM_VERSION_OFFSET = 6 * Integer.BYTES;
	private static final int ALGORITHM_VERSION_OFFSET = 7 * Integer.BYTES;
	static final long SEED = 0x456701230000002aL;
	private static final int RADIUS = 896;
	/** StoredWorldExpressionSamples only: receives every hashed sample record, to compare two builds value by value. */
	static java.io.OutputStream samples;

	@Test
	void importedStoredBytesKeepTheirWorldExpression(@TempDir Path scratch) throws Exception {
		TestContexts.bootstrapMinecraft();
		String update = System.getProperty(UPDATE);
		if (update != null) {
			regenerate(scratch, Path.of(update));
			return;
		}
		var pack = scratch.resolve("pack");
		var binding = copyArchivedBundle(pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY));
		String expected;
		try (var input = resource(PIN)) {
			expected = new String(input.readAllBytes(), StandardCharsets.US_ASCII).strip();
		}
		assertEquals(OVERLAY_SHA256.get(StoredFormFiles.CONFLUENCE_PROD_ALGORITHM_VERSION), expected, "archived expression");
		assertEquals(OVERLAY_SHA256.get(StoredFormFiles.PROD_ALGORITHM_VERSION),
			importAndHash(pack, scratch.resolve("world"), binding), BUMP + "stored-world expression SHA-256");
	}

	@Test
	void interim511FailsTheRecomputedContentHash(@TempDir Path scratch) throws Exception {
		String bundle = WorldFluvialBinding.BUNDLE_DIRECTORY + '/';
		WorldFluvialBinding binding;
		try (var input = resource(INTERIM_ROOT, bundle + WorldFluvialBinding.FILE_NAME)) {
			binding = WorldFluvialBinding.deserialize(withCurrentFixtureVersions(input.readAllBytes()));
		}
		var raster = binding.artifactKeys().stream().filter(key -> key.kind() == ArtifactKind.RASTER).findFirst().orElseThrow();
		var vectors = binding.artifactKeys().stream().filter(key -> key.kind() == ArtifactKind.VECTORS).findFirst().orElseThrow();
		var limits = ArtifactLimits.PREVIEW;
		var store = new HydrologyArtifactStore(scratch, limits, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		Files.createDirectories(store.directory());
		for (var key : List.of(raster, vectors)) {
			try (var input = resource(INTERIM_ROOT, bundle + historicalArtifactName(key))) {
				Files.copy(input, store.directory().resolve(key.fileName()));
			}
		}
		var failure = assertThrows(RequiredArtifactException.class, () -> StoredFormFiles.read(store, limits, raster, vectors));
		assertEquals("Stored fluvial form content hash does not match", failure.getMessage());
	}

	/**
	 * Regeneration must reproduce the archived payload and world expression through the current writer.
	 */
	@Test
	@org.junit.jupiter.api.extension.ExtendWith(raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine.class)
	void theGeneratorReproducesTheCommittedBundle(@TempDir Path scratch) throws Exception {
		TestContexts.bootstrapMinecraft();
		Path output = scratch.resolve("regenerated");
		regenerate(Files.createDirectory(scratch.resolve("work")), output);
		Path bundle = output.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
		Path archived = scratch.resolve("archived");
		var historicalBinding = copyArchivedBundle(archived);
		var reference = bundleStore(archived);
		var historicalManifest = readManifest(reference, historicalBinding);
		var island = historicalManifest.island(0);
		var header = RasterContainer.peekHeader(archived.resolve(island.rasterKey().fileName()), island.rasterKey(), FluvialRepository.LIMITS);
		assertEquals(island.storedFormHash(), header.storedFormHash());
		var original = StoredFormFiles.read(reference, FluvialRepository.LIMITS, island.rasterKey(), island.vectorsKey());
		var expectedStore = HydrologyArtifactStore.at(scratch.resolve("expected"), FluvialRepository.LIMITS,
			HydrologyArtifactCodecs.production(), CompressionCodec.NONE, HydrologyArtifactStore.Mode.PREVIEW);
		// Round 6 adds the production shaping controls to the settings identity.
		var settingsFingerprint = FluvialInputFingerprint.settings(preset().fluvialErosion());
		var terrain = FluvialInputFingerprint.from(preset());
		var written = StoredFormFiles.write(expectedStore, historicalManifest.worldSeed(), terrain,
			settingsFingerprint, island.domainId(), header.unitsPerNormalized(), header.inputContentHash(), original.withCurrentVersion());
		var currentIsland = new WorldFluvialManifest.IslandEntryV3(0, island.domainId(), written.raster().fingerprint(), written.vectors().fingerprint(),
			written.storedFormHash(), island.originX(), island.originZ(), island.width(), island.height(), island.spacing(),
			island.ownedMinX(), island.ownedMinZ(), island.ownedMaxX(), island.ownedMaxZ(), island.enclosed(), island.riverContinents());
		var currentManifest = WorldFluvialManifest.V3.create(historicalManifest.worldSeed(), terrain,
			settingsFingerprint, new WorldFluvialManifest.IslandEntryV3[] { currentIsland });
		expectedStore.write(currentManifest.key(), currentManifest, new WorldFluvialManifestSerializer.V3(currentManifest.key(),
			currentManifest.worldSeed(), currentManifest.inputFingerprint(), currentManifest.settingsFingerprint()), CompressionCodec.DEFLATE);
		var binding = WorldFluvialBinding.from(currentManifest);
		byte[] regeneratedBinding = Files.readAllBytes(bundle.resolve(WorldFluvialBinding.FILE_NAME));
		assertArrayEquals(binding.serialize(), regeneratedBinding, BUMP + "binding");
		assertEquals(StoredFormFiles.ICE_SHORE_PROD_ALGORITHM_VERSION, ByteBuffer.wrap(regeneratedBinding).getInt(ALGORITHM_VERSION_OFFSET));
		for (int producer : new int[] { StoredFormFiles.FINER_RIVERS_PROD_ALGORITHM_VERSION, StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION,
				StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION, StoredFormFiles.WATERFALLS_PROD_ALGORITHM_VERSION,
				StoredFormFiles.ICE_SHORE_PROD_ALGORITHM_VERSION }) {
			// From 34 on the terrain key includes the droplet placement filter. Rebind each raster and
			// manifest using its own terrain key while the expression of the original payload stays pinned.
			var projected = FluvialRepository.Identity.ofWorld(preset(), historicalManifest.worldSeed(), producer).inputFingerprint();
			var raster = HydrologyArtifactFingerprints.raster(historicalManifest.worldSeed(), projected, settingsFingerprint,
				island.domainId(), producer, StoredFormFiles.STORED_FORM_VERSION, island.originX(), island.originZ(), island.spacing(),
				island.width(), island.height(), written.storedFormHash());
			var priorIsland = new WorldFluvialManifest.IslandEntryV3(0, island.domainId(), raster,
				HydrologyArtifactFingerprints.vectors(raster, written.storedFormHash()), written.storedFormHash(),
				island.originX(), island.originZ(), island.width(), island.height(), island.spacing(), island.ownedMinX(),
				island.ownedMinZ(), island.ownedMaxX(), island.ownedMaxZ(), island.enclosed(), island.riverContinents());
			var prior = WorldFluvialManifest.V3.create(historicalManifest.worldSeed(), projected,
				settingsFingerprint, new WorldFluvialManifest.IslandEntryV3[] { priorIsland });
			byte[] bytes = WorldFluvialBinding.from(prior).serialize();
			if (producer == StoredFormFiles.ICE_SHORE_PROD_ALGORITHM_VERSION) {
				assertArrayEquals(bytes, regeneratedBinding, BUMP + "binding from projected raster and vectors");
			} else {
				assertNotEquals(raster, written.raster().fingerprint());
				ByteBuffer.wrap(bytes).putInt(ALGORITHM_VERSION_OFFSET, producer);
				int body = bytes.length - ArtifactFingerprint.BYTE_LENGTH;
				System.arraycopy(ArtifactFingerprint.hash(Arrays.copyOf(bytes, body)).bytes(), 0, bytes, body, ArtifactFingerprint.BYTE_LENGTH);
				assertEquals(BINDING_SHA256.get(producer), ArtifactFingerprint.hash(bytes).value(), "producer " + producer);
			}
		}
		List<String> expected = new java.util.ArrayList<>(List.of(WorldFluvialBinding.FILE_NAME));
		for (var key : binding.artifactKeys()) {
			assertArrayEquals(Files.readAllBytes(expectedStore.directory().resolve(key.fileName())), Files.readAllBytes(bundle.resolve(key.fileName())),
				BUMP + key.fileName());
			expected.add(key.fileName());
		}
		try (var files = Files.list(bundle)) {
			assertEquals(new java.util.TreeSet<>(expected), new java.util.TreeSet<>(files.map(file -> file.getFileName().toString()).toList()),
				BUMP + "the regenerated bundle holds exactly the expected files");
		}
		assertEquals(OVERLAY_SHA256.get(StoredFormFiles.PROD_ALGORITHM_VERSION),
			Files.readString(output.resolve(PIN), StandardCharsets.US_ASCII).strip(), BUMP + PIN);
	}

	private static WorldFluvialBinding copyArchivedBundle(Path directory) throws IOException {
		Files.createDirectories(directory);
		String prefix = WorldFluvialBinding.BUNDLE_DIRECTORY + '/';
		byte[] adapted;
		try (var input = resource(prefix + WorldFluvialBinding.FILE_NAME)) {
			adapted = withCurrentFixtureVersions(input.readAllBytes());
		}
		var binding = WorldFluvialBinding.deserialize(adapted);
		assertEquals(1, binding.islands().length);
		Files.write(directory.resolve(WorldFluvialBinding.FILE_NAME), adapted);
		for (var key : binding.artifactKeys()) {
			try (var input = resource(prefix + historicalArtifactName(key))) {
				Files.copy(input, directory.resolve(key.fileName()));
			}
		}
		return binding;
	}

	private static HydrologyArtifactStore bundleStore(Path directory) throws IOException {
		return HydrologyArtifactStore.at(directory, FluvialRepository.LIMITS, HydrologyArtifactCodecs.production(),
			CompressionCodec.NONE, HydrologyArtifactStore.Mode.WORLD);
	}

	private static WorldFluvialManifest.V3 readManifest(HydrologyArtifactStore store, WorldFluvialBinding binding) throws IOException {
		var manifest = store.readRequired(binding.manifestKey(), new WorldFluvialManifestSerializer.V3(binding.manifestKey(), binding.worldSeed(),
			binding.inputFingerprint(), binding.settingsFingerprint()));
		binding.requireManifest(manifest);
		return manifest;
	}

	private static String historicalArtifactName(ArtifactKey key) {
		return key.fingerprint().value() + '.' + key.kind().extension() + ".zst";
	}

	/** Adapts a frozen binding in memory by changing only the transport namespace and its checksum. */
	static byte[] withCurrentStoreVersion(byte[] historical) {
		int bodyLength = historical.length - ArtifactFingerprint.BYTE_LENGTH;
		byte[] body = Arrays.copyOf(historical, bodyLength);
		assertArrayEquals(ArtifactFingerprint.hash(body).bytes(), Arrays.copyOfRange(historical, bodyLength, historical.length),
			"historical binding checksum");
		ByteBuffer fields = ByteBuffer.wrap(body);
		assertEquals(1, fields.getInt(STORE_VERSION_OFFSET), "historical binding store version");
		fields.putInt(STORE_VERSION_OFFSET, HydrologyArtifactStore.STORE_VERSION);
		byte[] current = Arrays.copyOf(body, historical.length);
		byte[] checksum = ArtifactFingerprint.hash(body).bytes();
		System.arraycopy(checksum, 0, current, bodyLength, checksum.length);
		return current;
	}

	/** Allows the fixture to read v3 keys. The archived raster and vectors still carry and validate their original producer versions. */
	private static byte[] withCurrentFixtureVersions(byte[] historical) {
		byte[] adapted = withCurrentStoreVersion(historical);
		var fields = ByteBuffer.wrap(adapted);
		assertEquals(5, fields.getInt(STORED_FORM_VERSION_OFFSET), "archived stored form");
		assertEquals(11, fields.getInt(ALGORITHM_VERSION_OFFSET), "archived algorithm");
		fields.putInt(STORED_FORM_VERSION_OFFSET, StoredFormFiles.STORED_FORM_VERSION);
		fields.putInt(ALGORITHM_VERSION_OFFSET, StoredFormFiles.PROD_ALGORITHM_VERSION);
		int bodyLength = adapted.length - ArtifactFingerprint.BYTE_LENGTH;
		byte[] checksum = ArtifactFingerprint.hash(Arrays.copyOf(adapted, bodyLength)).bytes();
		System.arraycopy(checksum, 0, adapted, bodyLength, checksum.length);
		return adapted;
	}

	public static void main(String[] args) throws Exception {
		String update = System.getProperty(UPDATE);
		if (args.length != 0 || update == null) throw new IllegalArgumentException("Set -D" + UPDATE + "=<fresh absolute directory>");
		TestContexts.bootstrapMinecraft();
		Path scratch = Files.createTempDirectory("rtf-stored-world-expression-").toRealPath();
		try {
			regenerate(scratch, Path.of(update));
		} finally {
			List<Path> paths;
			try (var walk = Files.walk(scratch)) {
				paths = walk.sorted(Comparator.reverseOrder()).toList();
			}
			for (Path path : paths) Files.delete(path);
		}
	}

	static void regenerate(Path scratch, Path requested) throws Exception {
		if (!requested.isAbsolute() || requested.getParent() == null) throw new IllegalArgumentException("Use a fresh absolute output directory");
		var normalized = requested.normalize();
		if (normalized.getParent() == null) throw new IllegalArgumentException("Do not use a drive root as the output directory");
		var output = normalized.getParent().toRealPath().resolve(normalized.getFileName());
		if (output.startsWith(scratch)) throw new IllegalArgumentException("Keep output outside the temporary working directory");
		Files.createDirectory(output);
		// Register the normal terrain composite table before narrowing the terrain choices to the synthetic ground.
		var standard = TestContexts.preset();
		GeneratorContext.makeUncached(standard, TestContexts.noise(standard), (int) SEED, 3, 0, 2, null).close();
		var preset = preset();
		// The bundle pins the world expression of one fixed stored form, so it is prepared by the retained legacy reference path
		// that made it, not by the editor's canonical path, whose identity and lattice follow the canonical rules instead.
		var service = FluvialPreparationService.legacyReference(new HydrologyArtifactStore(scratch.resolve("preview").toAbsolutePath().normalize(),
			ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE), 1);
		var result = service.prepare(new FluvialPreparationRequest(preset, syntheticNoises(preset), SEED, BlockPos.ZERO),
			() -> false, ignored -> {});
		assertEquals(1, result.islands().size());
		assertEquals(0, result.islands().getFirst().excludedNodes());
		var binding = service.exportBundle(output, result);
		String digest = importAndHash(output, scratch.resolve("world"), binding);
		Files.writeString(output.resolve(PIN), digest + '\n', StandardCharsets.US_ASCII);
		System.out.println("Stored world expression " + digest + ", manifest " + binding.manifestKey().fingerprint().value());
	}

	private static String importAndHash(Path pack, Path world, WorldFluvialBinding binding) throws Exception {
		raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap.bootstrap();
		Path originalBundle = pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
		if (!Files.isRegularFile(originalBundle.resolve(CanonicalLandmassFile.FILE_NAME))) {
			// The world intake gets a current canonical bundle built from the independently verified fixture payload.
			var reference = bundleStore(originalBundle);
			var manifest = readManifest(reference, binding);
			var preset = preset();
			var descriptor = CanonicalRepositoryFiles.resolve(preset, syntheticNoises(preset), SEED, BlockPos.ZERO);
			var adapted = CanonicalRepositoryFiles.rekeyHistorical(reference, manifest, FluvialRepository.Identity.of(preset, SEED),
				FluvialRepository.Identity.ofWorld(preset, SEED, StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION).inputFingerprint(), descriptor,
				world.resolveSibling(world.getFileName() + "-canonical-preview"), preset.fluvialErosion().quality.nodeBudget());
			Path canonicalPack = world.resolveSibling(world.getFileName() + "-canonical-pack");
			var request = new FluvialOverlayRequest(world, null, WorldFluvialBinding.DIMENSION_ID, SEED, preset, syntheticNoises(preset));
			var canonicalBinding = WorldFluvialBundleExporter.exportPreparedV4(canonicalPack, adapted.store(), adapted.manifest(),
				adapted.metadata(), FluvialTransportIdentities.active(request));
			for (var key : binding.artifactKeys()) {
				// A regenerated bundle is not committed yet; the files of a committed one must be unchanged.
				String historicalName = WorldFluvialBinding.BUNDLE_DIRECTORY + '/' + historicalArtifactName(key);
				if (StoredWorldExpressionTest.class.getResource(ROOT + historicalName) == null) continue;
				try (var input = resource(historicalName)) {
					assertArrayEquals(input.readAllBytes(), Files.readAllBytes(originalBundle.resolve(key.fileName())), "frozen transport input was changed");
				}
			}
			assertArrayEquals(binding.serialize(), Files.readAllBytes(originalBundle.resolve(WorldFluvialBinding.FILE_NAME)), "frozen binding was changed");
			return importAndHash(canonicalPack, world, canonicalBinding);
		}
		String dimension = WorldFluvialBinding.DIMENSION_ID;
		var worldStore = WorldFluvialRepositoryLoader.storeRoot(world, dimension);
		assertFalse(Files.exists(worldStore), "test must exercise first-start bundle import");
		Files.createDirectory(world);
		var origin = new PackLocationInfo("stored-world-expression", Component.literal("stored-world-expression"), PackSource.WORLD, Optional.empty());
		try (var resources = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(new PathPackResources(origin, pack)))) {
			var preset = preset();
			var request = new FluvialOverlayRequest(world, resources, dimension, SEED, preset, syntheticNoises(preset));
			var overlay = assertInstanceOf(RealisticFluvialOverlay.class, WorldFluvialRepositoryLoader.standard().load(request));
			try {
				var bundle = pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
				var imported = raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore.directory(worldStore);
				Path proof = worldStore.resolve("imported_bundle");
				assertArrayEquals(Files.readAllBytes(bundle.resolve(WorldFluvialBinding.FILE_NAME)),
					Files.readAllBytes(proof.resolve(WorldFluvialBinding.FILE_NAME)), "the original binding is sealed in the world");
				assertArrayEquals(Files.readAllBytes(bundle.resolve(binding.manifestKey().fileName())),
					Files.readAllBytes(proof.resolve(binding.manifestKey().fileName())), "the original manifest is sealed in the world");
				for (var key : binding.artifactKeys().subList(1, binding.artifactKeys().size())) {
					assertArrayEquals(Files.readAllBytes(bundle.resolve(key.fileName())), Files.readAllBytes(imported.resolve(key.fileName())));
				}
				return hashCells(overlay);
			} finally {
				closeTestOverlay(overlay);
			}
		}
	}

	private static String hashCells(RealisticFluvialOverlay overlay) throws NoSuchAlgorithmException {
		var digest = MessageDigest.getInstance("SHA-256");
		var buffer = ByteBuffer.allocate(24);
		var cell = new Cell();
		Object scratch = overlay.newScratch();
		int[] coverage = new int[4]; // owned, unowned, changed, wet
		for (int z = -1056; z <= 1056; z += 8) {
			for (int x = -1056; x <= 1056; x += 8) {
				hashCell(overlay, cell, scratch, digest, buffer, coverage, x, z);
			}
		}
		// Denser fixed grid down the middle of the valley so a narrow channel cannot fall between the coarse samples.
		for (int z = -768; z <= 928; z += 2) {
			for (int x = -24; x <= 24; x++) hashCell(overlay, cell, scratch, digest, buffer, coverage, x, z);
		}
		assertTrue(coverage[0] > 0, "must cover owned land");
		assertTrue(coverage[1] > 0, "must cover the unowned area outside the island");
		assertTrue(coverage[2] > 0, "must cover a composed height change");
		assertTrue(coverage[3] > 0, "must cover positive water levels in wetted channels or lakes");
		System.out.printf("Stored world samples: owned=%d unowned=%d changed=%d wet=%d%n", coverage[0], coverage[1], coverage[2], coverage[3]);
		return HexFormat.of().formatHex(digest.digest());
	}

	private static void hashCell(RealisticFluvialOverlay overlay, Cell cell, Object scratch, MessageDigest digest,
		ByteBuffer buffer, int[] coverage, int x, int z) {
		cell.reset();
		// A fixed base cell input isolates the expression under test from unrelated runtime terrain-populator changes.
		cell.height = ground(x, z);
		cell.terrain = TerrainType.FLATS;
		float worldX = x + 0.25F, worldZ = z + 0.25F;
		boolean owned = overlay.owns(worldX, worldZ);
		boolean legacySuppressed = false;
		if (owned) overlay.mark(cell, worldX, worldZ, scratch);
		else legacySuppressed = overlay.suppressesLegacyRivers(cell, worldX, worldZ);
		byte mark = cell.fluvialLandform;
		boolean changed = owned && overlay.compose(cell, worldX, worldZ, scratch);
		coverage[owned ? 0 : 1]++;
		if (changed) coverage[2]++;
		if (FluvialLandform.holdsWater(cell.fluvialLandform) && cell.fluvialWaterLevel > 0.0F) coverage[3]++;
		int flags = (owned ? 1 : 0) | (legacySuppressed ? 2 : 0) | (cell.erosionMask ? 4 : 0) | (changed ? 8 : 0);
		buffer.clear();
		buffer.putInt(x).putInt(z).putInt(Float.floatToRawIntBits(cell.height)).putInt(Float.floatToRawIntBits(cell.fluvialWaterLevel));
		buffer.putInt(cell.terrain.getId()).put(mark).put(cell.fluvialLandform).put((byte) flags);
		digest.update(buffer.array(), 0, buffer.position());
		if (samples != null) {
			try {
				samples.write(buffer.array(), 0, buffer.position());
			} catch (java.io.IOException failure) {
				throw new java.io.UncheckedIOException(failure);
			}
		}
	}

	/** Only needed while the world overlay has no close API; release() drops tiles but does not close Windows handles. */
	private static void closeTestOverlay(RealisticFluvialOverlay overlay) throws Exception {
		overlay.release();
		if ((Object) overlay instanceof AutoCloseable closable) {
			closable.close();
			return;
		}
		java.lang.reflect.Field raster;
		try {
			raster = RasterTileCache.class.getDeclaredField("raster");
		} catch (NoSuchFieldException noPersistentHandle) {
			return; // The file-handle-free cache exposes no persistent RasterContainer.
		}
		raster.setAccessible(true);
		for (var island : overlay.islands()) ((RasterContainer) raster.get(island.tiles())).close();
	}

	private static InputStream resource(String name) throws FileNotFoundException {
		return resource(ROOT, name);
	}

	private static InputStream resource(String root, String name) throws FileNotFoundException {
		var input = StoredWorldExpressionTest.class.getResourceAsStream(root + name);
		if (input == null) throw new FileNotFoundException(root + name + " (regeneration: -D" + UPDATE + "=<fresh output directory>)");
		return input;
	}

	static Preset preset() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		preset.fluvialErosion().maximumComputedIslands = 1;
		preset.world().continent.continentType = ContinentType.INFINITE;
		preset.world().properties.worldHeight = 256;
		preset.world().properties.seaLevel = 63;
		// The stored bytes were prepared for this preset before the RTF default gained a shore slope.
		TestContexts.legacyTerrain(preset, 0);
		var coast = preset.world().controlPoints;
		coast.deepOcean = -0.5F;
		coast.shallowOcean = -0.375F;
		coast.beach = -0.25F;
		coast.coast = -0.125F;
		coast.inland = -0.0625F;
		preset.island().enableArchipelago = false;
		var terrain = preset.terrain();
		terrain.general.globalHorizontalScale = 1.0F;
		terrain.general.globalVerticalScale = 0.0F;
		terrain.general.fancyMountains = false;
		for (var type : List.of(terrain.steppe, terrain.plains, terrain.hills, terrain.dales, terrain.badlands,
			terrain.torridonian, terrain.plateau, terrain.mountains, terrain.volcano)) {
			type.weight = 0.0F;
			type.baseScale = 1.0F;
			type.verticalScale = 0.0F;
		}
		terrain.plateau.weight = 1.0F;
		return preset;
	}

	private static HolderGetter<Noise> syntheticNoises(Preset preset) {
		var original = TestContexts.noise(preset);
		ResourceKey<Noise> ground = PresetTerrainTypeNoise.GROUND;
		var registry = new MappedRegistry<>(RTFRegistries.NOISE, Lifecycle.stable());
		var synthetic = registry.register(ground, new IslandGround(), RegistrationInfo.BUILT_IN);
		registry.freeze();
		return new HolderGetter<>() {
			@Override
			public Optional<Holder.Reference<Noise>> get(ResourceKey<Noise> key) {
				return ground.equals(key) ? Optional.of(synthetic) : original.get(key);
			}
			@Override
			public Optional<HolderSet.Named<Noise>> get(TagKey<Noise> tag) {
				return original.get(tag);
			}
		};
	}

	private static float ground(float x, float z) {
		float shore = RADIUS - Math.max(Math.abs(x), Math.abs(z));
		float height = shore <= 0.0F ? 48.0F : 62.0F + Math.min(shore * 0.22F, (RADIUS - z) * 0.085F + Math.abs(x) * 0.20F);
		return height / 256.0F;
	}

	public record IslandGround() implements Noise {
		public static final MapCodec<IslandGround> CODEC = MapCodec.unit(new IslandGround());
		@Override public float compute(float x, float z, int seed) { return ground(x, z); }
		@Override public float minValue() { return 0.0F; }
		@Override public float maxValue() { return 1.0F; }
		@Override public Noise mapAll(Visitor visitor) { return visitor.apply(this); }
		@Override public MapCodec<? extends Noise> codec() { return CODEC; }
	}
}
