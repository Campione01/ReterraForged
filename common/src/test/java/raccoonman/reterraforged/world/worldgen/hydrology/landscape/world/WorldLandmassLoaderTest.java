package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.CanonicalRepositoryFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealIslandFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RepositoryFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.ExplorationRules;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PreparedLandmass;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.WorldRecord;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CoarseLandBitmap;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CoarseMask;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.BindingMismatch;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.DeferredIsland;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.StopReason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * The editor bundle of the real island, imported as a sealed world and seeded entry. Failed first imports leave no store.
 * Failed reopens preserve the committed files. {@link WorldFluvialRepositoryLoaderTest} covers the retired fixed-set store.
 */
class WorldLandmassLoaderTest {
	@TempDir
	static Path temp;
	static RealIslandFixture fixture;
	static CanonicalFiles files;
	static HydrologyDomainDescriptor descriptor;
	static CanonicalRepositoryFiles.Geometry fixtureGeometry;
	static String domainId;
	static Map<String, CanonicalLandmassFile.Prepared> metadata;
	static FluvialTransportIdentity transport;
	static WorldFluvialBundleVerifier.VerifiedV4 bundleProof;
	static Path bundle;
	static int worlds;

	@BeforeAll
	static void setUp() throws IOException {
		FluvialTransportTestBootstrap.bootstrap();
		fixture = RealIslandFixture.get();
		fixtureGeometry = CanonicalRepositoryFiles.resolve(fixture);
		descriptor = fixtureGeometry.descriptor();
		domainId = descriptor.id().value();
		// The canonical transport changes, not the reader fixture's stored-form bytes.
		files = writeFiles(temp.resolve("preview"), fixture.result.stored, domainId, FluvialRepository.Identity.of(fixture.preset, RealIslandFixture.SEED));
		metadata = Map.of(domainId, new CanonicalLandmassFile.Prepared(descriptor, fixture.preset.fluvialErosion().quality.nodeBudget(),
			CanonicalRepositoryFiles.writeGeometry(files.store, fixtureGeometry)));
		Path pack = temp.resolve("pack");
		transport = transport(fixture.preset);
		WorldFluvialBinding binding = WorldFluvialBundleExporter.exportPreparedV4(pack, files.store, files.manifest, metadata, transport);
		bundle = pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
		bundleProof = WorldFluvialBundleVerifier.readV4(null, binding, name -> Files.newInputStream(bundle.resolve(name)),
			HydrologyArtifactCodecs.production(), LandmassStore.LIMITS);
	}

	@AfterAll
	static void releaseFixture() {
		fixture = null;
		files = null;
		descriptor = null;
		fixtureGeometry = null;
		metadata = null;
		bundleProof = null;
	}

	private static FluvialTransportIdentity transport(Preset preset) throws IOException {
		return FluvialTransportIdentities.active(new FluvialOverlayRequest(temp, null, WorldFluvialBinding.DIMENSION_ID, RealIslandFixture.SEED, preset));
	}

	private record CanonicalFiles(HydrologyArtifactStore store, FluvialRepository.Identity identity, StoredFormFiles.Written written,
		WorldFluvialManifest.V3 manifest) {
		Path raster() { return this.store.directory().resolve(this.written.raster().fileName()); }
	}

	private static CanonicalFiles writeFiles(Path root, StoredForm stored, String id, FluvialRepository.Identity identity) throws IOException {
		HydrologyArtifactStore store = new HydrologyArtifactStore(root, FluvialRepository.LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.NONE);
		StoredFormFiles.Written written = StoredFormFiles.write(store, RealIslandFixture.SEED, identity.inputFingerprint(), identity.settingsFingerprint(), id,
			identity.unitsPerNormalized(), ArtifactFingerprint.hashUtf8("real island fixture " + fixture.islandX + "," + fixture.islandZ), stored);
		var island = new WorldFluvialManifest.IslandEntryV3(0, id, written.raster().fingerprint(), written.vectors().fingerprint(), written.storedFormHash(),
			fixture.originX, fixture.originZ, fixture.width, fixture.height, fixture.spacing, fixture.box[0], fixture.box[1], fixture.box[2], fixture.box[3],
			true, fixture.riverContinents);
		var manifest = WorldFluvialManifest.V3.create(RealIslandFixture.SEED, identity.inputFingerprint(), identity.settingsFingerprint(),
			new WorldFluvialManifest.IslandEntryV3[] { island });
		store.write(manifest.key(), manifest, new WorldFluvialManifestSerializer.V3(manifest.key(), RealIslandFixture.SEED, identity.inputFingerprint(), identity.settingsFingerprint()));
		return new CanonicalFiles(store, identity, written, manifest);
	}

	record World(Path root, Path bundle, List<String> info, List<String> warn, List<String> opened) {
		Path store() {
			return WorldFluvialRepositoryLoader.storeRoot(this.root, WorldFluvialBinding.DIMENSION_ID);
		}

		Path layout() {
			return LandmassStore.directory(this.store());
		}

		Path proof() {
			return this.store().resolve("imported_bundle");
		}

		WorldFluvialRepositoryLoader loader(WorldFluvialRepositoryLoader.BundleSource source) {
			return new WorldFluvialRepositoryLoader(request -> source, 8, this.info::add, this.warn::add);
		}

		WorldFluvialRepositoryLoader loader() {
			WorldFluvialRepositoryLoader.BundleSource files = WorldFluvialRepositoryLoaderTest.directory(this.bundle);
			return this.loader(name -> {
				this.opened.add(name);
				return files.open(name);
			});
		}
	}

	static World world() throws IOException {
		return world(bundle);
	}

