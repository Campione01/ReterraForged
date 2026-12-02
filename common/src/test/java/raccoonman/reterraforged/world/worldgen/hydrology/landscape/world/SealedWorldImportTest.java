package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.zip.CRC32C;
import java.util.zip.ZipFile;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.mojang.serialization.JsonOps;

import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import raccoonman.reterraforged.data.worldgen.preset.PresetClimateNoise;
import raccoonman.reterraforged.data.worldgen.preset.PresetTerrainTypeNoise;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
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
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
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
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PreparedLandmass;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.BindingMismatch;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CanonicalLandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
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

	@ParameterizedTest
	@EnumSource(value = ArtifactKind.class, names = { "DOMAIN", "RASTER", "VECTORS" })
	void bundlePreflightAndImportRejectADamagedPayload(ArtifactKind kind, @TempDir Path directory) throws Exception {
		var request = request(directory.resolve("world"));
		var bundle = export(directory, request, FluvialTransportIdentities.active(request), OWNED_BOX);
		var proof = readBundleMetadata(bundle);
		var island = proof.manifest().islands().getFirst();
		var member = switch (kind) {
			case DOMAIN -> proof.canonical().geometry().keySet().iterator().next();
			case RASTER -> island.raster().key();
			case VECTORS -> island.vectors().key();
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
		var original = geometry(request, 0);
		var extended = geometry(request, 0, true);
		assertEquals(original.descriptor().id(), extended.descriptor().id());
		assertEquals(original.descriptor().contentHash(), extended.descriptor().contentHash());
		assertEquals(original.ownership().region().nodeCount() + 1, extended.ownership().region().nodeCount());
		var bundle = export(directory, FluvialTransportIdentities.active(request), OWNED_BOX, List.of(original, extended));
		assertEquals(Set.of(original.ownership().key(), extended.ownership().key()), readBundleMetadata(bundle).canonical().geometry().keySet());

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
		var scope = new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(SEED, IslandDomainFingerprint.from(request.preset()),
			0, 0, (x, z, sample) -> {
				int land = x >= 0 && x <= length && (z == 0 || z == 32) ? 1 : 0;
				sample.set(land, land, 0.5F, 0.5F, 0, 0);
			}));
		// A sourced region and its detached fine-only strip share an owner and more than eight guard pages.
		var descriptor = scope.resolveContaining(0, 0).orElseThrow();
		var first = scope.ownershipAt(0, 0).orElseThrow();
		var second = scope.ownershipAt(0, 32).orElseThrow();
		var bundle = export(directory, FluvialTransportIdentities.active(request), OWNED_BOX, List.of(
			new CanonicalRepositoryFiles.Geometry(descriptor, first), new CanonicalRepositoryFiles.Geometry(descriptor, second)));
		var metadata = readBundleMetadata(bundle);
		assertEquals(Set.of(first.key(), second.key()), metadata.canonical().geometry().keySet());
		var island = metadata.manifest().islands().getFirst();
		long payloadBytes = 0;
		for (var key : List.of(first.key(), second.key(), island.raster().key(), island.vectors().key())) {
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
		assertEquals(Set.of(WorldFluvialBinding.FILE_NAME, metadata.manifest().key().fileName(), CanonicalLandmassFile.FILE_NAME,
			first.key().fileName(), second.key().fileName(), metadata.manifest().islands().getFirst().raster().key().fileName(),
			metadata.manifest().islands().getFirst().vectors().key().fileName()), opens.keySet());
		assertTrue(opens.values().stream().allMatch(count -> count == 1), "each bundle frame must be opened once by preflight: " + opens);
		assertEquals(payloadBytes, progress.total);
		assertEquals(payloadBytes, progress.verified, "single-read preflight must fill the progress bar");
		assertEquals(payloadBytes, progress.read, "single-read preflight must read exactly the payload budget");
		assertEquals(before, snapshot(directory), "preflight must not write files");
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
			assertEquals(FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, session.policy());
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

	@Test
	void mixedReadySnapshotInstallsByteIdenticalCoverageThroughBothLoadersWithoutSolving(@TempDir Path directory) throws Exception {
		var source = request(directory.resolve("source-world"));
		source.preset().fluvialErosion().worldPolicy = FluvialWorldPolicy.FOLLOWS_EXPLORATION;
		var identity = FluvialTransportIdentities.active(source);
		var editor = export(directory.resolve("editor"), source, identity, OWNED_BOX);
		loader(editor).verify(source);
		var store = openStore(source, identity);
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
		var stored = storedForm(identity.seaLevel(), EXPLORED_X);
		var details = new PreparedLandmass.Details(exploredId, FluvialQuality.FAST.nodeBudget(), true, new long[0],
			CoarseLand.of(descriptor.coarseSpacing(), descriptor.coarseLandMask()), descriptor);
		var prepared = new PreparedLandmass(details, stored, ArtifactFingerprint.parse(ContentHash.of(stored)),
			ArtifactFingerprint.hashUtf8("mixed snapshot explored input"));
		var explored = store.commit(prepared, geometryKeys, HydrologyParallelism.direct(), () -> false).entry();
		assertEquals(LandmassEntry.Origin.EXPLORED, explored.origin());
		var receipt = LandmassCommitReceipt.read(store.directory(), exploredId, store.world().identityKey());
		assertNotNull(receipt, "sealed READY commit must publish an independent explored receipt");
		receipt.requireEntry(explored);
		assertEquals(geometryKeys, receipt.geometry().stream().map(WorldFluvialManifestV4.EnvelopeRef::key).toList());

		var snapshot = WorldExportSnapshots.capture(store, ExportSelection.all());
		var ids = List.of(editor.domainId(), exploredId);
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
		assertPackedSnapshot(directory, source, snapshot, published, ids);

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
		ExportResult.Published published, List<String> ids) throws Exception {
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

			var local = new FluvialOverlayRequest(directory.resolve("local-world"), null, DIMENSION, SEED, source.preset());
			var preflight = new WorldFluvialRepositoryLoader(ignored -> bundle, 2, ignored -> {}, ignored -> {});
			preflight.verify(local);
			var localOverlay = preflight.load(local);
			try {
				assertTrue(localOverlay.owns(0, 0));
				assertTrue(localOverlay.owns(EXPLORED_X, 0));
				assertSnapshotInstalled(snapshot, bundle, openStore(local, identity));
			} finally {
				localOverlay.release();
			}

			var dedicated = new FluvialOverlayRequest(directory.resolve("dedicated-world"), resources, DIMENSION, SEED,
				source.preset(), TestContexts.noise(source.preset()));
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
			return WorldFluvialBundleExporter.exportV4(pack, snapshot.artifacts(), snapshot.identity(), WorldFluvialManifestV4.Source.WORLD_SNAPSHOT,
				snapshot.baseCount(), snapshot.islands(), snapshot.prepared()).manifestKey().fingerprint();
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
		var descriptorCodec = new DomainArtifactSerializer();
		for (int index = 0; index < entries.size(); index++) {
			var entry = entries.get(index);
			var island = snapshot.islands().get(index);
			var canonical = snapshot.prepared().get(island.domainId());
			assertEquals(LandmassEntry.Origin.SEEDED, entry.origin());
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
		return export(directory, identity, box, List.of(geometry(request, 0)));
	}

	private static Bundle export(Path directory, FluvialTransportIdentity identity, LandmassEntry.OwnedBox box,
		List<CanonicalRepositoryFiles.Geometry> geometries) throws IOException {
		var descriptor = geometries.getFirst().descriptor();
		String id = descriptor.id().value();
		var preview = new HydrologyArtifactStore(directory.resolve("preview"), ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(),
			CompressionCodec.DEFLATE);
		int budget = FluvialQuality.DRAFT.nodeBudget();
		var keys = new ArrayList<ArtifactKey>();
		for (var geometry : geometries) keys.addAll(CanonicalRepositoryFiles.writeGeometry(preview, geometry));
		var prepared = new CanonicalLandmassFile.Prepared(descriptor, budget, keys);
		var written = StoredFormFiles.write(preview, SEED, identity.terrain(), identity.shaping(), id, identity.unitsPerNormalized(),
			ArtifactFingerprint.hashUtf8("sealed import fixture input"), storedForm(identity.seaLevel()));
		var island = new WorldFluvialManifestV4.Island(id, new LandmassEntry.Lattice(ORIGIN, ORIGIN, NODES, NODES, SPACING), box,
			true, List.of(), budget, written.storedFormHash(),
			WorldFluvialManifestV4.EnvelopeRef.of(preview.verifyRequired(written.raster(), null)),
			WorldFluvialManifestV4.EnvelopeRef.of(preview.verifyRequired(written.vectors(), null)));
		Path pack = directory.resolve("pack");
		WorldFluvialBundleExporter.exportV4(pack, preview, identity, WorldFluvialManifestV4.Source.EDITOR, 1, List.of(island), Map.of(id, prepared));
		return new Bundle(pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY), id);
	}

	private static StoredForm storedForm(double seaLevel) {
		return storedForm(seaLevel, 0);
	}

	private static CanonicalRepositoryFiles.Geometry geometry(FluvialOverlayRequest request, int centerX) {
		return geometry(request, centerX, false);
	}

	private static CanonicalRepositoryFiles.Geometry geometry(FluvialOverlayRequest request, int centerX, boolean extendFineRegion) {
		var scope = new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(SEED, IslandDomainFingerprint.from(request.preset()),
			centerX, 0, (x, z, sample) -> {
				boolean insideIsland = Math.abs(x - centerX) <= OWNED_RADIUS && Math.abs(z) <= OWNED_RADIUS;
				boolean extraFineNode = extendFineRegion && x == centerX + OWNED_RADIUS + SPACING && z == 0;
				int land = insideIsland || extraFineNode ? 1 : 0;
				sample.set(land, land, 0.5F, 0.5F, 0, 0);
			}));
		var descriptor = scope.resolveContaining(centerX, 0).orElseThrow();
		return new CanonicalRepositoryFiles.Geometry(descriptor, scope.ownershipForDescriptor(descriptor));
	}

	private static StoredForm storedForm(double seaLevel, int centerX) {
		int originX = ORIGIN + centerX;
		var header = new StoredForm.Header(originX, ORIGIN, SPACING, NODES, NODES, seaLevel, new ReadParameters());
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
			emptyInts, emptyInts, new byte[0], emptyFloats, emptyInts, originX, ORIGIN, cells, cells, new int[cells * cells + 1], emptyInts);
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

	private static byte[] withAlternateDeflateLevel(byte[] original) {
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
