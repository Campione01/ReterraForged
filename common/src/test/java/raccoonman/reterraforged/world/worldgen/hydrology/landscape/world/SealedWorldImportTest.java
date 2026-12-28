package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.zip.CRC32C;
import java.util.zip.ZipFile;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import raccoonman.reterraforged.data.worldgen.preset.PresetClimateNoise;
import raccoonman.reterraforged.data.worldgen.preset.PresetTerrainTypeNoise;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.CanonicalRepositoryFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassCommitReceipt;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings.FastMode;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PreparedLandmass;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreMemoryFaults;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoredLandmassException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.BindingMismatch;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader.CommittedReads;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CanonicalLandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LandformFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

class SealedWorldImportTest {
	private static final long SEED = 0x7a11_0000_0000_002aL;
	private static final String DIMENSION = WorldFluvialBinding.DIMENSION_ID;
	private static final int ORIGIN = -128;
	private static final int SPACING = 16;
	private static final int NODES = 17;
	private static final int OWNED_RADIUS = 64;
	private static final int OUTSIDE_X = 96;
	private static final int EXPLORED_X = 4096;
	private static final LandmassEntry.OwnedBox OWNED_BOX = new LandmassEntry.OwnedBox(-73, -73, 73, 73);

	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	private static void assertMemoryFailure(Throwable injected, Executable read) {
		var failure = assertThrows(FluvialOverlayUnavailableException.class, read);
		assertEquals(Reason.NOT_ENOUGH_MEMORY, failure.reason(), failure::getMessage);
		assertSame(injected, failure.getCause(), "the loader must classify the original failure before diagnosing damage");
	}

	@Test
	void memoryRefusalWhileReadingTerrainIdentityStopsBeforeTheBundle(@TempDir Path directory) throws IOException {
		var request = request(directory.resolve("world"));
		var before = snapshot(directory);
		for (var injected : List.of(StoreMemoryFaults.checked(), StoreMemoryFaults.wrapped(StoreMemoryFaults.shortage()))) {
			var resources = (ResourceManager) Proxy.newProxyInstance(ResourceManager.class.getClassLoader(), new Class<?>[] { ResourceManager.class },
				(proxy, method, args) -> {
					assertEquals("open", method.getName());
					throw injected;
				});
			var active = new FluvialOverlayRequest(request.worldRoot(), resources, DIMENSION, SEED, request.preset());
			assertMemoryFailure(injected, () -> forbiddenBundle("identity was unavailable").verifyBundleHeader(active));
			assertEquals(before, snapshot(directory));
		}
	}

	private enum BundleRead { BINDING, HEADER, PAYLOAD, INSTALL }

	@ParameterizedTest
	@EnumSource(BundleRead.class)
	void bundleMemoryRefusalPreservesThePackAndPublishesNothing(BundleRead read, @TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var bundle = export(directory, request, FluvialTransportIdentities.active(request), OWNED_BOX);
		String target = switch (read) {
			case BINDING -> WorldFluvialBinding.FILE_NAME;
			case HEADER -> CanonicalLandmassFile.FILE_NAME;
			case PAYLOAD, INSTALL -> readBundleMetadata(bundle).canonical().geometry().keySet().iterator().next().fileName();
		};
		int pass = read == BundleRead.INSTALL ? 2 : 1;
		var before = snapshot(bundle.directory());
		Throwable direct = read == BundleRead.BINDING ? new OutOfMemoryError() : StoreMemoryFaults.refused();
		for (var injected : List.of(direct, StoreMemoryFaults.wrapped(StoreMemoryFaults.shortage()))) {
			var opens = new AtomicInteger();
			var loader = loader(name -> {
				if (name.equals(target) && opens.incrementAndGet() == pass) {
					if (injected instanceof RuntimeException refused) throw refused;
					if (injected instanceof OutOfMemoryError exhausted) throw exhausted;
					throw (IOException) injected;
				}
				return Files.newInputStream(bundle.directory().resolve(name));
			});
			assertMemoryFailure(injected, () -> {
				switch (read) {
					case BINDING, HEADER -> loader.verifyBundleHeader(request);
					case PAYLOAD -> loader.verifyBundle(request);
					case INSTALL -> loader.verify(request);
				}
			});
			assertEquals(pass, opens.get());
			assertEquals(before, snapshot(bundle.directory()));
			assertUninitialized(request);
		}
	}

	@Test
	void memoryRefusalTakesPrecedenceOverMissingOrUnsupportedBundleWrappers(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var bundle = export(directory, request, FluvialTransportIdentities.active(request), OWNED_BOX);
		var before = snapshot(directory);
		var missing = new NoSuchFileException(WorldFluvialBinding.FILE_NAME);
		missing.initCause(StoreMemoryFaults.refused());
		assertMemoryFailure(missing, () -> loader(name -> { throw missing; }).verifyBundleHeader(request));
		var version = new UnsupportedArtifactVersionException("bundle", "header", 3, 4);
		version.initCause(StoreMemoryFaults.shortage());
		var source = loader(name -> {
			if (name.equals(CanonicalLandmassFile.FILE_NAME)) throw version;
			return Files.newInputStream(bundle.directory().resolve(name));
		});
		assertMemoryFailure(version, () -> source.verifyBundleHeader(request));
		assertEquals(before, snapshot(directory));
	}

	@Test
	void cancellingDuringARefusedPayloadReadStillStopsTheCheck(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var bundle = export(directory, request, FluvialTransportIdentities.active(request), OWNED_BOX);
		String geometry = readBundleMetadata(bundle).canonical().geometry().keySet().iterator().next().fileName();
		var before = snapshot(directory);
		var progress = new WorldFluvialRepositoryLoader.BundleCheckProgress() {
			boolean stopped;

			@Override
			public boolean cancelled() {
				return this.stopped;
			}
		};
		var source = loader(name -> {
			if (name.equals(geometry)) {
				progress.stopped = true;
				throw StoreMemoryFaults.wrapped(StoreMemoryFaults.refused());
			}
			return Files.newInputStream(bundle.directory().resolve(name));
		});
		assertThrows(CancellationException.class, () -> source.verifyBundle(request, progress));
		assertTrue(progress.stopped);
		assertEquals(before, snapshot(directory));
	}

	private enum CommittedRead { PROOF, DISPATCH, ISLAND, EXPLORATION }

	@ParameterizedTest
	@EnumSource(CommittedRead.class)
	void committedReadMemoryRefusalNeverReimportsOrChangesTheStore(CommittedRead read, @TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		request.preset().fluvialErosion().worldPolicy = FluvialWorldPolicy.FOLLOWS_EXPLORATION;
		var bundle = export(directory, request, FluvialTransportIdentities.active(request), OWNED_BOX);
		loader(bundle).verify(request);
		var active = new FluvialOverlayRequest(request.worldRoot(), null, DIMENSION, SEED, request.preset(), TestContexts.noise(request.preset()));
		var before = snapshot(directory);
		for (boolean wrapped : List.of(false, true)) {
			var injected = wrapped ? StoreMemoryFaults.wrapped(StoreMemoryFaults.shortage()) : StoreMemoryFaults.checked();
			var direct = StoreMemoryFaults.refused();
			var stored = new StoredLandmassException(bundle.domainId(), StoredLandmassException.Reason.CORRUPT,
				StoredLandmassException.Part.RASTER, "reader failed", injected);
			var reads = new CommittedReads() {
				@Override
				public void proof(Path root, LandmassStore store) throws IOException, FluvialOverlayUnavailableException {
					if (read == CommittedRead.PROOF) throw injected;
					CommittedReads.super.proof(root, store);
				}

				@Override
				public Optional<FluvialPreparationDispatch> dispatch(LandmassStore store) throws IOException {
					assertEquals(CommittedRead.DISPATCH, read);
					throw injected;
				}

				@Override
				public RealisticFluvialOverlay.Island island(LandmassStore store, LandmassEntry entry, int cacheTiles) throws StoredLandmassException {
					assertEquals(CommittedRead.ISLAND, read);
					if (!wrapped) throw direct;
					throw stored;
				}

				@Override
				public ExploredLandscape explore(LandmassStore store, FluvialOverlayRequest request, int cacheTiles, Consumer<String> info,
					Consumer<String> warn) throws IOException {
					assertEquals(CommittedRead.EXPLORATION, read);
					throw injected;
				}
			};
			var restart = new WorldFluvialRepositoryLoader(ignored -> fail("must not reimport"), 2, ignored -> {}, ignored -> {}, reads);
			switch (read) {
				case PROOF -> assertMemoryFailure(injected, () -> restart.verify(request));
				case DISPATCH -> assertMemoryFailure(injected, () -> restart.open(request));
				case ISLAND -> assertMemoryFailure(wrapped ? stored : direct, () -> restart.load(request));
				case EXPLORATION -> assertMemoryFailure(injected, () -> restart.open(active));
			}
			assertEquals(before, snapshot(directory), "the pack, committed files and initialization receipt must stay byte- and time-identical");
		}
	}

