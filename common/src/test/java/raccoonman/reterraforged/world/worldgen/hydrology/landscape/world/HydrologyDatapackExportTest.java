package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipFile;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.core.RegistryAccess;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities.StagedPreset;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4.EnvelopeRef;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4.Island;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile.Prepared;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExportResult.Limit;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExportResult.LimitExceeded;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExportResult.Published;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExportResult.Refused;

class HydrologyDatapackExportTest {
	private static final long SEED = 0x7A11_0000_0000_002AL;
	private static final ArtifactFingerprint MANIFEST = hash("snapshot manifest");
	private static final String BINDING = WorldFluvialBinding.BUNDLE_DIRECTORY + "/" + WorldFluvialBinding.FILE_NAME;
	private static final String PRESET = "data/reterraforged/worldgen/preset/preset.json";
	private static final FluvialWorldPolicy POLICY = FluvialWorldPolicy.FOLLOWS_EXPLORATION;

	@TempDir Path root;

	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	@Test
	void queuesOnlyOneRequestAndPublishesTheSingleCapturedView() throws Exception {
		Preset preset = TestContexts.preset();
		var base = snapshot(preset, false);
		var next = snapshot(preset, true);
		var live = new AtomicReference<>(base);
		var packs = new FakePacks();
		packs.duringStaging = () -> live.set(next);
		var jobs = new ArrayDeque<Runnable>();
		Path installed = Files.createDirectories(this.root.resolve("datapacks")).resolve("existing.zip");
		Files.writeString(installed, "installed pack");
		try (var service = new HydrologyDatapackExport(this.root, preset, selection -> live.get(), jobs::add, packs)) {
			preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
			var first = service.export(ExportSelection.all(), RegistryAccess.EMPTY);
			assertFalse(first.toCompletableFuture().isDone());
			assertFalse(Files.exists(this.exportDirectory()));
			assertEquals(ExportFailure.IN_PROGRESS, refusal(service.export(ExportSelection.all(), RegistryAccess.EMPTY)).reason());

			jobs.removeFirst().run();
			var published = assertInstanceOf(Published.class, first.toCompletableFuture().join());
			assertEquals(1, published.readyIslands());
			assertEquals(MANIFEST, published.manifestDigest());
			assertEquals(Files.size(published.output()), published.zipBytes());
			assertEquals(List.of(published.output()), this.outputs());
			assertEquals("installed pack", Files.readString(installed));

			var selected = ExportSelection.explored(Set.of(next.islands().get(1).domainId()));
			var second = service.export(selected, RegistryAccess.EMPTY);
			jobs.removeFirst().run();
			var later = assertInstanceOf(Published.class, second.toCompletableFuture().join());
			assertEquals(2, later.readyIslands());
			assertEquals(Set.of(published.output(), later.output()), Set.copyOf(this.outputs()));
		}
	}

	@Test
	void acceptsExplicitBaseIdsAndStillRequiresAnExactExploredSelection() throws Exception {
		Preset preset = TestContexts.preset();
		var base = snapshot(preset, false);
		var expanded = snapshot(preset, true);
		var live = new AtomicReference<>(base);
		String imported = base.islands().get(0).domainId();
		String explored = expanded.islands().get(1).domainId();
		var baseOnly = ExportSelection.explored(Set.of(imported));
		try (var service = new HydrologyDatapackExport(this.root, preset, selection -> live.get(), Runnable::run, new FakePacks())) {
			var first = service.export(baseOnly, RegistryAccess.EMPTY).toCompletableFuture().join();
			assertEquals(1, assertInstanceOf(Published.class, first).readyIslands());

			live.set(expanded);
			var mixed = ExportSelection.explored(Set.of(imported, explored));
			var second = service.export(mixed, RegistryAccess.EMPTY).toCompletableFuture().join();
			assertEquals(2, assertInstanceOf(Published.class, second).readyIslands());
			assertEquals(ExportFailure.SNAPSHOT_INVALID, refusal(service.export(baseOnly, RegistryAccess.EMPTY)).reason());
			String unknown = "f".repeat(LandmassEntry.DOMAIN_ID_LENGTH);
			var missing = ExportSelection.explored(Set.of(imported, explored, unknown));
			var refused = refusal(service.export(missing, RegistryAccess.EMPTY));
			assertEquals(ExportFailure.UNKNOWN_OR_UNREADY_ISLAND, refused.reason());
			assertTrue(refused.detail().contains(unknown));
			assertEquals(2, this.outputs().size());
		}
	}