	private static World world(Path source) throws IOException {
		Path root = temp.resolve("world-" + worlds++);
		Path copy = root.resolveSibling(root.getFileName() + "-bundle");
		Files.createDirectories(root);
		Files.createDirectories(copy);
		try (var paths = Files.list(source)) {
			for (Path path : paths.toList()) {
				Files.copy(path, copy.resolve(path.getFileName()));
			}
		}
		return new World(root, copy, new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
	}

	static FluvialOverlayRequest request(World world, long seed, Preset preset) {
		return new FluvialOverlayRequest(world.root(), null, WorldFluvialBinding.DIMENSION_ID, seed, preset);
	}

	static FluvialOverlayRequest request(World world) {
		return request(world, RealIslandFixture.SEED, fixture.preset);
	}

	static Map<String, String> tree(Path root) throws IOException {
		return WorldFluvialRepositoryLoaderTest.tree(root);
	}

	static void assertNoStore(World world) throws IOException {
		Path hydrology = world.store().getParent();
		assertFalse(Files.exists(world.store()), "a failed import left a store");
		if (Files.exists(hydrology)) {
			try (var paths = Files.list(hydrology)) {
				List<Path> left = paths.toList();
				assertTrue(left.isEmpty(), "a failed import left " + left);
			}
		}
	}

	static FluvialOverlayUnavailableException fails(Reason reason, WorldFluvialRepositoryLoader loader, FluvialOverlayRequest request, String row) {
		FluvialOverlayUnavailableException failure = assertThrows(FluvialOverlayUnavailableException.class, () -> loader.load(request), row);
		assertEquals(reason, failure.reason(), row + ": " + failure.getMessage());
		FluvialOverlayUnavailableException verifying = assertThrows(FluvialOverlayUnavailableException.class, () -> loader.verify(request), row + " (verify)");
		assertEquals(reason, verifying.reason(), row + " (verify): " + verifying.getMessage());
		System.out.println("[landmass loader] " + row + " -> " + failure.getMessage());
		return failure;
	}

	static void assertWorks(FluvialOverlay overlay) {
		Cell expected = new Cell(), actual = new Cell();
		int compared = 0;
		for (int z = fixture.box[1]; z <= fixture.box[3]; z += 37) {
			for (int x = fixture.box[0]; x <= fixture.box[2]; x += 37) {
				assertEquals(fixture.overlay.owns(x, z), overlay.owns(x, z));
				fixture.heightmap.applyTerrain(expected.reset(), x, z);
				fixture.heightmap.applyTerrain(actual.reset(), x, z);
				fixture.overlay.compose(expected, x, z);
				overlay.compose(actual, x, z);
				assertEquals(Float.floatToRawIntBits(expected.height), Float.floatToRawIntBits(actual.height), "height at " + x + "," + z);
				assertEquals(expected.fluvialLandform, actual.fluvialLandform);
				assertEquals(Float.floatToRawIntBits(expected.fluvialWaterLevel), Float.floatToRawIntBits(actual.fluvialWaterLevel));
				compared++;
			}
		}
		assertTrue(compared > 100);
	}

	// A byte in the middle of the first present tile's blob, as a file position.
	static long tilePosition() throws IOException {
		try (RasterContainer container = RasterContainer.open(files.raster(), files.written.raster(), HydrologyArtifactCodecs.production(), FluvialRepository.LIMITS)) {
			for (int tz = 0; tz < container.header().tilesZ(); tz++) {
				for (int tx = 0; tx < container.header().tilesX(); tx++) {
					RasterContainer.TileMetadata entry = container.tileMetadata(tx, tz);
					if (entry.present()) {
						return ArtifactStreams.HEADER_BYTES + entry.offset() + entry.length() / 2;
					}
				}
			}
		}
		throw new AssertionError("no tile");
	}

	static LandmassStore open(World world, Consumer<String> warn) throws FluvialOverlayUnavailableException {
		return LandmassStore.openSealed(world.store(), files.identity(), descriptor.presetFingerprint(), transport, warn);
	}

	@Test
	void canonicalWorldFactoryDoesNotSilentlyReplaceLegacyEditorSeededTerrain() throws Exception {
		World world = world();
		var oldIdentity = new FluvialRepository.Identity(RealIslandFixture.SEED, files.identity.inputFingerprint(),
			FluvialInputFingerprint.settings(fixture.preset.fluvialErosion()), files.identity.unitsPerNormalized(), files.identity.seaLevel());
		CanonicalFiles legacy = writeFiles(temp.resolve("legacy-preview"), fixture.result.stored, RepositoryFiles.DOMAIN, oldIdentity);
		LandmassStore.Creation creation = LandmassStore.create(world.store(), oldIdentity, fixture.preset.fluvialErosion().quality.nodeBudget());
		Files.copy(legacy.raster(), creation.directory().resolve(legacy.written.raster().fileName()));
		Files.copy(legacy.store.directory().resolve(legacy.written.vectors().fileName()), creation.directory().resolve(legacy.written.vectors().fileName()));
		creation.seed(legacy.manifest.island(0), fixture.preset.fluvialErosion().quality.nodeBudget(), null);
		creation.finish();
		LandmassStore store = LandmassStore.open(world.store(), oldIdentity, ignored -> {});
		Map<String, String> before = tree(world.store());
		var actualRequest = new FluvialOverlayRequest(world.root(), null, WorldFluvialBinding.DIMENSION_ID, RealIslandFixture.SEED,
			fixture.preset, raccoonman.reterraforged.world.worldgen.TestContexts.noise(fixture.preset));
		FluvialOverlayUnavailableException refused = assertThrows(FluvialOverlayUnavailableException.class,
			() -> ExploredLandscape.open(store, actualRequest, 4, ignored -> {}, ignored -> {}));
		assertEquals(Reason.UNSUPPORTED_VERSION, refused.reason());
		assertEquals(VersionDirection.OLDER, refused.versionDirection());
		fails(Reason.CORRUPT, world.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE), request(world), "unsealed seeded world");
		assertEquals(before, tree(world.store()));
	}