	@Test
	void omittedRunoffProfileRejectsLegacyReadyBundleAndStoreWithoutWrites(@TempDir Path directory) throws Exception {
		var legacy = request(directory.resolve("world"));
		assertEquals(FluvialRunoffProfile.LEGACY, legacy.preset().fluvialErosion().runoffProfile);
		var bundle = export(directory.resolve("legacy-pack"), legacy, FluvialTransportIdentities.active(legacy), OWNED_BOX);
		var encoded = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, legacy.preset()).getOrThrow().getAsJsonObject();
		encoded.getAsJsonObject("fluvialErosion").remove("runoffProfile");
		var decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
		assertEquals(FluvialRunoffProfile.CLIMATE_REDISTRIBUTED_V1, decoded.fluvialErosion().runoffProfile);
		var current = new FluvialOverlayRequest(legacy.worldRoot(), null, DIMENSION, SEED, decoded);
		var mismatchedBundle = assertBundleRefused(directory, current, bundle, Reason.BOUND_ELSEWHERE,
			"the old READY bundle belongs to a different runoff setting");
		assertEquals(BindingMismatch.Field.SETTINGS, mismatchedBundle.bindingMismatch());

		var runtime = loader(bundle);
		try (var session = runtime.open(legacy).session()) {
			assertNotNull(session, "explicit legacy can still import its own READY artifacts");
		}
		var before = snapshot(directory);
		var mismatchedStore = assertThrows(FluvialOverlayUnavailableException.class, () -> runtime.open(current));
		assertEquals(Reason.BOUND_ELSEWHERE, mismatchedStore.reason(), mismatchedStore::getMessage);
		assertEquals(BindingMismatch.Field.PRESET, mismatchedStore.bindingMismatch());
		assertEquals(before, snapshot(directory), "rejected READY files and the selected datapack stay untouched");
	}

	@Test
	void mismatchedFullSeedAndPolicyAreRejectedBeforePayloadReads(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var identity = FluvialTransportIdentities.active(request);
		var matching = export(directory.resolve("matching"), request, identity, OWNED_BOX);
		var opens = new ArrayList<String>();
		long otherSeed = SEED ^ (1L << 48);
		var wrongSeed = new FluvialOverlayRequest(request.worldRoot(), null, DIMENSION, otherSeed, request.preset());
		var seedFailure = assertThrows(FluvialOverlayUnavailableException.class,
			() -> bindingOnly(matching, opens).verify(wrongSeed), "v4 admission must compare the full 64-bit world seed");
		assertEquals(Reason.BOUND_ELSEWHERE, seedFailure.reason(), seedFailure::getMessage);
		assertEquals(new BindingMismatch.Seed(SEED, otherSeed), seedFailure.bindingMismatch());
		assertEquals("BOUND_ELSEWHERE: The REALISTIC bundle seed differs from the world's full seed", seedFailure.getMessage());
		assertEquals(List.of(WorldFluvialBinding.FILE_NAME), opens);
		assertUninitialized(request);

		// Keep every digest equal so the independent policy comparison decides admission.
		var wrongPolicy = new FluvialTransportIdentity(identity.seed(), identity.dimension(), identity.preset(), identity.terrain(),
			identity.shaping(), identity.noiseRegistry(), identity.unitsPerNormalized(), identity.seaLevel(), FluvialWorldPolicy.FOLLOWS_EXPLORATION);
		var foreignPolicy = export(directory.resolve("foreign-policy"), request, wrongPolicy, OWNED_BOX);
		opens.clear();
		var policyFailure = assertThrows(FluvialOverlayUnavailableException.class,
			() -> bindingOnly(foreignPolicy, opens).verify(request), "v4 admission must compare the independent world policy field");
		assertEquals(Reason.BOUND_ELSEWHERE, policyFailure.reason(), policyFailure::getMessage);
		assertEquals(BindingMismatch.Field.SETTINGS, policyFailure.bindingMismatch());
		assertEquals("BOUND_ELSEWHERE: The REALISTIC bundle belongs to different hydrology settings or policy", policyFailure.getMessage());
		assertEquals(List.of(WorldFluvialBinding.FILE_NAME), opens);
		assertUninitialized(request);
	}

	@Test
	void seedImportRejectsASealedOwnedBoxThatDisagreesWithTheDecodedRaster(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var incorrectBox = new LandmassEntry.OwnedBox(-73, -73, 89, 73);
		var bundle = export(directory, request, FluvialTransportIdentities.active(request), incorrectBox);

		var failure = assertBundleRefused(directory, request, bundle, Reason.CORRUPT, "preflight must reject the advertised owned box");
		assertTrue(failure.getMessage().contains("The decoded owned box does not match the manifest island " + bundle.domainId()),
			failure::getMessage);
	}

	@Test
	void aRehashedComputationProfileThatDisagreesWithTheRasterIsRejected(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var original = export(directory.resolve("original"), request, FluvialTransportIdentities.active(request), OWNED_BOX);
		var proof = readBundleMetadata(original);
		var manifest = proof.manifest();
		var island = manifest.islands().getFirst();
		var member = proof.canonical().prepared().get(island.domainId());
		var mislabeled = new CanonicalLandmassFile.Prepared(member.descriptor(), member.nodeBudget(), member.geometryKeys(), ComputationProfile.FAST);
		Path changed = Files.createDirectory(directory.resolve("mislabeled"));
		var keys = new ArrayList<>(proof.canonical().geometry().keySet());
		keys.add(island.raster().key());
		keys.add(island.vectors().key());
		for (var key : keys) Files.copy(original.directory().resolve(key.fileName()), changed.resolve(key.fileName()));
		ArtifactFingerprint hash;
		try (var output = Files.newOutputStream(changed.resolve(CanonicalLandmassFile.FILE_NAME))) {
			hash = CanonicalLandmassFile.writeV4(output, manifest.identity(), manifest.islands(), Map.of(island.domainId(), mislabeled),
				proof.canonical().geometry());
		}
		var codecs = HydrologyArtifactCodecs.production();
		var altered = new WorldFluvialManifestV4(manifest.identity(), manifest.source(), manifest.baseCount(), hash, manifest.islands());
		var artifacts = HydrologyArtifactStore.at(changed, ArtifactLimits.PREVIEW, codecs, CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.PREVIEW);
		artifacts.write(altered.key(), altered, WorldFluvialManifestV4.serializer(altered.key()));
		var binding = WorldFluvialBinding.from(altered);
		Files.write(changed.resolve(WorldFluvialBinding.FILE_NAME), binding.serialize());

		var badBundle = new Bundle(changed, island.domainId());
		var packedFailure = assertThrows(IOException.class, () -> WorldFluvialBundleVerifier.verifyBundle(null, binding,
			name -> Files.newInputStream(changed.resolve(name)), codecs, LandmassStore.LIMITS));
		assertTrue(packedFailure.getMessage().contains("advertised computation profile"), packedFailure::getMessage);
		var failure = assertBundleRefused(directory, request, badBundle, Reason.CORRUPT, "preflight must compare canonical and raster profiles");
		assertTrue(failure.getMessage().contains(island.domainId()), failure::getMessage);
	}

	@ParameterizedTest
	@EnumSource(value = ArtifactKind.class, names = { "DOMAIN", "RASTER", "VECTORS", "RILLS" })
	void bundlePreflightAndImportRejectADamagedPayload(ArtifactKind kind, @TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var bundle = export(directory, FluvialTransportIdentities.active(request), OWNED_BOX, geometry(request, 0),
			kind == ArtifactKind.RILLS ? RillPlan.EMPTY : null);
		var proof = readBundleMetadata(bundle);
		var island = proof.manifest().islands().getFirst();
		var member = switch (kind) {
			case DOMAIN -> proof.canonical().geometry().keySet().iterator().next();
			case RASTER -> island.raster().key();
			case VECTORS -> island.vectors().key();
			case RILLS -> island.rills().key();
			default -> throw new AssertionError("Unexpected fixture member " + kind);
		};
		Path path = bundle.directory().resolve(member.fileName());
		byte[] damaged = Files.readAllBytes(path);
		assertTrue(damaged.length > ArtifactStreams.HEADER_BYTES);
		damaged[damaged.length - 1] ^= 1;
		Files.write(path, damaged);
		readBundleMetadata(bundle);

		assertBundleRefused(directory, request, bundle, Reason.CORRUPT, "preflight must reject the damaged " + kind + " payload");
	}

	@Test
	void rillCompanionSurvivesEditorImportAndWorldExport(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var identity = FluvialTransportIdentities.active(request);
		assertEquals("Rill step 0 at (4096, 0) is outside the landmass owned box", assertThrows(RequiredArtifactException.class,
			() -> export(directory.resolve("foreign"), identity, OWNED_BOX, geometry(request, 0),
				RillPlan.readOrdered(1, true, true, i -> new RillPlan.Column(4096, 0, 0, 1)))).getMessage());
		var plan = RillPlan.of(List.of(new RillPlan.Column(0, 0, 120, 121)));
		var bundle = export(directory.resolve("editor"), identity, OWNED_BOX, geometry(request, 0), plan);
		var member = readBundleMetadata(bundle).manifest().islands().getFirst();
		assertNotNull(member.rills());
		assertDoesNotThrow(() -> loader(bundle).verifyBundle(request));
		loader(bundle).verify(request);

		var store = openStore(request, identity);
		var seeded = store.seeded().getFirst();
		assertEquals(member.rills().key(), seeded.rills());
		try (var opened = store.open(seeded, 1)) {
			assertEquals(plan, opened.island().rills());
		}
		String name = seeded.rills().fileName();
		byte[] original = Files.readAllBytes(bundle.directory().resolve(name));
		Path installed = store.directory().resolve(name);
		assertArrayEquals(original, Files.readAllBytes(installed));

		var snapshot = WorldExportSnapshots.capture(store, ExportSelection.all());
		Path exported = directory.resolve("exported");
		WorldFluvialBundleExporter.exportV4(exported, snapshot.artifacts(), identity, WorldFluvialManifestV4.Source.WORLD_SNAPSHOT,
			snapshot.baseCount(), snapshot.islands(), snapshot.prepared());
		var repacked = new Bundle(exported.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY), bundle.domainId());
		assertEquals(member.rills(), readBundleMetadata(repacked).manifest().islands().getFirst().rills());
		assertArrayEquals(original, Files.readAllBytes(repacked.directory().resolve(name)));

		Files.move(installed, directory.resolve("displaced-world-companion"));
		var failure = assertThrows(FluvialOverlayUnavailableException.class,
			() -> forbiddenBundle("restart cannot consult the starter pack when a committed rill is missing").verify(request));
		assertEquals(Reason.CORRUPT, failure.reason(), failure::getMessage);
		assertFalse(Files.exists(installed));
	}

	@Test
	void bundlePreflightAndImportReportAnUnsupportedGeometryVersion(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var current = export(directory.resolve("current"), request, FluvialTransportIdentities.active(request), OWNED_BOX);
		var bundle = futureGeometryBundle(directory.resolve("future/pack").resolve(WorldFluvialBinding.BUNDLE_DIRECTORY), current);
		readBundleMetadata(bundle);

		var failure = assertBundleRefused(directory, request, bundle, Reason.UNSUPPORTED_VERSION,
			"preflight must refuse an unsupported geometry payload with valid proofs");
		assertEquals(VersionDirection.NEWER, failure.versionDirection(), failure::getMessage);
		assertTrue(failure.getMessage().contains("Geodesic ownership format: unsupported version"), failure::getMessage);
	}

	@Test
	void bundlePreflightAndImportRejectOverlappingGeometryMembers(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		// Both terrain views agree on the coarse sites. They assign the same fixed-16 sample to different regions.
		var west = geometry(request, 0, (x, z) -> Math.abs(z) <= OWNED_RADIUS && (x >= -64 && x <= 176 || x >= 208 && x <= 320));
		var east = geometry(request, 256, (x, z) -> Math.abs(z) <= OWNED_RADIUS && (x >= -64 && x <= 64 || x >= 160 && x <= 320));
		assertNotEquals(west.descriptor().id(), east.descriptor().id());
		assertEquals(west.descriptor().id(), west.ownership().ownerAtFine(160 / SPACING, 0).id());
		assertEquals(east.descriptor().id(), east.ownership().ownerAtFine(160 / SPACING, 0).id());
		var bundle = exportPair(directory, FluvialTransportIdentities.active(request), west, east);
		assertEquals(Set.of(west.ownership().key(), east.ownership().key()), readBundleMetadata(bundle).canonical().geometry().keySet());

		var failure = assertBundleRefused(directory, request, bundle, Reason.CORRUPT,
			"preflight must reject two geometry members that overlap at a fine LAND sample");
		assertTrue(failure.getMessage().contains("A fine LAND sample belongs to different completed geodesic regions"), failure::getMessage);
	}

	@Test
	void freshImportRejectsAChangedGeometryFrameWithTheSameDecodedPayload(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var bundle = export(directory, request, FluvialTransportIdentities.active(request), OWNED_BOX);
		var ref = readBundleMetadata(bundle).canonical().geometry().values().iterator().next();
		String geometry = ref.key().fileName();
		byte[] original = Files.readAllBytes(bundle.directory().resolve(geometry));
		assertEquals(CompressionCodec.DEFLATE, ref.codec());
		byte[] alternate = withAlternateDeflateLevel(original);
		assertEquals(original.length, alternate.length);
		assertNotEquals(ArtifactFingerprint.hash(original), ArtifactFingerprint.hash(alternate));

		var header = ArtifactStreams.verify(new ByteArrayInputStream(alternate), ref.key(), HydrologyArtifactCodecs.production(), LandmassStore.LIMITS);
		assertEquals(ref, WorldFluvialManifestV4.EnvelopeRef.of(header), "the alternate must satisfy the same lengths and decoded digest");
		WorldFluvialRepositoryLoader.BundleSource disk = name -> Files.newInputStream(bundle.directory().resolve(name));
		var stableAlternate = loader(name -> name.equals(geometry) ? new ByteArrayInputStream(alternate) : disk.open(name));
		assertDoesNotThrow(() -> loader(disk).verifyBundle(request), "preflight must accept the original frame");
		assertDoesNotThrow(() -> stableAlternate.verifyBundle(request), "preflight must accept the alternate frame");

		var stableRequest = new FluvialOverlayRequest(directory.resolve("stable-world"), null, DIMENSION, SEED, request.preset());
		stableAlternate.verify(stableRequest);
		assertArrayEquals(alternate, Files.readAllBytes(LandmassStore.directory(storeRoot(stableRequest)).resolve(geometry)),
			"install must preserve a stable alternate frame byte for byte");

		Path root = storeRoot(request);
		var geometryOpens = new AtomicInteger();
		var switching = loader(name -> {
			if (!name.equals(geometry) || geometryOpens.incrementAndGet() == 1) {
				return disk.open(name);
			}
			assertTrue(Files.isDirectory(root.getParent()), "the second geometry open must occur during installation");
			assertFalse(Files.exists(root), "the second geometry open must precede store publication");
			assertFalse(Files.exists(WorldInitializationReceipt.path(root)), "the second geometry open must precede receipt publication");
			Files.write(bundle.directory().resolve(name), alternate);
			return disk.open(name);
		});
		var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> switching.verify(request),
			"fresh import must refuse a different serialized geometry frame with the same decoded payload");
		assertEquals(Reason.CORRUPT, failure.reason(), failure::getMessage);
		String detail = "The serialized bundle file changed after verification: " + geometry;
		assertTrue(failure.getMessage().contains("the selected REALISTIC datapack is invalid: " + detail), failure::getMessage);
		assertEquals(2, geometryOpens.get());
		assertArrayEquals(alternate, Files.readAllBytes(bundle.directory().resolve(geometry)));
		assertUninitialized(request);
	}

	@Test
	void bundlePreflightAcceptsTheSameValidBundleAsFreshImport(@TempDir Path directory) throws Exception {
		var preflight = request(directory.resolve("preflight-world"));
		var identity = FluvialTransportIdentities.active(preflight);
		var bundle = export(directory, preflight, identity, OWNED_BOX);
		var before = snapshot(directory);
		assertDoesNotThrow(() -> loader(bundle).verifyBundle(preflight), "preflight must accept the valid sealed bundle");
		assertEquals(before, snapshot(directory), "preflight must leave the target world, pack and fixture directory unchanged");

		var importRequest = new FluvialOverlayRequest(directory.resolve("import-world"), null, DIMENSION, SEED, preflight.preset());
		var packBeforeImport = snapshot(directory.resolve("pack"));
		var loaded = loader(bundle).open(importRequest);
		try (var session = assertInstanceOf(FluvialWorldSession.class, loaded.session())) {
			assertEquals(identity, session.store().world().seal().identity());
			assertEquals(List.of(bundle.domainId()), session.store().seeded().stream().map(LandmassEntry::domainId).toList());
			assertEquals(OWNED_BOX, session.store().seeded().getFirst().ownedBox());
			assertTrue(loaded.overlay().owns(0, 0));
			assertTrue(Files.isRegularFile(WorldInitializationReceipt.path(storeRoot(importRequest))));
		}
		assertEquals(packBeforeImport, snapshot(directory.resolve("pack")), "fresh import must preserve the selected pack");
		assertFalse(Files.exists(preflight.worldRoot()), "fresh import must leave the preflight target untouched");
	}

	@Test
	void bundlePreflightReadsEachFrameOnceAcrossOverlappingGeometryWindows(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("preflight-world"));
		int length = 10 * GeodesicOwnershipStore.PAGE_BLOCKS;
		int secondZ = 160;
		var scope = new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(SEED, IslandDomainFingerprint.from(request.preset()),
			0, 0, (x, z, sample) -> {
				int land = x >= 0 && x <= length && (z == 0 || z == secondZ) ? 1 : 0;
				sample.set(land, land, 0.5F, 0.5F, 0, 0);
			}));
		// The sourced and fine-only strips have independent owners and share more than eight guard pages.
		var first = new CanonicalRepositoryFiles.Geometry(scope.resolveContaining(0, 0).orElseThrow(), scope.ownershipAt(0, 0).orElseThrow());
		var second = new CanonicalRepositoryFiles.Geometry(scope.resolveContaining(0, secondZ).orElseThrow(), scope.ownershipAt(0, secondZ).orElseThrow());
		assertNotEquals(first.descriptor().id(), second.descriptor().id());
		var bundle = exportPair(directory, FluvialTransportIdentities.active(request), first, second);
		var metadata = readBundleMetadata(bundle);
		assertEquals(Set.of(first.ownership().key(), second.ownership().key()), metadata.canonical().geometry().keySet());
		var payloads = new HashSet<>(metadata.canonical().geometry().keySet());
		for (var island : metadata.manifest().islands()) {
			payloads.add(island.raster().key());
			payloads.add(island.vectors().key());
		}
		long payloadBytes = 0;
		for (var key : payloads) {
			payloadBytes += Files.size(bundle.directory().resolve(key.fileName()));
		}
		class Progress implements WorldFluvialRepositoryLoader.BundleCheckProgress {
			long total;
			long verified;
			long read;

			@Override
			public void started(WorldFluvialRepositoryLoader.BundleHeader header) {
				this.total = header.payloadBytes();
			}

			@Override
			public void bytes(long verified) {
				assertTrue(verified >= this.verified && verified <= this.total, "progress must stay within the payload budget");
				assertEquals(this.read, verified, "every payload byte counts on its single read");
				this.verified = verified;
			}

			@Override
			public void bytesRead(long read) {
				this.read = read;
			}
		}
		var progress = new Progress();
		var opens = new HashMap<String, Integer>();
		var before = snapshot(directory);
		loader(name -> {
			opens.merge(name, 1, Integer::sum);
			return Files.newInputStream(bundle.directory().resolve(name));
		}).verifyBundle(request, progress);
		Set<String> expected = new HashSet<>(Set.of(WorldFluvialBinding.FILE_NAME, metadata.manifest().key().fileName(), CanonicalLandmassFile.FILE_NAME));
		for (var key : payloads) expected.add(key.fileName());
		assertEquals(expected, opens.keySet());
		assertTrue(opens.values().stream().allMatch(count -> count == 1), "each bundle frame must be opened once by preflight: " + opens);
		assertEquals(payloadBytes, progress.total);
		assertEquals(payloadBytes, progress.verified, "single-read preflight must fill the progress bar");
		assertEquals(payloadBytes, progress.read, "single-read preflight must read exactly the payload budget");
		assertEquals(before, snapshot(directory), "preflight must not write files");
	}

	@ParameterizedTest
	@EnumSource(value = FastMode.class, names = { "FAST", "STANDARD" })
	void explorationChoiceKeepsPreparedRiversAndSurvivesLaterEdits(FastMode choice, @TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		request.preset().fluvialErosion().worldPolicy = FluvialWorldPolicy.FOLLOWS_EXPLORATION;
		request.preset().fluvialErosion().exploreInFull = choice == FastMode.STANDARD;
		var identity = FluvialTransportIdentities.active(request);
		var dedicated = new FluvialOverlayRequest(request.worldRoot(), ResourceManager.Empty.INSTANCE, DIMENSION, SEED,
			request.preset(), TestContexts.noise(request.preset()));
		assertTrue(WorldFluvialRepositoryLoader.needsSpawnPreparation(dedicated, storeRoot(request)));
		var bundle = export(directory, request, identity, OWNED_BOX);
		var prepared = readBundleMetadata(bundle).manifest().islands().getFirst();
		loader(bundle).verify(request);
		assertFalse(WorldFluvialRepositoryLoader.needsSpawnPreparation(dedicated, storeRoot(request)));
		var store = openStore(request, identity);
		assertFalse(request.preset().fluvialErosion().fastMode);
		assertEquals(choice, store.settings().fastMode());
		assertEquals(choice == FastMode.FAST, store.settings().effectiveFastMode(false));
		var spawn = store.seeded().getFirst();
		assertEquals(ComputationProfile.STANDARD, spawn.profile());
		assertEquals(prepared.raster().key(), spawn.storedForm().raster());
		assertEquals(prepared.vectors().key(), spawn.storedForm().vectors());
		assertEquals(prepared.storedFormHash(), spawn.storedForm().storedFormHash());

		// A saved PRESET omits the fastMode line, as do older settings files.
		store.saveSettings(store.settings().withFastMode(FastMode.PRESET));
		forbiddenBundle("restart must leave the world setting alone").verify(request);
		var reopened = openStore(request, identity);
		assertEquals(FastMode.PRESET, reopened.settings().fastMode());
		assertFalse(reopened.settings().effectiveFastMode(false));
	}

	@Test
	void fixedDedicatedWorldWithoutABundlePreparesOnlySpawnInTheChosenMode(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var preset = request.preset();
		preset.fluvialErosion().maximumComputedIslands = 4;
		var dedicated = new FluvialOverlayRequest(request.worldRoot(), ResourceManager.Empty.INSTANCE, DIMENSION, SEED, preset, TestContexts.noise(preset));
		assertTrue(WorldFluvialRepositoryLoader.needsSpawnPreparation(dedicated, storeRoot(request)));
		for (boolean quick : new boolean[] {false, true}) {
			preset.fluvialErosion().fastMode = quick;
			var spawn = WorldFluvialBundleExporter.spawnRequest(dedicated);
			var settings = spawn.preset().fluvialErosion();
			assertEquals(FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, settings.worldPolicy);
			assertEquals(quick, settings.fastMode);
			assertEquals(1, settings.maximumComputedIslands);
			assertEquals(4, preset.fluvialErosion().maximumComputedIslands);
			var identity = FluvialTransportIdentities.active(dedicated);
			assertEquals(identity.terrain(), spawn.inputFingerprint());
			assertEquals(identity.shaping(), spawn.settingsFingerprint());
		}
	}

	@Test
	void savedPreflightPassesItsVectorCheckToOnlyTheNextOpen(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		request.preset().fluvialErosion().worldPolicy = FluvialWorldPolicy.FOLLOWS_EXPLORATION;
		var bundle = export(directory, request, FluvialTransportIdentities.active(request), OWNED_BOX);
		loader(bundle).verify(request);
		var log = new ArrayList<String>();
		var saved = new WorldFluvialRepositoryLoader(ignored -> fail("must not reimport"), 2, log::add, ignored -> {});
		var live = new FluvialOverlayRequest(request.worldRoot(), ResourceManager.Empty.INSTANCE, DIMENSION, SEED,
			request.preset(), TestContexts.noise(request.preset()));
		saved.verify(live);
		try (var session = saved.open(live).session()) {
			assertTrue(log.stream().anyMatch(s -> s.endsWith("reusedVectorChecks=1")), log::toString);
		}
		log.clear();
		try (var session = saved.open(live).session()) {
			assertTrue(log.stream().noneMatch(s -> s.contains("reusedVectorChecks")));
		}
	}

	@Test
	void savedPreflightCannotHideACorruptVectorWithTheSameLengthAndTime(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		request.preset().fluvialErosion().worldPolicy = FluvialWorldPolicy.FOLLOWS_EXPLORATION;
		var bundle = export(directory, request, FluvialTransportIdentities.active(request), OWNED_BOX);
		loader(bundle).verify(request);
		var saved = forbiddenBundle("a changed store must not reimport");
		var live = new FluvialOverlayRequest(request.worldRoot(), ResourceManager.Empty.INSTANCE, DIMENSION, SEED,
			request.preset(), TestContexts.noise(request.preset()));
		saved.verify(live);
		String name = readBundleMetadata(bundle).manifest().islands().getFirst().vectors().key().fileName();
		var path = LandmassStore.directory(storeRoot(request)).resolve(name);
		var stamp = Files.getLastModifiedTime(path);
		byte[] bytes = Files.readAllBytes(path);
		bytes[bytes.length - 1] ^= 1;
		Files.write(path, bytes);
		Files.setLastModifiedTime(path, stamp);
		var before = snapshot(directory);
		var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> saved.open(live));
		assertEquals(Reason.CORRUPT, failure.reason());
		assertTrue(failure.getMessage().contains(name), failure::getMessage);
		assertEquals(before, snapshot(directory));
	}

	@Test
	void fixedImportUsesOnlySeededCoverageAndRestartNeverConsultsTheBundle(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var identity = FluvialTransportIdentities.active(request);
		var bundle = export(directory, request, identity, OWNED_BOX);
		// A registry is available so choosing a fixed overlay exercises policy, independently of the read-only request path.
		var active = new FluvialOverlayRequest(request.worldRoot(), null, DIMENSION, SEED, request.preset(), TestContexts.noise(request.preset()));
		var loaded = loader(bundle).open(active);
		try (var session = assertInstanceOf(FluvialWorldSession.class, loaded.session())) {
			assertFalse(WorldFluvialRepositoryLoader.needsSpawnPreparation(active, storeRoot(request)));
			assertEquals(FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, session.policy());
			assertEquals(FastMode.PRESET, session.store().settings().fastMode());
			assertEquals(identity, session.store().world().seal().identity());
			var entry = session.store().seeded().getFirst();
			assertEquals(List.of(bundle.domainId()), session.store().seeded().stream().map(LandmassEntry::domainId).toList());
			assertEquals(OWNED_BOX, entry.ownedBox());
			assertTrue(Files.isRegularFile(WorldInitializationReceipt.path(storeRoot(request))));
			assertInstanceOf(RealisticFluvialOverlay.class, loaded.overlay(), "fixed policy must bypass the exploration overlay with a noise registry present");
			assertTrue(loaded.overlay().owns(0, 0), "the imported raster owns its prepared center");
			var legacy = new Cell().reset();
			legacy.height = 0.5F;
			legacy.riverMask = 0.35F;
			assertFalse(loaded.overlay().owns(OUTSIDE_X, 0), "the point inside the lattice is outside the advertised coverage");
			assertFalse(loaded.overlay().intersects(OUTSIDE_X, 0, OUTSIDE_X, 0));
			loaded.overlay().mark(legacy, OUTSIDE_X, 0);
			assertFalse(loaded.overlay().compose(legacy, OUTSIDE_X, 0));
			assertEquals(0.5F, legacy.height);
			assertEquals(0.35F, legacy.riverMask);
			assertTrue(session.store().explored().isEmpty(), "fixed coverage lookups must create no exploration entries");
		}

		var restart = forbiddenBundle("restart must use the committed store without consulting the datapack");
		restart.verify(active);
		var reopened = restart.load(active);
		try {
			assertTrue(reopened.owns(0, 0));
			assertFalse(reopened.owns(OUTSIDE_X, 0));
		} finally {
			reopened.release();
		}
	}

	@Test
	void interruptedReceiptPublicationResumesWithoutTheBundle(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var bundle = export(directory, request, FluvialTransportIdentities.active(request), OWNED_BOX);
		var exhausted = new OutOfMemoryError();
		var first = new WorldFluvialRepositoryLoader(ignored -> name -> Files.newInputStream(bundle.directory().resolve(name)), 2,
			ignored -> {}, ignored -> {}, new CommittedReads() {
				@Override
				public void proof(Path root, LandmassStore store) throws IOException, FluvialOverlayUnavailableException {
					CommittedReads.super.proof(root, store);
					throw exhausted;
				}
			});
		assertMemoryFailure(exhausted, () -> first.verify(request));
		Path root = storeRoot(request);
		Path pending = WorldInitializationReceipt.pendingPath(root);
		assertFalse(WorldInitializationReceipt.exists(root));
		byte[] expected = Files.readAllBytes(pending);
		var before = snapshot(directory);
		var cancelled = new CancellationException();
		var stopped = new WorldFluvialRepositoryLoader(ignored -> fail("must not reimport"), 2, ignored -> {}, ignored -> {}, new CommittedReads() {
			@Override
			public void proof(Path root, LandmassStore store) {
				throw cancelled;
			}
		});
		assertSame(cancelled, assertThrows(CancellationException.class, () -> stopped.verify(request)));
		assertEquals(before, snapshot(directory), "no publication until the committed proof passes");

		var restart = forbiddenBundle("resume from the verified store without consulting the original pack");
		var layout = snapshot(LandmassStore.directory(root));
		restart.verify(request);
		assertFalse(Files.exists(pending));
		assertArrayEquals(expected, Files.readAllBytes(WorldInitializationReceipt.path(root)));
		assertEquals(layout, snapshot(LandmassStore.directory(root)));
	}

	@Test
	void missingOrDamagedReceiptsAreNeverRegenerated(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var bundle = export(directory, request, FluvialTransportIdentities.active(request), OWNED_BOX);
		loader(bundle).verify(request);
		Path root = storeRoot(request);
		Path receipt = WorldInitializationReceipt.path(root);
		Path pending = WorldInitializationReceipt.pendingPath(root);
		Path saved = Files.move(receipt, directory.resolve("saved-receipt"));
		assertReceiptRefused(directory, request);
		byte[] damaged = Files.readAllBytes(saved);
		damaged[damaged.length - 1] ^= 1;
		Files.write(pending, damaged, StandardOpenOption.CREATE_NEW);
		assertReceiptRefused(directory, request);
		Files.move(pending, receipt);
		Files.move(saved, pending);
		assertReceiptRefused(directory, request);
	}

	private static void assertReceiptRefused(Path directory, FluvialOverlayRequest request) throws IOException {
		var before = snapshot(directory);
		var restart = forbiddenBundle("missing or invalid receipts cannot authorize reimport");
		var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> restart.verify(request));
		assertEquals(Reason.CORRUPT, failure.reason(), failure::getMessage);
		assertEquals(before, snapshot(directory));
	}

	@Test
	void independentInitializationReceiptRefusesReimportAfterTheCommittedStoreIsLost(@TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var bundle = export(directory, request, FluvialTransportIdentities.active(request), OWNED_BOX);
		loader(bundle).verify(request);
		Path root = storeRoot(request);
		Path receipt = WorldInitializationReceipt.path(root);
		byte[] originalReceipt = Files.readAllBytes(receipt);
		Path displaced = Files.move(root, directory.resolve("displaced-store"));
		assertTrue(Files.isDirectory(displaced));
		assertTrue(Files.isRegularFile(receipt), "the receipt must survive independently of the committed store directory");

		var restart = forbiddenBundle("an initialized world with missing coverage must not consult a replacement datapack");
		var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> restart.verify(request),
			"a retained initialization receipt must refuse reimport after loss of the committed store");
		assertEquals(Reason.CORRUPT, failure.reason(), failure::getMessage);
		assertTrue(failure.getMessage().contains("the initialized landscape store is missing"), failure::getMessage);
		assertFalse(Files.exists(root));
		assertTrue(Arrays.equals(originalReceipt, Files.readAllBytes(receipt)), "the failed restart must preserve initialization evidence");
	}

	@ParameterizedTest
	@EnumSource(value = FastMode.class, names = { "PRESET", "STANDARD" })
	void mixedReadySnapshotInstallsByteIdenticalCoverageThroughBothLoadersWithoutSolving(FastMode futureMode, @TempDir Path directory) throws Exception {
		var exploredProfile = futureMode == FastMode.PRESET ? ComputationProfile.STANDARD : ComputationProfile.FAST;
		var source = request(directory.resolve("source-world"));
		source.preset().fluvialErosion().worldPolicy = FluvialWorldPolicy.FOLLOWS_EXPLORATION;
		source.preset().fluvialErosion().fastMode = true;
		source.preset().fluvialErosion().exploreInFull = futureMode == FastMode.STANDARD;
		var identity = FluvialTransportIdentities.active(source);
		var editor = export(directory.resolve("editor"), source, identity, OWNED_BOX);
		loader(editor).verify(source);
		var store = openStore(source, identity);
		assertEquals(futureMode == FastMode.STANDARD ? FastMode.STANDARD : FastMode.FAST, store.settings().fastMode());
		assertEquals(futureMode != FastMode.STANDARD, store.settings().effectiveFastMode(true));
		store.saveSettings(store.settings().withFastMode(futureMode));
		var geometry = geometry(source, EXPLORED_X);
		var descriptor = geometry.descriptor();
		String exploredId = descriptor.id().value();
		var artifacts = HydrologyArtifactStore.at(store.directory(), LandmassStore.LIMITS, HydrologyArtifactCodecs.production(),
			CompressionCodec.NONE, HydrologyArtifactStore.Mode.WORLD);
		List<ArtifactKey> geometryKeys;
		try (var publisher = new GeodesicOwnershipStore(artifacts, store.world().identityKey(), SEED,
			IslandDomainFingerprint.from(source.preset()))) {
			geometryKeys = List.of(publisher.publish(geometry.ownership()));
		}
		var stored = portableFactsForm(identity.seaLevel());
		var rills = RillPlan.of(List.of(new RillPlan.Column(EXPLORED_X + SPACING, 0, 120, 121)));
		var details = new PreparedLandmass.Details(exploredId, FluvialQuality.FAST.nodeBudget(), true, new long[0],
			CoarseLand.of(descriptor.coarseSpacing(), descriptor.coarseLandMask()), descriptor);
		var prepared = new PreparedLandmass(details, stored, ArtifactFingerprint.parse(ContentHash.of(stored)),
			ArtifactFingerprint.hashUtf8("mixed snapshot explored input"), rills, exploredProfile);
		var explored = store.commit(prepared, geometryKeys, HydrologyParallelism.direct(), () -> false).entry();
		assertEquals(LandmassEntry.Origin.EXPLORED, explored.origin());
		assertEquals(exploredProfile, explored.profile());
		var receipt = LandmassCommitReceipt.read(store.directory(), exploredId, store.world().identityKey());
		assertNotNull(receipt, "sealed READY commit must publish an independent explored receipt");
		receipt.requireEntry(explored);
		assertEquals(geometryKeys, receipt.geometry().stream().map(WorldFluvialManifestV4.EnvelopeRef::key).toList());

		var snapshot = WorldExportSnapshots.capture(store, ExportSelection.all());
		var ids = List.of(editor.domainId(), exploredId);
		assertEquals(futureMode, snapshot.fastMode());
		assertEquals(ComputationProfile.STANDARD, snapshot.prepared().get(editor.domainId()).profile());
		assertEquals(exploredProfile, snapshot.prepared().get(exploredId).profile());
		assertEquals(1, snapshot.baseCount(), "the editor island remains the first and only base member");
		assertEquals(ids, snapshot.islands().stream().map(WorldFluvialManifestV4.Island::domainId).toList(),
			"all READY coverage includes both the editor island and the receipt-backed explored island");
		var baseOnly = WorldExportSnapshots.capture(store, ExportSelection.explored(Set.of()));
		assertEquals(List.of(editor.domainId()), baseOnly.islands().stream().map(WorldFluvialManifestV4.Island::domainId).toList(),
			"an explicit empty explored subset must retain the imported base");
		var selected = WorldExportSnapshots.capture(store, ExportSelection.explored(Set.of(exploredId)));
		assertEquals(snapshot.islands(), selected.islands(), "the chosen explored island must join the imported base");
		ExportResult.Published published;
		try (var export = new HydrologyDatapackExport(source.worldRoot(), source.preset(),
			selection -> WorldExportSnapshots.capture(store, selection), Runnable::run, new FixturePackOperations())) {
			published = assertInstanceOf(ExportResult.Published.class,
				export.export(ExportSelection.all(), RegistryAccess.EMPTY).toCompletableFuture().join());
		}
		assertEquals(2, published.readyIslands());
		assertEquals(source.worldRoot().resolve("exports/reterraforged"), published.output().getParent());
		assertPackedSnapshot(directory, source, snapshot, published, ids, stored.adaptiveFacts(), rills);

		Path receiptPath = LandmassCommitReceipt.path(store.directory(), exploredId);
		byte[] receiptBytes = Files.readAllBytes(receiptPath);
		var restart = forbiddenBundle("missing committed explored coverage must not consult the original editor pack");
		Path geometryFile = store.directory().resolve(geometryKeys.getFirst().fileName());
		Path movedGeometry = directory.resolve("displaced-explored-geometry");
		Files.move(geometryFile, movedGeometry);
		var missingGeometry = assertThrows(FluvialOverlayUnavailableException.class, () -> restart.verify(source),
			"a missing committed geometry must refuse before the ownership cache can rebuild it");
		assertEquals(Reason.CORRUPT, missingGeometry.reason(), missingGeometry::getMessage);
		assertArrayEquals(receiptBytes, Files.readAllBytes(receiptPath));
		assertFalse(Files.exists(geometryFile), "restart must preserve the missing geometry evidence");
		Files.move(movedGeometry, geometryFile);

		Files.move(store.directory().resolve(explored.fileName()), directory.resolve("displaced-explored-entry"));
		var missing = assertThrows(FluvialOverlayUnavailableException.class, () -> restart.verify(source),
			"an explored receipt must prevent a missing committed READY entry from becoming unprepared terrain");
		assertEquals(Reason.CORRUPT, missing.reason(), missing::getMessage);
		assertTrue(missing.getMessage().contains("a committed coverage receipt has no unique explored entry: " + receiptPath.getFileName()),
			missing::getMessage);
		assertArrayEquals(receiptBytes, Files.readAllBytes(receiptPath));
	}

	private static void assertPackedSnapshot(Path directory, FluvialOverlayRequest source, WorldExportSnapshot snapshot,
		ExportResult.Published published, List<String> ids, AdaptiveFacts exploredFacts, RillPlan rills) throws Exception {
		var identity = snapshot.identity();
		var binding = WorldFluvialBundleVerifier.requireZip(published.output(), SEED, DIMENSION, identity.terrain(), identity.shaping());
		var location = new PackLocationInfo("mixed-ready", Component.literal("Mixed ready"), PackSource.WORLD, Optional.empty());
		var supplier = new FilePackResources.FileResourcesSupplier(published.output());
		try (var zip = new ZipFile(published.output().toFile());
			var resources = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(supplier.openPrimary(location)))) {
			WorldFluvialRepositoryLoader.BundleSource bundle = name -> packedArtifact(zip, name);
			var transported = WorldFluvialBundleVerifier.readV4(null, binding, bundle::open,
				HydrologyArtifactCodecs.production(), LandmassStore.LIMITS);
			assertEquals(WorldFluvialManifestV4.Source.WORLD_SNAPSHOT, transported.manifest().source());
			assertEquals(SEED, transported.manifest().identity().seed());
			assertEquals(1, transported.manifest().baseCount());
			assertEquals(snapshot.islands(), transported.manifest().islands());
			assertEquals(ids.getFirst(), transported.manifest().spawnDomainId());
			assertEquals(snapshot.fastMode(), transported.canonical().fastMode());
			assertEquals(snapshot.capturedGeometry(), transported.canonical().geometry());
			for (String id : ids) {
				assertEquals(snapshot.prepared().get(id).profile(), transported.canonical().prepared().get(id).profile());
			}
			try (var input = bundle.open(CanonicalLandmassFile.FILE_NAME)) {
				if (snapshot.fastMode() == FastMode.PRESET) {
					preFastReaderHeader(input);
				} else {
					var unsupported = assertThrows(UnsupportedArtifactVersionException.class, () -> preFastReaderHeader(input));
					assertEquals("format", unsupported.layer());
					assertEquals(5, unsupported.foundVersion());
					assertEquals(4, unsupported.supportedVersion());
				}
			}
			var presetEntry = zip.getEntry("data/reterraforged/worldgen/preset/preset.json");
			assertNotNull(presetEntry);
			try (var reader = new InputStreamReader(zip.getInputStream(presetEntry), StandardCharsets.UTF_8)) {
				var stagedPreset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
				assertTrue(stagedPreset.fluvialErosion().fastMode, "the preset still carries its FAST preference");
			}

			var local = new FluvialOverlayRequest(directory.resolve("local-world"), null, DIMENSION, SEED, source.preset());
			var preflight = new WorldFluvialRepositoryLoader(ignored -> bundle, 2, ignored -> {}, ignored -> {});
			preflight.verify(local);
			var localStore = openStore(local, identity);
			var localOverlay = preflight.load(local);
			try {
				assertTrue(localOverlay.owns(0, 0));
				assertTrue(localOverlay.owns(EXPLORED_X, 0));
				assertSnapshotInstalled(snapshot, bundle, localStore);
				var entry = localStore.seeded().getLast();
				try (var opened = localStore.open(entry, 2)) {
					assertEquals(exploredFacts.blockFacts().column(EXPLORED_X, 0), opened.island().reader().exactColumn(EXPLORED_X, 0));
					assertEquals(rills, opened.island().rills());
				}
				var artifacts = HydrologyArtifactStore.at(localStore.directory(), LandmassStore.LIMITS, HydrologyArtifactCodecs.production(),
					CompressionCodec.NONE, HydrologyArtifactStore.Mode.WORLD);
				var decoded = StoredFormFiles.read(artifacts, LandmassStore.LIMITS, entry.storedForm().raster(), entry.storedForm().vectors());
				assertArrayEquals(exploredFacts.encode(), decoded.adaptiveFacts().encode());
				assertEquals(exploredFacts.landformFacts().treads(), decoded.adaptiveFacts().landformFacts().treads());
			} finally {
				localOverlay.release();
			}
			localStore.saveSettings(localStore.settings().withFastMode(FastMode.FAST));
			var reopenedOverlay = forbiddenBundle("an imported world keeps its current future mode without reading the original datapack").load(local);
			try {
				var reopened = openStore(local, identity);
				assertEquals(FastMode.FAST, reopened.settings().fastMode());
				var reexported = WorldExportSnapshots.capture(reopened, ExportSelection.all());
				assertEquals(FastMode.FAST, reexported.fastMode());
				assertEquals(snapshot.islands(), reexported.islands());
				for (String id : ids) assertEquals(snapshot.prepared().get(id).profile(), reexported.prepared().get(id).profile());
			} finally {
				reopenedOverlay.release();
			}

			var dedicated = new FluvialOverlayRequest(directory.resolve("dedicated-world"), resources, DIMENSION, SEED,
				source.preset(), TestContexts.noise(source.preset()));
			assertFalse(WorldFluvialRepositoryLoader.needsSpawnPreparation(dedicated, storeRoot(dedicated)));
			var loaded = WorldFluvialRepositoryLoader.standard().open(dedicated);
			try (var session = assertInstanceOf(ExploredLandscape.class, loaded.session())) {
				assertSnapshotInstalled(snapshot, bundle, session.store());
				var overlay = session.overlay();
				assertTrue(overlay.owns(0, 0), "runtime recalls the editor member from committed coverage");
				assertTrue(overlay.owns(EXPLORED_X, 0), "runtime recalls the explored member from committed coverage");
				assertEquals(ids.stream().sorted().toList(), overlay.landmasses().stream().map(landmass -> landmass.id()).sorted().toList());
				assertTrue(overlay.landmasses().stream().allMatch(landmass -> landmass.kept().recalled()));
				assertEquals(0, overlay.stats().maxComputing(), "imported READY members must never enter the solve lane");
				assertEquals(0L, assertInstanceOf(CanonicalLandmassSource.class, overlay.source()).geodesicBuilds());
				assertTrue(session.store().explored().isEmpty(), "neither snapshot member may be recomputed as a new explored entry");
			}
		}
	}

	/** The canonical metadata header check used by the reader before computation profiles were introduced. */
	private static void preFastReaderHeader(InputStream source) throws IOException {
		var input = new DataInputStream(source);
		if (input.readInt() != 0x46574349) throw new IOException("Not canonical landmass metadata");
		int version = input.readInt();
		if (version != 4) throw new UnsupportedArtifactVersionException("Canonical landmass metadata", "format", version, 4);
	}

	private static InputStream packedArtifact(ZipFile zip, String name) throws IOException {
		var entry = zip.getEntry(WorldFluvialBinding.BUNDLE_DIRECTORY + "/" + name);
		if (entry == null) throw new IOException("Missing fixture artifact " + name);
		return zip.getInputStream(entry);
	}

	private static final class FixturePackOperations implements HydrologyDatapackExport.PackOperations {
		@Override
		public FluvialTransportIdentities.StagedPreset stagePreset(Preset preset, RegistryAccess registries, Path staging,
			Path pack, FluvialTransportIdentity identity) throws IOException {
			Path presetFile = pack.resolve("data/reterraforged/worldgen/preset/preset.json");
			Files.createDirectories(presetFile.getParent());
			Files.writeString(presetFile, Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow().toString());
			Files.writeString(pack.resolve("pack.mcmeta"), "{\"pack\":{\"pack_format\":48,\"description\":\"Mixed READY fixture\"}}");
			var noises = TestContexts.noise(preset);
			for (var key : List.of(PresetTerrainTypeNoise.GROUND, PresetClimateNoise.BIOME_EDGE_SHAPE)) {
				var name = key.location();
				Path resource = pack.resolve("data").resolve(name.getNamespace()).resolve("worldgen/noise").resolve(name.getPath() + ".json");
				Files.createDirectories(resource.getParent());
				Files.writeString(resource, Noise.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, noises.getOrThrow(key).value()).getOrThrow().toString());
			}
			return FluvialTransportIdentities.staged(pack, identity.seed(), identity.dimension());
		}

		@Override
		public ArtifactFingerprint addBundle(Path pack, WorldExportSnapshot snapshot) throws IOException {
			return WorldFluvialBundleExporter.exportSnapshot(pack, snapshot).manifestKey().fingerprint();
		}

		@Override
		public void verifyBundle(Path zip, FluvialTransportIdentity identity, ArtifactFingerprint manifest) throws IOException {
			var verified = WorldFluvialBundleVerifier.requireZip(zip, identity.seed(), identity.dimension(), identity.terrain(), identity.shaping());
			assertEquals(identity, verified.transportIdentity());
			assertEquals(manifest, verified.manifestKey().fingerprint());
		}
	}

	private static LandmassStore openStore(FluvialOverlayRequest request, FluvialTransportIdentity identity) throws FluvialOverlayUnavailableException {
		return LandmassStore.openSealed(storeRoot(request), FluvialRepository.Identity.of(request.preset(), request.seed()),
			IslandDomainFingerprint.from(request.preset()), identity, ignored -> {});
	}

	private static void assertSnapshotInstalled(WorldExportSnapshot snapshot, WorldFluvialRepositoryLoader.BundleSource bundle,
		LandmassStore installed) throws IOException {
		var entries = installed.seeded();
		assertEquals(snapshot.islands().stream().map(WorldFluvialManifestV4.Island::domainId).toList(),
			entries.stream().map(LandmassEntry::domainId).toList());
		assertEquals(snapshot.identity(), installed.world().seal().identity());
		assertEquals(snapshot.fastMode() == FastMode.PRESET ? FastMode.FAST : snapshot.fastMode(), installed.settings().fastMode());
		assertEquals(snapshot.fastMode() != FastMode.STANDARD, installed.settings().effectiveFastMode(true));
		var descriptorCodec = new DomainArtifactSerializer();
		for (int index = 0; index < entries.size(); index++) {
			var entry = entries.get(index);
			var island = snapshot.islands().get(index);
			var canonical = snapshot.prepared().get(island.domainId());
			assertEquals(LandmassEntry.Origin.SEEDED, entry.origin());
			assertEquals(canonical.profile(), entry.profile());
			assertEquals(island.nodeBudget(), entry.nodeBudget());
			assertEquals(island.lattice(), entry.lattice());
			assertEquals(island.ownedBox(), entry.ownedBox());
			assertEquals(island.storedFormHash(), entry.storedForm().storedFormHash());
			assertEquals(island.raster().key(), entry.storedForm().raster());
			assertEquals(island.vectors().key(), entry.storedForm().vectors());
			assertArrayEquals(descriptorCodec.serialize(canonical.descriptor()), descriptorCodec.serialize(entry.descriptor()));
			var keys = new ArrayList<ArtifactKey>(canonical.geometryKeys());
			keys.add(island.raster().key());
			keys.add(island.vectors().key());
			if (island.rills() != null) keys.add(island.rills().key());
			for (var key : keys) {
				String file = key.fileName();
				byte[] original = Files.readAllBytes(snapshot.artifacts().directory().resolve(file));
				try (var input = bundle.open(file)) {
					assertArrayEquals(original, input.readAllBytes(), "export changed READY artifact bytes for " + file);
				}
				assertArrayEquals(original, Files.readAllBytes(installed.directory().resolve(file)), "import changed READY artifact bytes for " + file);
			}
		}
	}

	private static FluvialOverlayRequest request(Path world) {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
		return new FluvialOverlayRequest(world, null, DIMENSION, SEED, preset);
	}

	private static FluvialOverlayUnavailableException assertBundleRefused(Path directory, FluvialOverlayRequest request, Bundle bundle,
		Reason reason, String preflightAssertion) throws IOException {
		var before = snapshot(directory);
		var preflight = assertThrows(FluvialOverlayUnavailableException.class, () -> loader(bundle).verifyBundle(request), preflightAssertion);
		assertEquals(reason, preflight.reason(), preflight::getMessage);
		assertEquals(before, snapshot(directory), "refused preflight must leave the target world, pack and fixture directory unchanged");

		var imported = assertThrows(FluvialOverlayUnavailableException.class, () -> loader(bundle).open(request),
			"fresh import must refuse the same sealed bundle");
		assertEquals(reason, imported.reason(), imported::getMessage);
		assertEquals(preflight.getMessage(), imported.getMessage());
		assertEquals(preflight.versionDirection(), imported.versionDirection());
		if (reason == Reason.CORRUPT) {
			assertNotNull(preflight.getCause(), "a corrupt bundle must retain the payload failure");
			assertNotNull(imported.getCause(), "a refused import must retain the payload failure");
			assertEquals(preflight.getCause().getMessage(), imported.getCause().getMessage());
		}
		assertEquals(before, snapshot(directory), "refused fresh import must leave the fixture directory unchanged");
		return preflight;
	}

	private static Map<Path, FixturePath> snapshot(Path directory) throws IOException {
		var snapshot = new HashMap<Path, FixturePath>();
		try (var paths = Files.walk(directory)) {
			for (Path path : paths.toList()) {
				var content = Files.isRegularFile(path) ? ArtifactFingerprint.hash(Files.readAllBytes(path)) : null;
				snapshot.put(directory.relativize(path), new FixturePath(content, Files.getLastModifiedTime(path)));
			}
		}
		return snapshot;
	}

	private static WorldFluvialBundleVerifier.VerifiedV4 readBundleMetadata(Bundle bundle) throws IOException {
		Path directory = bundle.directory();
		var binding = WorldFluvialBinding.deserializeCurrent(Files.readAllBytes(directory.resolve(WorldFluvialBinding.FILE_NAME)));
		Set<String> names;
		try (var files = Files.list(directory)) {
			names = files.map(path -> path.getFileName().toString()).collect(Collectors.toSet());
		}
		return WorldFluvialBundleVerifier.readV4(names, binding, name -> Files.newInputStream(directory.resolve(name)),
			HydrologyArtifactCodecs.production(), LandmassStore.LIMITS);
	}

	private static Bundle futureGeometryBundle(Path directory, Bundle current) throws IOException {
		var proof = readBundleMetadata(current);
		var manifest = proof.manifest();
		var codecs = HydrologyArtifactCodecs.production();
		var key = proof.canonical().geometry().keySet().iterator().next();
		var decoded = new ByteArrayOutputStream();
		try (var input = Files.newInputStream(current.directory().resolve(key.fileName()))) {
			ArtifactStreams.verify(input, key, codecs, LandmassStore.LIMITS, decoded);
		}
		// The geometry payload starts with its magic and format version. Replace the version and re-seal the transport.
		int versionOffset = ArtifactStreams.HEADER_BYTES + Integer.BYTES;
		var frame = ByteBuffer.allocate(ArtifactStreams.HEADER_BYTES + decoded.size());
		frame.position(ArtifactStreams.HEADER_BYTES).put(decoded.toByteArray());
		frame.putInt(versionOffset, frame.getInt(versionOffset) + 1);
		Files.createDirectories(directory);
		Path geometry = Files.write(directory.resolve(key.fileName()), frame.array());
		try (var channel = FileChannel.open(geometry, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
			ArtifactStreams.finishUncompressed(channel, key, LandmassStore.LIMITS);
		}
		var ref = WorldFluvialManifestV4.EnvelopeRef.of(ArtifactStreams.verify(geometry, key, codecs, LandmassStore.LIMITS));
		var island = manifest.islands().getFirst();
		for (var member : List.of(island.raster().key(), island.vectors().key())) {
			Files.copy(current.directory().resolve(member.fileName()), directory.resolve(member.fileName()));
		}
		ArtifactFingerprint canonicalHash;
		try (var output = Files.newOutputStream(directory.resolve(CanonicalLandmassFile.FILE_NAME))) {
			canonicalHash = CanonicalLandmassFile.writeV4(output, manifest.identity(), manifest.islands(), proof.canonical().prepared(), Map.of(key, ref));
		}
		var future = new WorldFluvialManifestV4(manifest.identity(), manifest.source(), manifest.baseCount(), canonicalHash, manifest.islands());
		var store = HydrologyArtifactStore.at(directory, ArtifactLimits.PREVIEW, codecs, CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.PREVIEW);
		store.write(future.key(), future, WorldFluvialManifestV4.serializer(future.key()));
		Files.write(directory.resolve(WorldFluvialBinding.FILE_NAME), WorldFluvialBinding.from(future).serialize());
		return new Bundle(directory, current.domainId());
	}

	private static Bundle export(Path directory, FluvialOverlayRequest request, FluvialTransportIdentity identity, LandmassEntry.OwnedBox box)
		throws IOException {
		return export(directory, identity, box, geometry(request, 0), null);
	}

	private static Bundle export(Path directory, FluvialTransportIdentity identity, LandmassEntry.OwnedBox box,
		CanonicalRepositoryFiles.Geometry geometry, @Nullable RillPlan rills) throws IOException {
		var preview = preview(directory);
		var prepared = new HashMap<String, CanonicalLandmassFile.Prepared>();
		var island = stageIsland(preview, identity, geometry, 0, 0, box, rills, prepared);
		Path pack = directory.resolve("pack");
		WorldFluvialBundleExporter.exportV4(pack, preview, identity, WorldFluvialManifestV4.Source.EDITOR, 1, List.of(island), prepared);
		return new Bundle(pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY), island.domainId());
	}

	private static Bundle exportPair(Path directory, FluvialTransportIdentity identity, CanonicalRepositoryFiles.Geometry first,
		CanonicalRepositoryFiles.Geometry second) throws IOException {
		var preview = preview(directory);
		var prepared = new HashMap<String, CanonicalLandmassFile.Prepared>();
		int x = second.descriptor().canonicalAnchorX(), z = second.descriptor().canonicalAnchorZ();
		var box = new LandmassEntry.OwnedBox(OWNED_BOX.minX() + x, OWNED_BOX.minZ() + z, OWNED_BOX.maxX() + x, OWNED_BOX.maxZ() + z);
		var islands = List.of(stageIsland(preview, identity, first, 0, 0, OWNED_BOX, null, prepared),
			stageIsland(preview, identity, second, x, z, box, null, prepared));
		Path pack = directory.resolve("pack");
		WorldFluvialBundleExporter.exportV4(pack, preview, identity, WorldFluvialManifestV4.Source.EDITOR, islands.size(), islands, prepared);
		return new Bundle(pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY), first.descriptor().id().value());
	}

	private static HydrologyArtifactStore preview(Path directory) throws IOException {
		return new HydrologyArtifactStore(directory.resolve("preview"), ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
	}

	private static WorldFluvialManifestV4.Island stageIsland(HydrologyArtifactStore preview, FluvialTransportIdentity identity,
		CanonicalRepositoryFiles.Geometry geometry, int x, int z, LandmassEntry.OwnedBox box, @Nullable RillPlan rills,
		Map<String, CanonicalLandmassFile.Prepared> prepared) throws IOException {
		var descriptor = geometry.descriptor();
		String id = descriptor.id().value();
		int budget = FluvialQuality.DRAFT.nodeBudget();
		prepared.put(id, new CanonicalLandmassFile.Prepared(descriptor, budget, CanonicalRepositoryFiles.writeGeometry(preview, geometry)));
		var written = StoredFormFiles.write(preview, SEED, identity.terrain(), identity.shaping(), id, identity.unitsPerNormalized(),
			ArtifactFingerprint.hashUtf8("sealed import fixture input"), storedForm(identity.seaLevel(), x, z));
		ArtifactKey rillKey = rills == null ? null : RillPlanArtifact.write(preview, id, written.storedFormHash(), rills);
		return new WorldFluvialManifestV4.Island(id, new LandmassEntry.Lattice(ORIGIN + x, ORIGIN + z, NODES, NODES, SPACING), box,
			true, List.of(), budget, written.storedFormHash(),
			WorldFluvialManifestV4.EnvelopeRef.of(preview.verifyRequired(written.raster(), null)),
			WorldFluvialManifestV4.EnvelopeRef.of(preview.verifyRequired(written.vectors(), null)),
			rillKey == null ? null : WorldFluvialBundleExporter.proof(preview, rillKey));
	}

	private static StoredForm portableFactsForm(double seaLevel) throws ReflectiveOperationException {
		var base = storedForm(seaLevel, EXPLORED_X, 0);
		var column = new BlockFacts.Column(EXPLORED_X, 0, 120, 121, WetKind.RIVER, Material.BED_GRAVEL, 1, 7, false, 3,
			new BlockFacts.Section(128, 123, 8, 12), List.of(new BlockFacts.Face(0, 119, 120, Material.BED_GRAVEL, 7)),
			List.of(new BlockFacts.Layer(Material.ALLUVIAL_PLAIN, 5, 117, 119), new BlockFacts.Layer(Material.BED_GRAVEL, 7, 120, 120)));
		var tread = new LandformFacts.Tread(1, 2, 3, 1, 4, 1, List.of(new LandformFacts.TreadStation(1, 0, 123),
			new LandformFacts.TreadStation(2, 1, 124), new LandformFacts.TreadStation(3, 2, 125)));
		// Build a populated native transport fixture without opening new production factories in the frozen core.
		var withColumns = AdaptiveFacts.class.getDeclaredMethod("withBlockFacts", BlockFacts.class);
		var withLandforms = AdaptiveFacts.class.getDeclaredMethod("withLandformFacts", LandformFacts.class);
		withColumns.setAccessible(true);
		withLandforms.setAccessible(true);
		var facts = withColumns.invoke(AdaptiveFacts.EMPTY, BlockFacts.of(List.of(column)));
		facts = withLandforms.invoke(facts, LandformFacts.EMPTY.withHistoryFeatures(List.of(), List.of(tread)));
		return new StoredForm(base.header, base.tiles, base.vectors, base.captures, (AdaptiveFacts) facts);
	}

	private static CanonicalRepositoryFiles.Geometry geometry(FluvialOverlayRequest request, int centerX) {
		return geometry(request, centerX, (x, z) -> Math.abs(x - centerX) <= OWNED_RADIUS && Math.abs(z) <= OWNED_RADIUS);
	}

	private static CanonicalRepositoryFiles.Geometry geometry(FluvialOverlayRequest request, int centerX, BiPredicate<Integer, Integer> isLand) {
		var scope = new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(SEED, IslandDomainFingerprint.from(request.preset()),
			centerX, 0, (x, z, sample) -> {
				int land = isLand.test(x, z) ? 1 : 0;
				sample.set(land, land, 0.5F, 0.5F, 0, 0);
			}));
		var descriptor = scope.resolveContaining(centerX, 0).orElseThrow();
		return new CanonicalRepositoryFiles.Geometry(descriptor, scope.ownershipForDescriptor(descriptor));
	}

	private static StoredForm storedForm(double seaLevel, int centerX, int centerZ) {
		int originX = ORIGIN + centerX;
		int originZ = ORIGIN + centerZ;
		var header = new StoredForm.Header(StoredForm.VERSION, originX, originZ, SPACING, NODES, NODES, seaLevel, new ReadParameters());
		byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
		for (int z = -OWNED_RADIUS; z <= OWNED_RADIUS; z += SPACING) {
			for (int x = -OWNED_RADIUS; x <= OWNED_RADIUS; x += SPACING) {
				int row = (z - ORIGIN) / SPACING + StoredForm.APRON_LO;
				int column = (x - ORIGIN) / SPACING + StoredForm.APRON_LO;
				flags[row * StoredForm.EDGE + column] = (byte) StoredForm.OWNED;
			}
		}
		var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
		int cells = NODES * SPACING / ChannelVectors.INDEX_CELL + 1;
		float[] emptyFloats = new float[0];
		int[] emptyInts = new int[0];
		var vectors = ChannelVectors.of(new int[1], emptyFloats, emptyFloats, emptyFloats, emptyFloats, emptyFloats,
			emptyInts, emptyInts, new byte[0], emptyFloats, emptyInts, originX, originZ, cells, cells, new int[cells * cells + 1], emptyInts);
		return new StoredForm(header, new StoredForm.Tile[] {tile}, vectors);
	}

	private static Path storeRoot(FluvialOverlayRequest request) {
		return WorldFluvialRepositoryLoader.storeRoot(request.worldRoot(), DIMENSION);
	}

	private static void assertUninitialized(FluvialOverlayRequest request) throws IOException {
		Path root = storeRoot(request);
		assertFalse(Files.exists(root), "a refused import must leave no committed store");
		assertFalse(Files.exists(WorldInitializationReceipt.path(root)), "a refused import must leave no initialization receipt");
		if (Files.isDirectory(root.getParent())) {
			try (var children = Files.list(root.getParent())) {
				assertEquals(List.of(), children.toList(), "a refused import must leave no staging files");
			}
		}
	}

	static byte[] withAlternateDeflateLevel(byte[] original) {
		byte[] alternate = original.clone();
		int payloadStart = ArtifactStreams.HEADER_BYTES;
		int cmf = Byte.toUnsignedInt(alternate[payloadStart]);
		// Flip an advisory FLEVEL bit and recompute FCHECK. The DEFLATE blocks and Adler-32 stay the same.
		int flags = (Byte.toUnsignedInt(alternate[payloadStart + 1]) ^ 0x40) & 0xe0;
		int check = Math.floorMod(-((cmf << Byte.SIZE) | flags), 31);
		alternate[payloadStart + 1] = (byte) (flags | check);

		var checksum = new CRC32C();
		checksum.update(alternate, payloadStart, alternate.length - payloadStart);
		ByteBuffer.wrap(alternate).putInt(payloadStart - Integer.BYTES, (int) checksum.getValue());
		return alternate;
	}

	private static WorldFluvialRepositoryLoader loader(Bundle bundle) {
		return loader(name -> Files.newInputStream(bundle.directory().resolve(name)));
	}

	private static WorldFluvialRepositoryLoader loader(WorldFluvialRepositoryLoader.BundleSource source) {
		return new WorldFluvialRepositoryLoader(request -> source, 2, ignored -> {}, ignored -> {});
	}

	private static WorldFluvialRepositoryLoader bindingOnly(Bundle bundle, List<String> opens) {
		return new WorldFluvialRepositoryLoader(request -> name -> {
			opens.add(name);
			assertEquals(WorldFluvialBinding.FILE_NAME, name, "foreign v4 identity must be rejected before any payload read");
			return Files.newInputStream(bundle.directory().resolve(name));
		}, 2, ignored -> {}, ignored -> {});
	}

	private static WorldFluvialRepositoryLoader forbiddenBundle(String message) {
		return new WorldFluvialRepositoryLoader(request -> fail(message), 2, ignored -> {}, ignored -> {});
	}

	private record FixturePath(ArtifactFingerprint content, FileTime modified) {}

	private record Bundle(Path directory, String domainId) {}
}