	@Test
	void closedWorldRefusesQueuedAndVerifiedButUnpublishedWork() throws Exception {
		Preset preset = TestContexts.preset();
		var snapshot = snapshot(preset, false);
		var jobs = new ArrayDeque<Runnable>();
		var packs = new FakePacks();
		var queued = new HydrologyDatapackExport(this.root, preset, selection -> snapshot, jobs::add, packs);
		var pending = queued.export(ExportSelection.all(), RegistryAccess.EMPTY);
		queued.close();
		jobs.removeFirst().run();
		assertEquals(ExportFailure.WORLD_CLOSED, refusal(pending).reason());
		assertEquals(ExportFailure.WORLD_CLOSED, refusal(queued.export(ExportSelection.all(), RegistryAccess.EMPTY)).reason());
		assertFalse(Files.exists(this.exportDirectory()));

		try (var duringVerification = new HydrologyDatapackExport(this.root, preset, selection -> snapshot, Runnable::run, packs)) {
			packs.duringVerification = duringVerification::close;
			assertEquals(ExportFailure.WORLD_CLOSED, refusal(duringVerification.export(ExportSelection.all(), RegistryAccess.EMPTY)).reason());
			assertEquals(List.of(), this.outputs());
		}
	}

	@Test
	void refusesUnreadySelectionsAndUnportableTerrainBeforePublication() throws Exception {
		Preset preset = TestContexts.preset();
		var snapshot = snapshot(preset, false);
		var packs = new FakePacks();
		packs.noiseMismatch = true;
		try (var service = new HydrologyDatapackExport(this.root, preset, selection -> snapshot, Runnable::run, packs)) {
			String unknown = "f".repeat(LandmassEntry.DOMAIN_ID_LENGTH);
			assertEquals(ExportFailure.UNKNOWN_OR_UNREADY_ISLAND,
				refusal(service.export(ExportSelection.explored(Set.of(unknown)), RegistryAccess.EMPTY)).reason());
			assertFalse(Files.exists(this.exportDirectory()));
			assertEquals(ExportFailure.TERRAIN_UNPORTABLE, refusal(service.export(ExportSelection.explored(Set.of()), RegistryAccess.EMPTY)).reason());
			assertEquals(List.of(), this.outputs());
		}
		assertThrows(IllegalArgumentException.class, () -> ExportSelection.explored(Set.of("not a domain")));
	}

	@Test
	void reportsMeasuredIslandAndGeometryLimitsAndPreservesTypedBundleRefusals() throws Exception {
		Preset preset = TestContexts.preset();
		var base = snapshot(preset, false);
		var island = base.islands().get(0);
		var packs = new FakePacks();
		var live = new AtomicReference<>(new WorldExportSnapshot(base.identity(), 1, Collections.nCopies(65, island), base.prepared(), base.artifacts()));
		try (var service = new HydrologyDatapackExport(this.root, preset, selection -> live.get(), Runnable::run, packs)) {
			assertEquals(new LimitExceeded(Limit.ISLANDS, 65, 64), limit(service.export(ExportSelection.all(), RegistryAccess.EMPTY)));
			var geometry = new ArrayList<ArtifactKey>();
			for (int index = 0; index < 4097; index++) geometry.add(geometry(index));
			var prepared = new Prepared(base.prepared().get(island.domainId()).descriptor(), island.nodeBudget(), geometry);
			live.set(new WorldExportSnapshot(base.identity(), 1, base.islands(), Map.of(island.domainId(), prepared), base.artifacts()));
			assertEquals(new LimitExceeded(Limit.GEOMETRY_REFERENCES, 4097, 4096), limit(service.export(ExportSelection.all(), RegistryAccess.EMPTY)));
			assertFalse(Files.exists(this.exportDirectory()));

			live.set(base);
			for (Limit kind : List.of(Limit.BUNDLE_BYTES, Limit.DECODED_BYTES)) {
				long maximum = (kind == Limit.BUNDLE_BYTES ? 4L : 8L) << 30;
				packs.bundleRefusal = new HydrologyDatapackExport.Refusal(kind, maximum + 93, maximum);
				assertEquals(new LimitExceeded(kind, maximum + 93, maximum), limit(service.export(ExportSelection.all(), RegistryAccess.EMPTY)));
				assertEquals(List.of(), this.outputs());
			}
		}
	}

	@Test
	void stopsStagedZipWritesAtTheMeasuredBoundary() throws Exception {
		var bytes = new ByteArrayOutputStream();
		try (var output = new HydrologyDatapackExport.BoundedZipOutput(bytes, 4)) {
			output.write(new byte[3]);
			output.write(0);
			var refused = assertThrows(HydrologyDatapackExport.Refusal.class, () -> output.write(new byte[2]));
			assertEquals(new LimitExceeded(Limit.ZIP_BYTES, 6, 4), refused.result().limit().orElseThrow());
			assertEquals(4, bytes.size());
		}
	}

	private WorldExportSnapshot snapshot(Preset preset, boolean explored) throws IOException {
		preset.fluvialErosion().worldPolicy = POLICY;
		var identity = new FluvialTransportIdentity(SEED, WorldFluvialBinding.DIMENSION_ID, hash("preset"), hash("terrain"), hash("shaping"),
			hash("noise"), 256, 63.0, POLICY);
		var artifacts = HydrologyArtifactStore.at(this.root.resolve("source"), ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(),
			CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.PREVIEW);
		Prepared base = prepared(preset, 0);
		Island first = island(base);
		if (!explored) return new WorldExportSnapshot(identity, 1, List.of(first), Map.of(first.domainId(), base), artifacts);
		Prepared appended = prepared(preset, 16);
		Island second = island(appended);
		return new WorldExportSnapshot(identity, 1, List.of(first, second), Map.of(first.domainId(), base, second.domainId(), appended), artifacts);
	}