	@Test
	void firstStartImportsAWorldRecordAndASeededEntryAndLaterStartsReadOnlyTheWorldStore() throws Exception {
		World world = world();
		FluvialOverlay overlay = world.loader().load(request(world));
		assertWorks(overlay);
		String raster = files.written.raster().fileName(), vectors = files.written.vectors().fileName(), entry = LandmassEntry.fileName(domainId);
		String geometry = fixtureGeometry.ownership().key().fileName();
		String manifest = bundleProof.manifest().key().fileName();
		String canonical = CanonicalLandmassFile.FILE_NAME, binding = WorldFluvialBinding.FILE_NAME;
		// Proof and manifest admission precede geometry and the raster pair.
		assertEquals(List.of(binding, manifest, canonical, geometry, raster, vectors, manifest, canonical), world.opened());
		Map<String, String> store = tree(world.store());
		String layout = world.layout().getFileName() + java.io.File.separator;
		String proof = world.proof().getFileName() + java.io.File.separator;
		Set<String> direct = new HashSet<>(store.keySet());
		assertTrue(direct.removeIf(name -> name.startsWith(layout + GeodesicOwnershipStore.INDEX_DIRECTORY + java.io.File.separator)),
			"the ownership index is committed");
		assertEquals(Set.of(layout + WorldRecord.FILE_NAME, layout + LandmassWorldSettings.FILE_NAME, layout + entry, layout + raster, layout + vectors,
			layout + geometry, proof + binding, proof + manifest, proof + canonical), direct);
		for (String name : List.of(raster, vectors, geometry)) {
			assertArrayEquals(Files.readAllBytes(world.bundle().resolve(name)), Files.readAllBytes(world.layout().resolve(name)), name);
		}
		for (String name : List.of(binding, manifest, canonical)) {
			assertArrayEquals(Files.readAllBytes(world.bundle().resolve(name)), Files.readAllBytes(world.proof().resolve(name)), name);
		}
		Path receipt = WorldInitializationReceipt.path(world.store());
		byte[] initialized = Files.readAllBytes(receipt);
		LandmassStore opened = open(world, message -> {
		});
		FluvialRepository.Identity identity = FluvialRepository.Identity.of(fixture.preset, RealIslandFixture.SEED);
		WorldRecord record = opened.world();
		assertEquals(RealIslandFixture.SEED, record.seed());
		assertEquals(WorldFluvialBinding.DIMENSION_ID, record.dimension());
		assertEquals(identity.inputFingerprint(), record.inputFingerprint());
		assertEquals(identity.settingsFingerprint(), record.settingsFingerprint());
		assertEquals(WorldRecord.Policy.FOLLOWS_EXPLORATION, record.policy());
		assertEquals(new WorldRecord.Seal(transport, ArtifactFingerprint.hash(Files.readAllBytes(world.proof().resolve(binding)))), record.seal());
		WorldInitializationReceipt.require(world.store(), record);
		assertEquals(ExplorationRules.CURRENT, record.rules());
		assertEquals(7, record.canonicalWorldRuleVersion());
		assertEquals(fixture.preset.fluvialErosion().quality.nodeBudget(), record.initialNodeBudget(), "the world record notes the preset's quality at creation");
		assertTrue(opened.settings().followsPreset(), "a new world's exploration follows the preset's quality");
		assertEquals(LandmassWorldSettings.defaults(), opened.settings());
		LandmassEntry seeded = opened.seeded().get(0);
		assertEquals(List.of(new WorldRecord.Seeded(domainId, seeded.hash())), record.seeded());
		WorldFluvialManifest.IslandEntryV3 island = files.manifest.island(0);
		assertEquals(LandmassEntry.Origin.SEEDED, seeded.origin());
		assertEquals(0, seeded.seededOrdinal());
		assertEquals(fixture.preset.fluvialErosion().quality.nodeBudget(), seeded.nodeBudget(), "a seeded entry records the editor quality's budget");
		assertEquals(CoarseLand.of(descriptor.coarseSpacing(), descriptor.coarseLandMask()), seeded.coarseLand());
		assertArrayEquals(new DomainArtifactSerializer().serialize(descriptor), new DomainArtifactSerializer().serialize(seeded.descriptor()));
		assertEquals(island.rasterKey(), seeded.storedForm().raster());
		assertEquals(island.vectorsKey(), seeded.storedForm().vectors());
		assertEquals(island.storedFormHash(), seeded.storedForm().storedFormHash());
		assertEquals(5, seeded.storedForm().storedFormVersion());
		assertEquals(new LandmassEntry.Lattice(island.originX(), island.originZ(), island.width(), island.height(), island.spacing()), seeded.lattice());
		assertEquals(new LandmassEntry.OwnedBox(island.ownedMinX(), island.ownedMinZ(), island.ownedMaxX(), island.ownedMaxZ()), seeded.ownedBox());
		assertEquals(island.enclosed(), seeded.enclosed());
		assertArrayEquals(island.riverContinents(), seeded.riverContinents());
		assertTrue(world.info().getFirst().contains("Opened sealed REALISTIC hydrology"), world.info().toString());
		System.out.println("[landmass loader] first import -> " + world.info().get(0) + "; files " + store.keySet());
		// Restart with the bundle gone from the datapack.
		FluvialOverlay again = world.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE).load(request(world));
		assertWorks(again);
		world.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE).verify(request(world));
		assertEquals(store, tree(world.store()), "a restart changed the store");
		assertArrayEquals(initialized, Files.readAllBytes(receipt), "a restart changed the independent receipt");
		assertTrue(world.info().get(1).contains("Opened sealed REALISTIC hydrology"), world.info().toString());
		assertTrue(world.warn().isEmpty(), world.warn().toString());
		System.out.println("[landmass loader] restart without the bundle -> " + world.info().get(1));
	}

	@Test
	void reportsRealImportProgressWithoutReportingAnotherImportOnReopen() throws Exception {
		World world = world(bundle);
		var updates = new ArrayList<String>();
		WorldFluvialRepositoryLoader.ImportProgress progress = (stage, done, total) -> {
			assertFalse(Files.exists(world.store()), "only private staging exists before installation");
			updates.add(stage + " " + done + "/" + total);
		};
		world.loader().verify(request(world), progress);
		assertEquals(List.of("COPYING 0/3", "COPYING 1/3", "COPYING 2/3", "COPYING 3/3",
			"VERIFYING 0/2", "VERIFYING 1/2", "VERIFYING 2/2", "INSTALLING 0/0"), updates);
		WorldInitializationReceipt.require(world.store(), open(world, message -> {}).world());
		updates.clear();
		world.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE).verify(request(world), progress);
		assertTrue(updates.isEmpty());
	}

	@Test
	void dispatchReceiptPreservesCorePinsAndReopensWithoutItsDatapack() throws Exception {
		var quality = fixture.preset.fluvialErosion().quality;
		var receipt = new FluvialPreparationDispatch(3, 1, 0, StopReason.DEFERRED_TO_EXPLORATION, List.of(
			dispatchIsland(4096, 0, LandmassKind.COARSE, quality), dispatchIsland(-8192, 16, LandmassKind.FINE_ONLY, quality)));
		Path pack = temp.resolve("pack-with-dispatch");
		var binding = WorldFluvialBundleExporter.exportPreparedV4(pack, files.store, files.manifest, metadata, transport, receipt);
		Path candidate = pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
		var core = new LinkedHashMap<>(tree(candidate));
		String sidecar = PreparationDispatchFile.FILE_NAME;
		byte[] encoded = Files.readAllBytes(candidate.resolve(sidecar));
		assertEquals(ArtifactFingerprint.hash(encoded).value(), core.remove(sidecar));
		assertEquals(tree(bundle), core, "every core bundle file keeps its previous bytes");
		requireBundleZip(candidate);
		var expected = PreparationDispatchFile.identity(binding, bundleProof.manifest(), metadata);
		var foreign = new PreparationDispatchFile.Identity(ArtifactFingerprint.hashUtf8("foreign binding"), expected.seed(),
			expected.domain(), expected.policy(), expected.readyIds(), expected.primaryBudget());
		assertThrows(IOException.class, () -> PreparationDispatchFile.read(new ByteArrayInputStream(encoded), foreign));
		assertThrows(IOException.class, () -> PreparationDispatchFile.read(
			new ByteArrayInputStream(new byte[PreparationDispatchFile.MAXIMUM_BYTES + 1]), expected));
		var outside = new FluvialPreparationDispatch(2, 1, 0, StopReason.DEFERRED_TO_EXPLORATION, List.of(
			dispatchIsland(Integer.MIN_VALUE, 0, LandmassKind.COARSE, quality)));
		assertThrows(IOException.class, () -> PreparationDispatchFile.encode(outside, expected));

		World world = world(candidate);
		world.loader(namedBundle(world.bundle())).verify(request(world));
		assertArrayEquals(encoded, Files.readAllBytes(world.proof().resolve(sidecar)));
		var opened = open(world, message -> {});
		assertEquals(ArtifactFingerprint.hash(binding.serialize()), opened.world().seal().bindingDigest());
		assertEquals(List.of(domainId), opened.seeded().stream().map(LandmassEntry::domainId).toList());
		assertEquals(receipt, WorldFluvialRepositoryLoader.readPreparationDispatch(opened).orElseThrow());
		world.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE).verify(request(world));
		assertEquals(receipt, WorldFluvialRepositoryLoader.readPreparationDispatch(open(world, message -> {})).orElseThrow());

		World damaged = world(candidate);
		WorldFluvialRepositoryLoaderTest.flip(damaged.bundle().resolve(sidecar), 8L);
		fails(Reason.CORRUPT, damaged.loader(namedBundle(damaged.bundle())), request(damaged), "dispatch checksum");
		assertNoStore(damaged);

		WorldFluvialRepositoryLoaderTest.flip(world.proof().resolve(sidecar), 8L);
		fails(Reason.CORRUPT, world.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE), request(world), "committed dispatch checksum");
	}

	private static DeferredIsland dispatchIsland(int x, int z, LandmassKind kind, FluvialQuality quality) {
		String id = HydrologyDomainId.create(RealIslandFixture.SEED, descriptor.presetFingerprint(), x, z, kind.identityVersion()).value();
		return new DeferredIsland(id, x, z, quality);
	}

	private static WorldFluvialRepositoryLoader.BundleSource namedBundle(Path bundle) {
		return new WorldFluvialRepositoryLoader.BundleSource() {
			@Override
			public InputStream open(String name) throws IOException {
				return Files.newInputStream(bundle.resolve(name));
			}

			@Override
			public Set<String> names() throws IOException {
				try (var paths = Files.list(bundle)) {
					return paths.map(path -> path.getFileName().toString()).collect(java.util.stream.Collectors.toSet());
				}
			}
		};
	}

	@Test
	void canonicalMetadataSeedsTheWholeIdentityAndDamagedMetadataLeavesNoStore() throws Exception {
		CoarseLand land = CoarseLand.of(descriptor.coarseSpacing(), descriptor.coarseLandMask());
		assertThrows(IOException.class, () ->
			WorldFluvialBundleExporter.exportPreparedV4(temp.resolve("pack-without-identity"), files.store, files.manifest, Map.of(), transport));

		World world = world();
		requireBundleZip(world.bundle());
		assertWorks(world.loader().load(request(world)));
		LandmassEntry seeded = open(world, message -> {
		}).seeded().get(0);
		assertEquals(land, seeded.coarseLand(), "the seeded entry records the actual identity sampling grid");
		assertArrayEquals(new DomainArtifactSerializer().serialize(descriptor), new DomainArtifactSerializer().serialize(seeded.descriptor()));
		Path name = Path.of(CanonicalLandmassFile.FILE_NAME);
		assertFalse(Files.exists(world.layout().resolve(name)), "layout entries carry their own descriptor");
		assertArrayEquals(Files.readAllBytes(world.bundle().resolve(name)), Files.readAllBytes(world.proof().resolve(name)));
		assertWorks(world.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE).load(request(world)));

		var another = new FluvialTransportIdentity(transport.seed(), transport.dimension(), transport.preset(), transport.terrain(),
			ArtifactFingerprint.hashUtf8("another shaping identity"), transport.noiseRegistry(), transport.unitsPerNormalized(), transport.seaLevel(),
			transport.policy());
		var otherMetadata = new ByteArrayOutputStream();
		CanonicalLandmassFile.writeV4(otherMetadata, another, bundleProof.manifest().islands(), metadata, bundleProof.canonical().geometry());
		Map<String, byte[]> damaged = new LinkedHashMap<>();
		byte[] sound = Files.readAllBytes(world.bundle().resolve(name));
		byte[] flipped = sound.clone();
		flipped[sound.length / 2] ^= 1;
		damaged.put("one flipped byte in canonical metadata", flipped);
		damaged.put("canonical metadata truncated", Arrays.copyOf(sound, sound.length - 1));
		damaged.put("canonical metadata of another transport", otherMetadata.toByteArray());
		for (var row : damaged.entrySet()) {
			World broken = world();
			Path bundleCopy = broken.bundle();
			Files.write(bundleCopy.resolve(CanonicalLandmassFile.FILE_NAME), row.getValue());
			fails(Reason.CORRUPT, broken.loader(), request(broken), "first start, " + row.getKey());
			assertNoStore(broken);
		}
	}

	@Test
	void aFormatOneCanonicalMetadataFileIsTypedOlderBeforeGeometryImport() throws Exception {
		World world = world();
		Path path = world.bundle().resolve(CanonicalLandmassFile.FILE_NAME);
		byte[] current = CanonicalLandmassFile.serialize(files.manifest, metadata);
		int references = metadata.get(domainId).geometryKeys().size();
		byte[] legacy = Arrays.copyOf(current, current.length - Integer.BYTES - references * (Integer.BYTES + ArtifactFingerprint.BYTE_LENGTH));
		ByteBuffer.wrap(legacy).putInt(Integer.BYTES, 1);
		int body = legacy.length - ArtifactFingerprint.BYTE_LENGTH;
		System.arraycopy(ArtifactFingerprint.hash(Arrays.copyOf(legacy, body)).bytes(), 0, legacy, body, ArtifactFingerprint.BYTE_LENGTH);
		Files.write(path, legacy);
		var failure = fails(Reason.UNSUPPORTED_VERSION, world.loader(), request(world), "Decision 11: canonical metadata format 1");
		assertEquals(VersionDirection.OLDER, failure.versionDirection());
		assertTrue(failure.getMessage().contains("format: unsupported version 1"), failure.getMessage());
		assertOnlyMetadataWasRead(world);
		assertNoStore(world);
	}

	@Test
	void decisionElevenMetadataTwoIsTypedOlderBeforeAnyBakedResultOrGeometryIsImported() throws Exception {
		World world = world();
		Path path = world.bundle().resolve(CanonicalLandmassFile.FILE_NAME);
		byte[] old = CanonicalLandmassFile.serialize(files.manifest, metadata);
		assertEquals(CanonicalLandmassFile.VERSION, ByteBuffer.wrap(old).getInt(Integer.BYTES));
		assertFalse(metadata.get(domainId).geometryKeys().isEmpty());
		assertEquals(6, descriptor.algorithmVersion());
		// D12 changes only the metadata version; the D11 descriptor and geometry-reference wire is identical.
		ByteBuffer.wrap(old).putInt(Integer.BYTES, 2);
		int body = old.length - ArtifactFingerprint.BYTE_LENGTH;
		System.arraycopy(ArtifactFingerprint.hash(Arrays.copyOf(old, body)).bytes(), 0, old, body, ArtifactFingerprint.BYTE_LENGTH);
		Files.write(path, old);
		Map<String, String> before = tree(world.bundle());
		var failure = fails(Reason.UNSUPPORTED_VERSION, world.loader(), request(world), "Decision 12: D11 canonical metadata format 2");
		assertEquals(VersionDirection.OLDER, failure.versionDirection());
		assertTrue(failure.getMessage().contains("format: unsupported version 2"), failure::getMessage);
		assertOnlyMetadataWasRead(world);
		assertNoStore(world);
		assertEquals(before, tree(world.bundle()));
	}

	private static void assertOnlyMetadataWasRead(World world) {
		String binding = WorldFluvialBinding.FILE_NAME, manifest = bundleProof.manifest().key().fileName(), canonical = CanonicalLandmassFile.FILE_NAME;
		assertEquals(List.of(binding, manifest, canonical, binding, manifest, canonical), world.opened(),
			"unsupported metadata must be refused before the island and geometry artifacts are opened");
	}

	@Test
	void anUnreferencedOrMissingGeometryFileIsNotAValidCanonicalZip() throws Exception {
		World world = world();
		Path geometry = world.bundle().resolve(fixtureGeometry.ownership().key().fileName());
		Path extra = world.bundle().resolve(ArtifactFingerprint.hashUtf8("unreferenced geometry") + ".domain.rtfh");
		Files.copy(geometry, extra);
		assertThrows(IOException.class, () -> requireBundleZip(world.bundle()));
		Files.delete(extra);
		Files.delete(geometry);
		assertThrows(IOException.class, () -> requireBundleZip(world.bundle()));
	}

	@Test
	void aValidGeometryForAnUnrelatedLandmassCannotBeImportedOrPackaged() throws Exception {
		World world = world();
		TerrainSurfaceSampler single = (x, z, sample) -> {
			float height = x == 0 && z == 0 ? 1 : 0;
			sample.set(height, height, 0.5F, 0.5F, 0, 0);
		};
		var scope = new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(RealIslandFixture.SEED,
			descriptor.presetFingerprint(), 0, 0, single));
		var unrelated = scope.resolveContaining(0, 0).orElseThrow();
		assertFalse(unrelated.id().equals(descriptor.id()));
		var geometry = new CanonicalRepositoryFiles.Geometry(unrelated, scope.ownershipForDescriptor(unrelated));
		var source = new HydrologyArtifactStore(temp.resolve("unrelated-geometry"), FluvialRepository.LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.NONE);
		var keys = CanonicalRepositoryFiles.writeGeometry(source, geometry);
		String unrelatedFile = keys.getFirst().fileName();
		Files.copy(source.directory().resolve(unrelatedFile), world.bundle().resolve(unrelatedFile));
		String realGeometry = fixtureGeometry.ownership().key().fileName();
		Files.move(world.bundle().resolve(realGeometry), world.root().resolve(realGeometry));
		var prepared = metadata.get(domainId);
		var manifest = bundleProof.manifest();
		ArtifactFingerprint metadataHash;
		try (var output = Files.newOutputStream(world.bundle().resolve(CanonicalLandmassFile.FILE_NAME))) {
			metadataHash = CanonicalLandmassFile.writeV4(output, transport, manifest.islands(),
				Map.of(domainId, new CanonicalLandmassFile.Prepared(prepared.descriptor(), prepared.nodeBudget(), keys)),
				Map.of(keys.getFirst(), WorldFluvialBundleExporter.proof(source, keys.getFirst())));
		}
		replaceManifest(world, new WorldFluvialManifestV4(transport, WorldFluvialManifestV4.Source.EDITOR, 1, metadataHash, manifest.islands()));
		var zipFailure = assertThrows(IOException.class, () -> requireBundleZip(world.bundle()));
		assertTrue(zipFailure.getMessage().contains("does not own land"), zipFailure::getMessage);
		var loadFailure = fails(Reason.CORRUPT, world.loader(), request(world), "valid geometry of an unrelated landmass");
		assertTrue(loadFailure.getMessage().contains("does not own land"), loadFailure::getMessage);
		assertNoStore(world);
	}

	/** Gives a malformed test bundle a consistent binding and manifest so intake reaches its semantic checks. */
	private static void replaceManifest(World world, WorldFluvialManifestV4 manifest) throws IOException {
		String previous = bundleProof.manifest().key().fileName();
		Files.move(world.bundle().resolve(previous), world.root().resolve(previous));
		var store = HydrologyArtifactStore.at(world.bundle(), LandmassStore.LIMITS, HydrologyArtifactCodecs.production(),
			CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.PREVIEW);
		store.write(manifest.key(), manifest, WorldFluvialManifestV4.serializer(manifest.key()));
		Files.write(world.bundle().resolve(WorldFluvialBinding.FILE_NAME), WorldFluvialBinding.from(manifest).serialize());
	}

	private static void requireBundleZip(Path bundle) throws IOException {
		Path zip = Files.createTempFile(temp, "pack-canonical-", ".zip");
		try (var output = new java.util.zip.ZipOutputStream(Files.newOutputStream(zip)); var paths = Files.list(bundle)) {
			for (Path file : paths.toList()) {
				output.putNextEntry(new java.util.zip.ZipEntry(WorldFluvialBinding.BUNDLE_DIRECTORY + "/" + file.getFileName()));
				Files.copy(file, output);
				output.closeEntry();
			}
		}
		WorldFluvialBundleVerifier.requireZip(zip, RealIslandFixture.SEED, WorldFluvialBinding.DIMENSION_ID, files.identity.inputFingerprint(),
			files.identity.settingsFingerprint());
	}

	@Test
	void aLegacyCoarseOnlyBundleIsOlderEvenWhenItsSettingsFingerprintDiffers() throws Exception {
		var oldIdentity = new FluvialRepository.Identity(RealIslandFixture.SEED, files.identity.inputFingerprint(),
			FluvialInputFingerprint.settings(fixture.preset.fluvialErosion()), files.identity.unitsPerNormalized(), files.identity.seaLevel());
		CanonicalFiles old = writeFiles(temp.resolve("legacy-coarse-preview"), fixture.result.stored, RepositoryFiles.DOMAIN, oldIdentity);
		Path pack = temp.resolve("legacy-coarse-pack");
		WorldFluvialBundleExporter.export(pack, old.store, old.manifest, Map.of(RepositoryFiles.DOMAIN, CoarseLand.of(256, new long[] { 0L })));
		World world = world(pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY));
		assertEquals(VersionDirection.OLDER, fails(Reason.UNSUPPORTED_VERSION, world.loader(), request(world), "Decision 9: legacy coarse-only bundle").versionDirection());
		assertNoStore(world);
	}

	@Test
	void aPreparedDetailedBudgetIsNotReplacedByTheBalancedWorldDefault() throws Exception {
		Preset balanced = fixture.preset.copy();
		balanced.fluvialErosion().quality = FluvialQuality.BALANCED;
		var balancedTransport = transport(balanced);
		Path pack = temp.resolve("detailed-canonical-pack");
		WorldFluvialBundleExporter.exportPreparedV4(pack, files.store, files.manifest,
			Map.of(domainId, new CanonicalLandmassFile.Prepared(descriptor, FluvialQuality.DETAILED.nodeBudget(), metadata.get(domainId).geometryKeys())),
			balancedTransport);
		World world = world(pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY));
		assertWorks(world.loader().load(request(world, RealIslandFixture.SEED, balanced)));
		LandmassStore store = LandmassStore.openSealed(world.store(), FluvialRepository.Identity.of(balanced, RealIslandFixture.SEED),
			IslandDomainFingerprint.from(balanced), balancedTransport, ignored -> {});
		assertEquals(files.identity.settingsFingerprint(), store.world().settingsFingerprint());
		assertEquals(FluvialQuality.BALANCED.nodeBudget(), store.world().initialNodeBudget());
		assertEquals(FluvialQuality.DETAILED.nodeBudget(), store.seeded().getFirst().nodeBudget());
		assertEquals(LandmassStore.State.COMMITTED, store.lookup(domainId).state());
		assertEquals(files.written.storedFormHash(), store.seeded().getFirst().storedForm().storedFormHash());
		Map<String, String> before = tree(world.store());
		assertWorks(world.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE).load(request(world, RealIslandFixture.SEED, balanced)));
		assertEquals(before, tree(world.store()));
	}

	@Test
	void fineOnlyFourTransportIsAdoptedByRuleSixWithItsDetailedBudgetAndNoComputation() throws Exception {
		// A genuine fine-only certificate over synthetic land wraps the unchanged reader payload.
		int fineSpacing = 16, x0 = fixture.originX, z0 = fixture.originZ;
		TerrainSurfaceSampler terrain = (x, z, sample) -> {
			boolean land = x >= x0 && x < x0 + 40 * fineSpacing && z >= z0 && z < z0 + 40 * fineSpacing && (x % 256 != 0 || z % 256 != 0);
			sample.set(land ? 1 : 0, land ? 1 : 0, 0.5F, 0.5F, 0, 0);
		};
		var scope = new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(RealIslandFixture.SEED,
			descriptor.presetFingerprint(), x0, z0, terrain));
		var fine = scope.resolveContaining(x0, z0).orElseThrow();
		var geometry = new CanonicalRepositoryFiles.Geometry(fine, scope.ownershipForDescriptor(fine));
		long[] mask = fine.coarseLandMask();
		assertEquals(LandmassKind.FINE_ONLY, fine.canonicalKind().orElseThrow());
		assertFalse(fine.id().equals(descriptor.id()), "fine-only identity must not be aliased to coarse identity");
		String id = fine.id().value();
		CanonicalFiles fineFiles = writeFiles(temp.resolve("fine-four-preview"), fixture.result.stored, id, files.identity);
		Preset balanced = fixture.preset.copy();
		balanced.fluvialErosion().quality = FluvialQuality.BALANCED;
		var balancedTransport = transport(balanced);
		Path pack = temp.resolve("fine-four-pack");
		WorldFluvialBundleExporter.exportPreparedV4(pack, fineFiles.store, fineFiles.manifest,
			Map.of(id, new CanonicalLandmassFile.Prepared(fine, FluvialQuality.DETAILED.nodeBudget(), CanonicalRepositoryFiles.writeGeometry(fineFiles.store, geometry))),
			balancedTransport);
		World world = world(pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY));
		assertWorks(world.loader().load(request(world, RealIslandFixture.SEED, balanced)));
		var store = LandmassStore.openSealed(world.store(), FluvialRepository.Identity.of(balanced, RealIslandFixture.SEED),
			IslandDomainFingerprint.from(balanced), balancedTransport, ignored -> {});
		assertEquals(7, store.world().canonicalWorldRuleVersion());
		assertEquals(FluvialQuality.BALANCED.nodeBudget(), store.world().initialNodeBudget());
		var entry = store.lookup(id).entry();
		assertEquals(4, entry.descriptor().algorithmVersion());
		assertEquals(FluvialQuality.DETAILED.nodeBudget(), entry.nodeBudget());
		assertEquals(LandmassStore.State.COMMITTED, store.lookup(id).state());
		CoarseMask fineMask = CoarseMask.of(fineSpacing, mask);
		var plan = new LandmassSource.Plan(id, CoarseMask.pack(fine.canonicalAnchorX() / fineSpacing, fine.canonicalAnchorZ() / fineSpacing), fineMask, null, fine);
		AtomicInteger computes = new AtomicInteger();
		LandmassSource source = new LandmassSource() {
			@Override public boolean supportsCellDiscovery() { return true; }
			@Override public List<Plan> locate(int x, int z) { return List.of(plan); }
			@Override public CellDiscovery discoverCell(int x, int z, int reach) { return new CellDiscovery(List.of(plan), null); }
			@Override public Outcome compute(Plan ignored, Work work) { computes.incrementAndGet(); throw new AssertionError("seeded fine-only identity was recomputed"); }
		};
		Map<String, String> before = tree(world.store());
		try (var session = new ExploredLandscape(store, source, new CoarseLandBitmap((x, z) -> false), files.identity.unitsPerNormalized(),
			FluvialQuality.BALANCED, 4, ignored -> {}, ignored -> {})) {
			int owned = -1;
			for (int n = 0; n < fixture.land.length; n++) {
				if (fixture.land[n] != 0 && fixture.overlay.owns(fixture.originX + n % fixture.width * fixture.spacing,
					fixture.originZ + n / fixture.width * fixture.spacing)) { owned = n; break; }
			}
			assertTrue(owned >= 0);
			assertTrue(session.overlay().owns(fixture.originX + owned % fixture.width * fixture.spacing, fixture.originZ + owned / fixture.width * fixture.spacing));
			assertEquals(0, computes.get());
			assertEquals(0, session.overlay().stats().maxComputing());
			assertTrue(session.overlay().landmasses().getFirst().kept().recalled());
			assertEquals(FluvialQuality.DETAILED.nodeBudget(), session.overlay().landmasses().getFirst().kept().nodeBudget());
			assertTrue(session.store().explored().isEmpty());
		}
		assertEquals(before, tree(world.store()));
	}

	@Test
	void theCheckBeforeLoadImportsAndKeepsNothingOpen() throws Exception {
		World world = world();
		world.loader().verify(request(world));
		Map<String, String> store = tree(world.store());
		Path layout = world.layout().getFileName(), proof = world.proof().getFileName();
		assertEquals(6L, store.keySet().stream().map(Path::of).filter(file -> file.startsWith(layout) && file.getNameCount() == 2).count());
		assertEquals(3L, store.keySet().stream().map(Path::of).filter(file -> file.startsWith(proof)).count());
		assertTrue(store.size() > 9, "preflight committed the derived ownership index as well as the geometry and proof");
		Path receipt = WorldInitializationReceipt.path(world.store());
		byte[] initialized = Files.readAllBytes(receipt);
		// Nothing holds the files: the folder can be moved away and back (Windows refuses that while a handle is open).
		Path moved = world.store().resolveSibling("moved-" + worlds);
		Files.move(world.store(), moved, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
		Files.move(moved, world.store(), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
		assertWorks(world.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE).load(request(world)));
		assertEquals(store, tree(world.store()));
		assertArrayEquals(initialized, Files.readAllBytes(receipt));
	}

	@Test
	void aSeedThatDiffersOnlyInTheHigh32BitsIsAnotherWorld() throws Exception {
		long other = RealIslandFixture.SEED ^ (1L << 40);
		World fresh = world();
		FluvialOverlayUnavailableException first = fails(Reason.BOUND_ELSEWHERE, fresh.loader(), request(fresh, other, fixture.preset), "first start, seed differs in the high bits");
		assertEquals(new BindingMismatch.Seed(RealIslandFixture.SEED, other), first.bindingMismatch());
		assertNoStore(fresh);
		assertEquals(List.of(WorldFluvialBinding.FILE_NAME, WorldFluvialBinding.FILE_NAME), fresh.opened(), "a foreign bundle was read beyond its binding");
		World existing = world();
		existing.loader().load(request(existing));
		Map<String, String> before = tree(existing.store());
		FluvialOverlayUnavailableException later = fails(Reason.BOUND_ELSEWHERE, existing.loader(), request(existing, other, fixture.preset), "later start, seed differs in the high bits");
		assertEquals(new BindingMismatch.Seed(RealIslandFixture.SEED, other), later.bindingMismatch());
		assertEquals(before, tree(existing.store()));
	}

	@Test
	void materialOnlyPresetEditsKeepTheImportedWorldBinding() throws Exception {
		World existing = world();
		existing.loader().load(request(existing));
		List<java.util.function.Consumer<Preset>> materialEdits = List.of(
			preset -> preset.surface().erosion().screeValue += 0.01F,
			preset -> preset.miscellaneous().erosionDecorator = !preset.miscellaneous().erosionDecorator,
			preset -> preset.miscellaneous().plainStoneErosion = !preset.miscellaneous().plainStoneErosion,
			preset -> preset.miscellaneous().strataRegionSize++,
			preset -> preset.miscellaneous().strataDecorator = !preset.miscellaneous().strataDecorator,
			preset -> preset.miscellaneous().oreCompatibleStoneOnly = !preset.miscellaneous().oreCompatibleStoneOnly
		);
		for (var edit : materialEdits) {
			Preset materialOnly = fixture.preset.copy();
			edit.accept(materialOnly);
			assertWorks(existing.loader().load(request(existing, RealIslandFixture.SEED, materialOnly)));
		}
	}

	@Test
	void anotherPresetOrOtherSettingsAreAnotherWorld() throws Exception {
		Preset terrain = fixture.preset.copy();
		terrain.climate().moisture.seedOffset += 1;
		Preset settings = fixture.preset.copy();
		settings.fluvialErosion().erosionStrength = 0.75;
		Preset phacelle = fixture.preset.copy();
		phacelle.filters().erosion.scale += 0.1F;
		Preset smoothing = fixture.preset.copy();
		smoothing.filters().smoothing.iterations++;
		for (Preset preset : List.of(terrain, settings, phacelle, smoothing)) {
			boolean hydrologySetting = preset == settings;
			String row = switch (preset == terrain ? 0 : hydrologySetting ? 1 : preset == phacelle ? 2 : 3) {
				case 0 -> "another preset (moisture seed offset + 1)";
				case 1 -> "other settings (erosion strength 0.75)";
				case 2 -> "another Phacelle scale";
				default -> "another smoothing iteration";
			};
			BindingMismatch expected = hydrologySetting ? BindingMismatch.Field.SETTINGS : BindingMismatch.Field.PRESET;
			World fresh = world();
			assertEquals(expected, fails(Reason.BOUND_ELSEWHERE, fresh.loader(), request(fresh, RealIslandFixture.SEED, preset), "first start, " + row).bindingMismatch());
			assertNoStore(fresh);
			World existing = world();
			existing.loader().load(request(existing));
			Map<String, String> before = tree(existing.store());
			assertEquals(expected, fails(Reason.BOUND_ELSEWHERE, existing.loader(), request(existing, RealIslandFixture.SEED, preset), "later start, " + row).bindingMismatch());
			assertEquals(before, tree(existing.store()));
		}
		// The snapshot binds the complete preset even when its generation fingerprint is the same.
		Preset islands = fixture.preset.copy();
		islands.fluvialErosion().maximumComputedIslands = fixture.preset.fluvialErosion().maximumComputedIslands == 4 ? 3 : 4;
		World existing = world();
		existing.loader().load(request(existing));
		var saved = tree(existing.store());
		Path receipt = WorldInitializationReceipt.path(existing.store());
		byte[] initialized = Files.readAllBytes(receipt);
		var failure = fails(Reason.BOUND_ELSEWHERE, existing.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE), request(existing, RealIslandFixture.SEED, islands),
			"later start, another maximumComputedIslands");
		assertEquals(BindingMismatch.Field.PRESET, failure.bindingMismatch());
		assertEquals(saved, tree(existing.store()));
		assertArrayEquals(initialized, Files.readAllBytes(receipt));
	}

	// Decision 9: a bundle without canonical identity is older before its historical quality-dependent settings are compared.
	@Test
	void legacyIdentityIsOlderBeforeVersionOneSettingsAreCompared() throws Exception {
		assertEquals("73972bebacc2f01c67b9df3cc1347a0650f3466af03dd12555ef089776a15cd8",
			SettingsVersionOne.fingerprint(raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings.makeDefault(), 1).value(),
			"the default settings give the version-1 pin of their time");
		Preset other = fixture.preset.copy();
		other.fluvialErosion().erosionStrength = 0.75;
		record Row(String name, Preset preparedWith, int islands) {
		}
		for (Row row : List.of(new Row("this world's settings, one island", fixture.preset, 1),
			new Row("this world's settings, four islands", fixture.preset, 4),
			new Row("other legacy settings (erosion strength 0.75)", other, 1))) {
			World world = world();
			WorldFluvialManifest.V3 older = WorldFluvialManifest.V3.create(files.manifest.worldSeed(), files.manifest.inputFingerprint(),
				SettingsVersionOne.fingerprint(row.preparedWith().fluvialErosion(), row.islands()), files.manifest.islands());
			Files.write(world.bundle().resolve(WorldFluvialBinding.FILE_NAME), WorldFluvialBinding.from(older).serialize());
			Files.move(world.bundle().resolve(CanonicalLandmassFile.FILE_NAME), world.root().resolve(CanonicalLandmassFile.FILE_NAME));
			var failure = fails(Reason.UNSUPPORTED_VERSION, world.loader(), request(world), "first start, a bundle of settings version 1, " + row.name());
			assertEquals(VersionDirection.OLDER, failure.versionDirection());
			assertTrue(failure.getMessage().contains("binding: unsupported version 3"), failure.getMessage());
			assertNoStore(world);
			assertEquals(List.of(WorldFluvialBinding.FILE_NAME, WorldFluvialBinding.FILE_NAME), world.opened());
		}
	}

	@Test
	void aVersionFromTheFutureIsUnsupported() throws Exception {
		World fresh = world();
		Path binding = fresh.bundle().resolve(WorldFluvialBinding.FILE_NAME);
		Files.write(binding, WorldFluvialRepositoryLoaderTest.futureBinding(Files.readAllBytes(binding), 3, 2));
		FluvialOverlayUnavailableException failure = fails(Reason.UNSUPPORTED_VERSION, fresh.loader(), request(fresh), "first start, raster version from the future");
		assertTrue(failure.getMessage().contains("raster: unsupported version 2 (this build reads 1)"), failure.getMessage());
		assertNoStore(fresh);
		World existing = world();
		existing.loader().load(request(existing));
		Path record = existing.layout().resolve(WorldRecord.FILE_NAME);
		byte[] future = Files.readAllBytes(record);
		ByteBuffer.wrap(future).putInt(4, WorldRecord.VERSION + 1);
		int body = future.length - ArtifactFingerprint.BYTE_LENGTH;
		System.arraycopy(ArtifactFingerprint.hash(Arrays.copyOf(future, body)).bytes(), 0, future, body, ArtifactFingerprint.BYTE_LENGTH);
		Files.write(record, future);
		Map<String, String> before = tree(existing.store());
		FluvialOverlayUnavailableException later = fails(Reason.UNSUPPORTED_VERSION, existing.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE), request(existing),
			"later start, world record version from the future");
		assertEquals(VersionDirection.NEWER, later.versionDirection());
		assertTrue(later.getMessage().contains("world record version " + (WorldRecord.VERSION + 1) + " (this build reads " + WorldRecord.VERSION + ")"),
			later.getMessage());
		assertEquals(before, tree(existing.store()));
	}

	@Test
	void damagedOrIncompleteBundlesLeaveNoStore() throws Exception {
		String raster = files.written.raster().fileName(), vectors = files.written.vectors().fileName(), manifest = bundleProof.manifest().key().fileName();
		long tile = tilePosition();
		Map<String, java.util.function.Consumer<Path>> damage = new LinkedHashMap<>();
		damage.put("truncated raster", dir -> WorldFluvialRepositoryLoaderTest.io(() -> {
			byte[] bytes = Files.readAllBytes(dir.resolve(raster));
			Files.write(dir.resolve(raster), Arrays.copyOf(bytes, bytes.length - 1000));
		}));
		damage.put("one flipped byte in a tile", dir -> WorldFluvialRepositoryLoaderTest.io(() -> WorldFluvialRepositoryLoaderTest.flip(dir.resolve(raster), tile)));
		damage.put("one flipped byte in the vectors", dir -> WorldFluvialRepositoryLoaderTest.io(() -> WorldFluvialRepositoryLoaderTest.flip(dir.resolve(vectors),
			Files.size(dir.resolve(vectors)) / 2)));
		damage.put("one flipped byte in the manifest", dir -> WorldFluvialRepositoryLoaderTest.io(() -> WorldFluvialRepositoryLoaderTest.flip(dir.resolve(manifest),
			ArtifactStreams.HEADER_BYTES + 20)));
		damage.put("one flipped byte in the binding", dir -> WorldFluvialRepositoryLoaderTest.io(() -> WorldFluvialRepositoryLoaderTest.flip(
			dir.resolve(WorldFluvialBinding.FILE_NAME), 100)));
		damage.put("the vectors missing", dir -> WorldFluvialRepositoryLoaderTest.io(() -> Files.move(dir.resolve(vectors), dir.resolveSibling("vectors-moved-" + worlds))));
		damage.put("the manifest missing", dir -> WorldFluvialRepositoryLoaderTest.io(() -> Files.move(dir.resolve(manifest), dir.resolveSibling("manifest-moved-" + worlds))));
		String geometry = fixtureGeometry.ownership().key().fileName();
		damage.put("the geometry missing", dir -> WorldFluvialRepositoryLoaderTest.io(() -> Files.delete(dir.resolve(geometry))));
		damage.put("one flipped byte in the geometry", dir -> WorldFluvialRepositoryLoaderTest.io(() -> WorldFluvialRepositoryLoaderTest.flip(dir.resolve(geometry),
			Files.size(dir.resolve(geometry)) / 2)));
		damage.put("truncated geometry advertising a full-sized payload", dir -> WorldFluvialRepositoryLoaderTest.io(() -> {
			Path path = dir.resolve(geometry);
			byte[] prefix;
			try (InputStream input = Files.newInputStream(path)) {
				prefix = input.readNBytes(ArtifactStreams.HEADER_BYTES);
			}
			int lengthOffset = 12 + ArtifactFingerprint.BYTE_LENGTH;
			ByteBuffer.wrap(prefix).putInt(lengthOffset, Math.min(GeodesicOwnershipCodec.MAXIMUM_BYTES, LandmassStore.LIMITS.maximumUncompressedBytes()));
			Files.write(path, prefix);
		}));
		damage.put("no current geometry references", dir -> WorldFluvialRepositoryLoaderTest.io(() -> {
			Path path = dir.resolve(CanonicalLandmassFile.FILE_NAME);
			byte[] encoded = Files.readAllBytes(path);
			try (var input = new DataInputStream(new ByteArrayInputStream(encoded))) {
				input.skipNBytes(2L * Integer.BYTES);
				FluvialTransportIdentity.read(input);
				input.readUnsignedByte(); // Island count.
				ByteBuffer.wrap(encoded).putShort(encoded.length - input.available(), (short) 0);
			}
			Files.write(path, encoded);
		}));
		for (var row : damage.entrySet()) {
			World world = world();
			row.getValue().accept(world.bundle());
			fails(Reason.CORRUPT, world.loader(), request(world), "first start, " + row.getKey());
			assertNoStore(world);
		}
		World none = world();
		fails(Reason.MISSING, none.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE), request(none), "first start, no bundle in the datapack");
		assertNoStore(none);
	}

	@Test
	void anImportInterruptedHalfWayLeavesNoStore() throws Exception {
		World world = world();
		WorldFluvialRepositoryLoader.BundleSource source = WorldFluvialRepositoryLoaderTest.directory(world.bundle());
		String raster = files.written.raster().fileName();
		AtomicBoolean storeDuringImport = new AtomicBoolean();
		WorldFluvialRepositoryLoader.BundleSource breaking = name -> {
			InputStream input = source.open(name);
			if (!name.equals(raster)) {
				return input;
			}
			return new FilterInputStream(input) {
				long read;

				@Override
				public int read(byte[] buffer, int offset, int length) throws IOException {
					if (this.read > 20_000) {
						// The moment a crash would stop the process: the store must not exist yet.
						storeDuringImport.set(Files.exists(world.store()));
						throw new IOException("the disk went away half way");
					}
					int count = super.read(buffer, offset, Math.min(length, 4096));
					this.read += Math.max(0, count);
					return count;
				}
			};
		};
		FluvialOverlayUnavailableException failure = assertThrows(FluvialOverlayUnavailableException.class, () -> world.loader(breaking).load(request(world)));
		assertEquals(Reason.CORRUPT, failure.reason());
		assertFalse(storeDuringImport.get(), "the store existed before the import was complete");
		assertNoStore(world);
		// The next start imports from scratch.
		assertWorks(world.loader().load(request(world)));
	}

	// The exact binding and the checked envelopes advertise the correct world. The raster's own sea level still has to agree.
	@Test
	void aSoundBundleSolvedForAnotherSeaLevelLeavesNoStore() throws Exception {
		StoredForm stored = fixture.result.stored;
		StoredForm.Header h = stored.header;
		StoredForm at63 = new StoredForm(new StoredForm.Header(h.originX, h.originZ, h.spacing, h.width, h.height, fixture.levels.waterLevel, h.read), stored.tiles,
			stored.vectors);
		CanonicalFiles wrong = writeFiles(temp.resolve("preview-sea-63"), at63, domainId, files.identity);
		World world = world();
		for (var key : List.of(files.written.raster(), files.written.vectors())) {
			Files.move(world.bundle().resolve(key.fileName()), world.root().resolve(key.fileName()));
		}
		for (var key : List.of(wrong.written.raster(), wrong.written.vectors())) {
			Files.copy(wrong.store.directory().resolve(key.fileName()), world.bundle().resolve(key.fileName()));
		}
		var manifest = bundleProof.manifest();
		var island = manifest.islands().getFirst();
		var wrongSea = new WorldFluvialManifestV4.Island(island.domainId(), island.lattice(), island.ownedBox(), island.enclosed(), island.riverContinents(),
			island.nodeBudget(), wrong.written.storedFormHash(), WorldFluvialBundleExporter.proof(wrong.store, wrong.written.raster()),
			WorldFluvialBundleExporter.proof(wrong.store, wrong.written.vectors()));
		replaceManifest(world, new WorldFluvialManifestV4(transport, WorldFluvialManifestV4.Source.EDITOR, 1, manifest.canonicalMetadataHash(), List.of(wrongSea)));
		FluvialOverlayUnavailableException failure = fails(Reason.CORRUPT, world.loader(), request(world), "first start, a sound raster solved for sea level 63");
		assertTrue(failure.getMessage().contains("63.0") && failure.getMessage().contains("62.0"), failure.getMessage());
		assertNoStore(world);
	}

	@Test
	void aDamagedWorldStoreIsReportedAndLeftAsItIs() throws Exception {
		String raster = files.written.raster().fileName(), entry = LandmassEntry.fileName(domainId);
		long tile = tilePosition();
		List<String> rows = List.of("one flipped byte in a tile of the seeded raster", "one flipped byte in the world record", "no world record",
			"one flipped byte in the seeded entry", "no seeded entry", "the seeded raster missing", "no current layout");
		for (String row : rows) {
			World world = world();
			world.loader().load(request(world));
			Path layout = world.layout();
			Path receipt = WorldInitializationReceipt.path(world.store());
			byte[] initialized = Files.readAllBytes(receipt);
			switch (row) {
				case "one flipped byte in a tile of the seeded raster" -> WorldFluvialRepositoryLoaderTest.flip(layout.resolve(raster), tile);
				case "one flipped byte in the world record" -> WorldFluvialRepositoryLoaderTest.flip(layout.resolve(WorldRecord.FILE_NAME), 60);
				case "no world record" -> Files.move(layout.resolve(WorldRecord.FILE_NAME), world.store().resolve("world.moved"));
				case "one flipped byte in the seeded entry" -> WorldFluvialRepositoryLoaderTest.flip(layout.resolve(entry), 100);
				case "no seeded entry" -> Files.move(layout.resolve(entry), world.store().resolve("entry.moved"));
				case "the seeded raster missing" -> Files.move(layout.resolve(raster), world.store().resolve("raster.moved"));
				default -> Files.move(layout, world.store().resolve("moved"));
			}
			Map<String, String> before = tree(world.store());
			fails(Reason.CORRUPT, world.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE), request(world), "later start, " + row);
			// With the bundle still in the datapack the store is not imported again or repaired either.
			fails(Reason.CORRUPT, world.loader(), request(world), "later start with the bundle, " + row);
			assertEquals(before, tree(world.store()), row + ": the store was changed");
			assertArrayEquals(initialized, Files.readAllBytes(receipt), row + ": the independent receipt was changed");
		}
	}

	@Test
	void damagedExploredEntryIsRefusedWhenReadAndTheSeededCoverageStillLoads() throws Exception {
		World world = world();
		world.loader().load(request(world));
		List<String> warnings = new ArrayList<>();
		LandmassStore store = open(world, warnings::add);
		String exploredId = StoreLandmasses.domainId(9);
		LandmassEntry committed = store.commitRefusal(exploredId, StoreLandmasses.NODE_BUDGET, CoarseLand.of(16, new long[] {0L}),
			new PreparedLandmass.Refusal("NO_COASTAL_BASIN", false, "fixture refusal"));
		assertEquals(LandmassEntry.Origin.EXPLORED, committed.origin());
		assertEquals(store.world().identityKey(), committed.identityKey());
		// The next start: the same world record, the same seeded landmass, the explored one found on demand.
		assertWorks(world.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE).load(request(world)));
		LandmassStore later = open(world, warnings::add);
		assertEquals(store.world().identityKey(), later.world().identityKey());
		assertEquals(committed, later.lookup(committed.domainId()).entry());
		// Its entry damaged, and a temporary file of a writer that died: the world still loads, the damage is that landmass's.
		WorldFluvialRepositoryLoaderTest.flip(world.layout().resolve(committed.fileName()), 90);
		Files.write(world.layout().resolve(committed.fileName() + ".0f0e0d0c.tmp"), new byte[] { 1, 2, 3 });
		Map<String, String> before = tree(world.store());
		assertWorks(world.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE).load(request(world)));
		world.loader(WorldFluvialRepositoryLoaderTest.NO_BUNDLE).verify(request(world));
		assertEquals(LandmassStore.State.DAMAGED, open(world, warnings::add).lookup(committed.domainId()).state());
		assertEquals(before, tree(world.store()));
	}
}