	private static Prepared prepared(Preset source, int x) {
		var preset = IslandDomainFingerprint.from(source);
		var kind = LandmassKind.FINE_ONLY;
		int spacing = kind.spacing(), algorithm = kind.identityVersion();
		var bounds = new HydrologyBounds(x, 0, x, 0);
		var sampling = bounds.expand(192);
		long[] nodes = {HydrologyDomainDescriptor.pack(x / spacing, 0)};
		long content = HydrologyDomainIntegrity.hash(SEED, preset.value(), algorithm, x, 0, bounds, sampling, spacing, 16, 2, nodes, nodes, nodes);
		var id = HydrologyDomainId.create(SEED, preset, x, 0, algorithm);
		return new Prepared(new HydrologyDomainDescriptor(id, SEED, preset, algorithm, x, 0, bounds, sampling, spacing, 16, 2,
			nodes, nodes, nodes, content), 64, List.of(geometry(x)));
	}

	private static Island island(Prepared prepared) {
		String id = prepared.descriptor().id().value();
		var raster = new ArtifactKey(ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION, hash("raster " + id));
		var vectors = new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION, hash("vectors " + id));
		return new Island(id, new LandmassEntry.Lattice(0, 0, 4, 4, 16), new LandmassEntry.OwnedBox(0, 0, 48, 48), true, List.of(),
			prepared.nodeBudget(), hash("stored form " + id), new EnvelopeRef(raster, CompressionCodec.NONE, 101, 101, hash("raster payload " + id)),
			new EnvelopeRef(vectors, CompressionCodec.DEFLATE, 45, 91, hash("vectors payload " + id)));
	}

	private static ArtifactKey geometry(int index) {
		return new ArtifactKey(ArtifactKind.DOMAIN, GeodesicOwnershipCodec.SEMANTIC_VERSION, hash("geometry " + index));
	}

	private static ArtifactFingerprint hash(String value) {
		return ArtifactFingerprint.hashUtf8(value);
	}

	private static Refused refusal(CompletionStage<ExportResult> stage) {
		return assertInstanceOf(Refused.class, stage.toCompletableFuture().join());
	}

	private static LimitExceeded limit(CompletionStage<ExportResult> stage) {
		var refused = refusal(stage);
		assertEquals(ExportFailure.LIMIT_EXCEEDED, refused.reason());
		return refused.limit().orElseThrow();
	}

	private Path exportDirectory() {
		return this.root.resolve("exports").resolve("reterraforged");
	}

	private List<Path> outputs() throws IOException {
		try (var entries = Files.list(this.exportDirectory())) {
			return entries.toList();
		}
	}

	private static final class FakePacks implements HydrologyDatapackExport.PackOperations {
		private Runnable duringStaging = () -> { };
		private Runnable duringVerification = () -> { };
		private boolean noiseMismatch;
		private HydrologyDatapackExport.Refusal bundleRefusal;

		@Override
		public StagedPreset stagePreset(Preset preset, RegistryAccess registries, Path staging, Path pack, FluvialTransportIdentity identity)
			throws IOException {
			assertEquals(POLICY, preset.fluvialErosion().worldPolicy);
			assertEquals(RegistryAccess.EMPTY, registries);
			Files.createDirectories(pack.resolve(PRESET).getParent());
			Files.writeString(pack.resolve("pack.mcmeta"), "preset pack");
			Files.writeString(pack.resolve(PRESET), "frozen preset");
			this.duringStaging.run();
			if (this.noiseMismatch) {
				identity = new FluvialTransportIdentity(identity.seed(), identity.dimension(), identity.preset(), identity.terrain(), identity.shaping(),
					hash("registry override"), identity.unitsPerNormalized(), identity.seaLevel(), identity.policy());
			}
			return new StagedPreset(preset, identity);
		}

		@Override
		public ArtifactFingerprint addBundle(Path pack, WorldExportSnapshot snapshot) throws IOException {
			if (this.bundleRefusal != null) throw this.bundleRefusal;
			Path binding = pack.resolve(BINDING);
			Files.createDirectories(binding.getParent());
			Files.writeString(binding, String.join(",", snapshot.islands().stream().map(Island::domainId).toList()));
			return MANIFEST;
		}

		@Override
		public void verifyBundle(Path zip, FluvialTransportIdentity identity, ArtifactFingerprint manifest) throws IOException {
			assertTrue(zip.getParent().getFileName().toString().startsWith(".hydrology-"));
			assertEquals(POLICY, identity.policy());
			assertEquals(MANIFEST, manifest);
			try (var archive = new ZipFile(zip.toFile())) {
				assertEquals(Set.of("pack.mcmeta", PRESET, BINDING), new java.util.HashSet<>(archive.stream().map(entry -> entry.getName()).toList()));
			}
			this.duringVerification.run();
		}
	}
}
