package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipFile;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.io.TempDir;

import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JavaOps;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.HolderGetter;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.PresetPackFixture;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialMessages;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CanonicalSettingsFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBundleVerifier;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationService;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * The REALISTIC editor flow end to end without a client, on the built-in default preset's spawn island at DRAFT quality: the real
 * preparation service behind the adapter, the coordinator, the overlay opened through FluvialRepository, and Done's export.
 */
class RealisticEndToEndTest {
	static final long SEED = 42L;
	// Some solver stages can spend minutes computing without reporting progress under host load.
	static final long WORK_TIMEOUT_NANOS = TimeUnit.MINUTES.toNanos(10);
	static final long WALL_TIMEOUT_NANOS = TestDeadlines.nanos(10, TimeUnit.MINUTES);
	// The bundle's creation receipt; its writer (PreparationDispatchFile) is package-private to the world loader.
	static final String PREPARATION_RECEIPT = "preparation_dispatch.bin";
	final LinkedBlockingQueue<Runnable> clientThread = new LinkedBlockingQueue<>();
	final FluvialPreviewCoordinator coordinator = new FluvialPreviewCoordinator(this.clientThread::add, System::currentTimeMillis);
	private long startedNanos;
	private long startedCpuNanos;

	@BeforeEach
	void startClock() {
		this.startedNanos = System.nanoTime();
		this.startedCpuNanos = processCpuNanos();
	}

	// Every run reports what it cost, so a run that creeps towards the hang guard shows before it trips.
	@AfterEach
	void reportClock(TestInfo test) {
		double wall = (System.nanoTime() - this.startedNanos) / 1.0E9;
		long cpu = processCpuNanos();
		String cpuText = cpu < 0 || this.startedCpuNanos < 0 ? "unavailable" : String.format(Locale.ROOT, "%.1f s", (cpu - this.startedCpuNanos) / 1.0E9);
		System.out.println(String.format(Locale.ROOT, "RealisticEndToEndTest#%s wall %.1f s, process CPU %s", test.getTestMethod().map(method -> method.getName()).orElse("?"),
			wall, cpuText));
	}

	private static long processCpuNanos() {
		return ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean system ? system.getProcessCpuTime() : -1L;
	}

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void startReadyStaleRevertRecomputeCancelAndExport(@TempDir Path directory) throws Exception {
		HydrologyArtifactStore store = new HydrologyArtifactStore(directory.resolve("preview"), ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		// Keep the preparation estimate independent of the runner's real heap limit.
		FluvialPreparationService service = new FluvialPreparationService(store, 4, () -> 6L << 30);
		Preset preset = preset();
		preset.rivers().rillsEnabled = true;
		HolderGetter<Noise> noises = TestContexts.noise(preset);
		try (RealisticPreparation preparation = new RealisticPreparation(store, service)) {
			AtomicInteger redraws = new AtomicInteger();
			this.coordinator.setDrawnChangedListener(redraws::incrementAndGet);
			FluvialDraft draft = RealisticPreparation.draft(preset, SEED);
			assertNotNull(draft);
			this.coordinator.updateDraft(true, draft);
			assertEquals(FluvialPreviewState.NO_RESULT, this.coordinator.state());

			// Start -> PUBLISHING -> both frames -> READY
			long started = System.nanoTime();
			assertTrue(this.coordinator.start(preparation.computation(preset, noises)));
			this.pumpUntil(() -> this.coordinator.state() == FluvialPreviewState.PUBLISHING || !this.coordinator.state().busy(), "publishing");
			assertEquals(FluvialPreviewState.PUBLISHING, this.coordinator.state(), this.coordinator::error);
			long firstRun = (System.nanoTime() - started) / 1_000_000L;
			this.drain();
			FluvialResult first = this.coordinator.drawnResult();
			assertNotNull(first);
			assertTrue(first.overlay() instanceof RealisticFluvialOverlay, "the overlay comes from FluvialRepository.open");
			assertEquals(1, redraws.get(), "the previews are told to regenerate with the new overlay");
			String identity = this.coordinator.drawnIdentity();
			assertEquals(first.identity().contentHash(), identity);
			this.coordinator.frameShown(false, identity);
			assertEquals(FluvialPreviewState.PUBLISHING, this.coordinator.state());
			this.coordinator.frameShown(true, identity);
			assertEquals(FluvialPreviewState.READY, this.coordinator.state());
			assertTrue(this.coordinator.readyFor(draft));
			int[] box = first.primaryIslandBox();
			assertTrue(first.waterInFootprint(box[0], box[1], box[2], box[3]), "the read layer finds rivers on the island");

			// A setting inside the fingerprints -> STALE, not drawn; reverting -> READY again without work.
			double lakes = preset.fluvialErosion().lakeAmount;
			preset.fluvialErosion().lakeAmount = 1.5;
			this.coordinator.updateDraft(true, RealisticPreparation.draft(preset, SEED));
			assertEquals(FluvialPreviewState.STALE, this.coordinator.state());
			assertNull(this.coordinator.drawnOverlay());
			assertNull(this.coordinator.readyResult(RealisticPreparation.draft(preset, SEED)), "Done refuses a stale result");
			preset.fluvialErosion().lakeAmount = lakes;
			this.coordinator.updateDraft(true, RealisticPreparation.draft(preset, SEED));
			assertEquals(FluvialPreviewState.READY, this.coordinator.state());
			assertSame(first, this.coordinator.drawnResult());

			// Quality is local to the editor job: it invalidates Done, without changing the world binding.
			var prepared = ((RealisticPreparation.ServiceResult) first).prepared();
			FluvialQuality initialQuality = preset.fluvialErosion().quality;
			preset.fluvialErosion().quality = FluvialQuality.BALANCED;
			FluvialDraft differentQuality = RealisticPreparation.draft(preset, SEED);
			assertEquals(prepared.settingsFingerprint(), CanonicalSettingsFingerprint.of(preset.fluvialErosion()));
			assertNull(this.coordinator.readyResult(differentQuality), "Done/export checks the quality even before a draft update");
			this.coordinator.updateDraft(true, differentQuality);
			assertEquals(FluvialPreviewState.STALE, this.coordinator.state());
			assertNull(this.coordinator.drawnOverlay());
			assertNull(this.coordinator.readyResult(differentQuality), "changing only quality must reject the held result");
			preset.fluvialErosion().quality = initialQuality;
			this.coordinator.updateDraft(true, RealisticPreparation.draft(preset, SEED));
			assertEquals(FluvialPreviewState.READY, this.coordinator.state());
			assertSame(first, this.coordinator.readyResult(draft));

			// Unused coordinates in an automatic spawn mode do not make it stale.
			preset.world().properties.spawnX = 12345;
			this.coordinator.updateDraft(true, RealisticPreparation.draft(preset, SEED));
			assertEquals(FluvialPreviewState.READY, this.coordinator.state());
			var spawn = preset.world().properties;
			var automatic = spawn.spawnType;
			var island = ((RealisticFluvialOverlay) first.overlay()).islands().getFirst();
			var h = island.reader().header();
			var ctx = GeneratorContext.makeUncached(preset, noises, (int) SEED, 3, 0, 2, null);
			try {
				var terrain = ctx.generator.getHeightmap();
				var cell = new Cell();
				boolean foundLand = false;
				boolean foundOwnedWater = false;
				spawn.spawnType = SpawnType.USER_SELECTED;
				for (int j = 0; j < h.height && (!foundLand || !foundOwnedWater); j += 4) {
					for (int i = 0; i < h.width && (!foundLand || !foundOwnedWater); i += 4) {
						int x = (int) (h.originX + i * h.spacing), z = (int) (h.originZ + j * h.spacing);
						if (!island.reader().owned(x, z)) continue;
						terrain.applyTerrain(cell.reset(), x, z);
						boolean land = cell.continentEdge > terrain.controlPoints().shallowOcean && cell.height > terrain.levels().water;
						if (land ? foundLand : foundOwnedWater) continue;
						spawn.spawnX = x;
						spawn.spawnZ = z;
						var selected = RealisticPreparation.draft(preset, SEED);
						assertTrue(selected.selectedSpawn());
						assertEquals(x, selected.anchorX());
						assertEquals(z, selected.anchorZ());
						if (land && first.ownsAnchor(x, z)) {
							this.coordinator.updateDraft(true, selected);
							assertSame(first, this.coordinator.readyResult(selected), "same-island land reuses the result");
							foundLand = true;
						} else if (!land) {
							this.coordinator.updateDraft(true, selected);
							assertEquals(FluvialPreviewState.STALE, this.coordinator.state());
							assertNull(this.coordinator.readyResult(selected), "owned sea ring must not be usable by Done");
							foundOwnedWater = true;
						}
					}
				}
				assertTrue(foundLand && foundOwnedWater, "fixture must exercise both owned dry land and owned water");
				spawn.spawnX = box[2] + 4096;
				var offIsland = RealisticPreparation.draft(preset, SEED);
				this.coordinator.updateDraft(true, offIsland);
				assertNull(this.coordinator.readyResult(offIsland), "Done may not publish the earlier island for an outside point");
			} finally {
				ctx.close();
				spawn.spawnType = automatic;
				this.coordinator.updateDraft(true, draft);
			}
			assertSame(first, this.coordinator.readyResult(draft));

			// Start again and cancel while it runs: CANCELLING until prepare returned, then the previous result is usable.
			assertTrue(this.coordinator.start(preparation.computation(preset, noises)));
			this.pumpUntil(() -> this.coordinator.progress().totalProgress() > 0.0D, "progress");
			assertTrue(service.isRunning(), "the service is preparing");
			this.coordinator.cancel();
			assertEquals(FluvialPreviewState.CANCELLING, this.coordinator.state());
			AtomicBoolean leftEarly = new AtomicBoolean();
			this.pumpUntil(() -> {
				if (this.coordinator.state() == FluvialPreviewState.CANCELLING) {
					return false;
				}
				leftEarly.set(service.isRunning());
				return true;
			}, "cancelled");
			assertFalse(leftEarly.get(), "CANCELLING ended only after prepare had returned");
			assertEquals(FluvialPreviewState.READY, this.coordinator.state());
			assertSame(first, this.coordinator.readyResult(draft));

			// A live result must protect the geometry needed by Done after a preview-cache eviction attempt.
			assertFalse(prepared.canonicalLandmasses().isEmpty());
			for (var landmass : prepared.canonicalLandmasses().values()) {
				assertFalse(landmass.geometryKeys().isEmpty(), "a canonical result must have ownership geometry");
				for (var key : landmass.geometryKeys()) {
					Path file = store.directory().resolve(key.fileName());
					assertTrue(Files.isRegularFile(file), "prepared geometry is missing: " + key);
					assertFalse(store.remove(key), "live result did not pin geometry: " + key);
					assertTrue(Files.isRegularFile(file), "eviction removed the live result's geometry: " + key);
				}
			}

			// Done's export: the preset datapack in its codec form plus the V4 bundle, verified by requireZip, nothing else.
			Path staged = directory.resolve("staged.zip");
			List<String> presetFiles = new ArrayList<>();
			RealisticPublication.writeZip(new PresetOnlyHost(preset, presetFiles), this.coordinator.readyResult(draft).bundle(), staged);
			assertEquals(List.of(PresetPackFixture.PACK_METADATA, PresetPackFixture.PRESET,
				PresetPackFixture.noisePath(PresetPackFixture.TERRAIN_NOISES.get(0)), PresetPackFixture.noisePath(PresetPackFixture.TERRAIN_NOISES.get(1))),
				presetFiles, "the host wrote the canonical preset and both terrain noises");
			WorldFluvialBinding binding = WorldFluvialBundleVerifier.requireZip(staged, SEED, WorldFluvialBinding.DIMENSION_ID,
				prepared.inputFingerprint(), prepared.settingsFingerprint());
			var transport = binding.transportIdentity();
			assertNotNull(transport, "Done exports a V4 bundle that carries its transport identity");
			assertEquals(SEED, transport.seed());
			assertEquals(WorldFluvialBinding.DIMENSION_ID, transport.dimension());
			assertEquals(prepared.inputFingerprint(), transport.terrain());
			assertEquals(prepared.settingsFingerprint(), transport.shaping());
			assertEquals(preset.fluvialErosion().worldPolicy, transport.policy());

			Path bundleCopy = Files.createDirectories(directory.resolve("bundle-copy"));
			unzipBundle(staged, bundleCopy);
			var copy = HydrologyArtifactStore.at(bundleCopy, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE,
				HydrologyArtifactStore.Mode.PREVIEW);
			WorldFluvialManifestV4 manifest = copy.readRequired(binding.manifestKey(), WorldFluvialManifestV4.serializer(binding.manifestKey()));
			assertEquals(transport, manifest.identity());
			assertEquals(WorldFluvialManifestV4.Source.EDITOR, manifest.source());
			assertEquals(prepared.manifest().islandCount(), manifest.islands().size());
			assertEquals(manifest.islands().size(), manifest.baseCount(), "every editor member is part of the base");
			for (int index = 0; index < manifest.islands().size(); index++) {
				var member = manifest.islands().get(index);
				var source = prepared.manifest().island(index);
				assertEquals(source.domainId(), member.domainId());
				assertEquals(source.rasterKey(), member.raster().key());
				assertEquals(source.vectorsKey(), member.vectors().key());
				assertEquals(source.storedFormHash(), member.storedFormHash());
				assertNotNull(source.rills(), "editor Start authors a companion even when it has no rills");
				assertNotNull(member.rills(), "Done exports the authored companion");
				assertEquals(source.rills(), member.rills().key());
				assertEquals(initialQuality.nodeBudget(), member.nodeBudget(), "the member carries the budget it was computed with");
			}

			String bundle = WorldFluvialBinding.BUNDLE_DIRECTORY + "/";
			Set<String> expected = new TreeSet<>(presetFiles);
			expected.add(bundle + WorldFluvialBinding.FILE_NAME);
			expected.add(bundle + CanonicalLandmassFile.FILE_NAME);
			expected.add(bundle + binding.manifestKey().fileName());
			for (var member : manifest.islands()) {
				expected.add(bundle + member.raster().key().fileName());
				expected.add(bundle + member.vectors().key().fileName());
				expected.add(bundle + member.rills().key().fileName());
			}
			prepared.canonicalLandmasses().values().forEach(landmass -> landmass.geometryKeys().forEach(key -> expected.add(bundle + key.fileName())));
			// An editor Start records its creation receipt beside the members; the world reads it back after import.
			assertNotNull(prepared.dispatch(), "an editor Start carries its creation receipt");
			assertEquals(manifest.islands().size(), prepared.dispatch().verifiedCount(), "the receipt counts the verified members");
			expected.add(bundle + PREPARATION_RECEIPT);
			assertEquals(expected, entries(staged), "the ZIP holds exactly the preset inputs, the referenced bundle members and the receipt");

			try (var input = Files.newInputStream(bundleCopy.resolve(CanonicalLandmassFile.FILE_NAME))) {
				var transported = CanonicalLandmassFile.readV4(input, manifest);
				assertEquals(prepared.canonicalLandmasses().keySet(), transported.prepared().keySet());
				assertEquals(prepared.manifest().islandCount(), transported.prepared().size());
				Set<ArtifactKey> geometry = new java.util.HashSet<>();
				for (var entry : transported.prepared().entrySet()) {
					var original = prepared.canonicalLandmasses().get(entry.getKey());
					var copied = entry.getValue();
					assertEquals(initialQuality.nodeBudget(), copied.nodeBudget());
					assertEquals(original.geometryKeys(), copied.geometryKeys(), "canonical metadata must reference the prepared geometry");
					assertEquals(original.descriptor().id(), copied.descriptor().id());
					assertEquals(original.descriptor().contentHash(), copied.descriptor().contentHash());
					assertArrayEquals(original.descriptor().coarseLandMask(), copied.descriptor().coarseLandMask());
					geometry.addAll(copied.geometryKeys());
				}
				assertEquals(geometry, transported.geometry().keySet(), "every referenced geometry envelope is proven in the canonical metadata");
			}
			System.out.println("RealisticEndToEndTest: first run " + firstRun + " ms, manifest " + first.identity().manifestKey() + ", zip " + entries(staged).size() + " files");

			// Refuse through the real service; the previous result stays usable.
			var noHeap = new FluvialPreparationService(store, 1, () -> 1L);
			try (var refused = new RealisticPreparation(store, noHeap)) {
				assertTrue(this.coordinator.start(refused.computation(preset, noises)));
				this.pumpUntil(() -> !this.coordinator.state().busy(), "failed run");
				assertEquals(FluvialPreviewState.READY, this.coordinator.state(), "the previous result stays usable");
				assertSame(first, this.coordinator.readyResult(draft));
				// One byte cannot fund domain discovery. The full editor reports a lower bound
				// before a complete lattice (and therefore a full forecast) exists.
				var full = FluvialPreparationRefusedException.find(this.coordinator.failure());
				assertNotNull(full);
				assertEquals(FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY, full.kind());
				assertNull(full.memory());
				assertNotNull(full.forecast());
				assertTrue(full.forecast().lowerBound());
				assertTrue(full.forecast().requiredMiB() > full.forecast().maximumMiB());
				var words = (TranslatableContents) FluvialMessages.describe(this.coordinator.failure(), this.coordinator.error()).getContents();
				assertEquals("reterraforged.gui.fluvial.refusal.memoryForecastLowerBound", words.getKey());

				// Quick Hydrology has no full-mode forecast. It reports the actual free heap
				// for the same discovery failure without replacing the held standard result.
				var quick = preset.copy();
				quick.fluvialErosion().fastMode = true;
				var quickDraft = RealisticPreparation.draft(quick, SEED);
				this.coordinator.updateDraft(true, quickDraft);
				assertTrue(this.coordinator.start(refused.computation(quick, noises)));
				this.pumpUntil(() -> !this.coordinator.state().busy(), "quick memory refusal");
				assertEquals(FluvialPreviewState.STALE, this.coordinator.state());
				assertNull(this.coordinator.readyResult(quickDraft));
				assertSame(first, this.coordinator.resultFor(draft));
				var fast = FluvialPreparationRefusedException.find(this.coordinator.failure());
				assertNotNull(fast);
				assertEquals(FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY, fast.kind());
				assertNull(fast.forecast());
				assertNotNull(fast.memory());
				assertEquals(FluvialQuality.DRAFT, fast.memory().requestedQuality());
				assertEquals(0L, fast.memory().availableMiB());
				assertTrue(fast.memory().requiredMiB() > fast.memory().availableMiB());
				assertNull(fast.memory().recommendedQuality());
				var quickWords = (TranslatableContents) FluvialMessages.describe(this.coordinator.failure(), this.coordinator.error()).getContents();
				assertEquals(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_MEMORY, quickWords.getKey());

				this.coordinator.updateDraft(true, draft);
				assertEquals(FluvialPreviewState.READY, this.coordinator.state());
				assertSame(first, this.coordinator.readyResult(draft));
			}
		}
		this.coordinator.close();
	}

	@Test
	void heldSpawnLandAcceptsOwnedFrozenNodesButRefusesUnownedAndOceanNodes(@TempDir Path directory) throws IOException {
		int originX = -32, originZ = -16, spacing = 8;
		var header = new StoredForm.Header(StoredForm.VERSION, originX, originZ, spacing, 4, 3, 63, new ReadParameters());
		int tileSize = StoredForm.EDGE * StoredForm.EDGE;
		byte[] flags = new byte[tileSize];
		int row = (1 + StoredForm.APRON_LO) * StoredForm.EDGE + StoredForm.APRON_LO;
		flags[row] = (byte) (StoredForm.OWNED | StoredForm.OUTSIDE);
		flags[row + 1] = (byte) StoredForm.OUTSIDE;
		flags[row + 2] = (byte) (StoredForm.OWNED | StoredForm.OCEAN);
		flags[row + 3] = (byte) StoredForm.OWNED;
		var tile = new StoredForm.Tile(0, 0, new short[tileSize], null, flags, null);
		var vectors = ChannelVectors.of(new int[] { 0 }, new float[0], new float[0], new float[0], new float[0], new float[0],
			new int[0], new int[0], new byte[0], new float[0], new int[0], originX, originZ, 1, 1, new int[2], new int[0]);
		var stored = new StoredForm(header, new StoredForm.Tile[] { tile }, vectors);
		var codecs = HydrologyArtifactCodecs.production();
		var store = new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, codecs, CompressionCodec.DEFLATE);
		var written = StoredFormFiles.write(store, SEED, ArtifactFingerprint.hashUtf8("fixture terrain"),
			ArtifactFingerprint.hashUtf8("fixture settings"), "2".repeat(32), 256, ArtifactFingerprint.hashUtf8("fixture input"), stored);
		Path raster = store.directory().resolve(written.raster().fileName());
		var index = RasterContainer.openIndex(raster, written.raster(), codecs, ArtifactLimits.PREVIEW);
		var cache = new RasterTileCache(raster, index, 1);
		try {
			var reader = new FluvialReader(header, cache, vectors);
			var island = new RealisticFluvialOverlay.Island(reader, originX, originZ, originX + 3 * spacing,
				originZ + 2 * spacing, new long[0], cache);
			int z = originZ + spacing;
			assertTrue(RealisticPreparation.isStoredLand(island, originX, z), "frozen land is still owned land");
			assertFalse(RealisticPreparation.isStoredLand(island, originX + spacing, z), "genuinely unowned OUTSIDE remains rejected");
			assertTrue(reader.owned(originX + 2 * spacing, z), "the ocean fixture is in the owned ring");
			assertFalse(RealisticPreparation.isStoredLand(island, originX + 2 * spacing, z), "owned ocean is not spawn land");
			assertTrue(RealisticPreparation.isStoredLand(island, originX + 3 * spacing, z), "ordinary owned land remains accepted");
		} finally {
			cache.release();
		}
	}

	@Test
	void refusals() {
		Preset off = TestContexts.preset();
		assertNull(RealisticPreparation.draft(off, SEED), "REALISTIC off has no draft");
		this.coordinator.updateDraft(false, null);
		assertFalse(this.coordinator.canStart(), "REALISTIC off cannot start");
		RealisticPublicationTest.FakeHost host = new RealisticPublicationTest.FakeHost(Path.of(System.getProperty("java.io.tmpdir")));
		RealisticPublication publication = new RealisticPublication(Runnable::run, Runnable::run);
		publication.publish(host, this.coordinator.readyResult(RealisticPreparation.draft(preset(), SEED)), SEED);
		assertEquals(DatapackPublicationTransaction.State.FAILED, publication.transaction().state());
		assertTrue(host.notReady, "Done without a current result shows the 4.7 message");
		assertEquals(0, host.presetWrites);
	}

	// Start prepares the preset that buildPatch's Cloner made (a Preset.DIRECT_CODEC round trip through JavaOps), while the draft is
	// taken from the edited preset: the two must agree or every Start is refused as not matching its draft.
	@Test
	void theFrozenPresetOfStartKeepsTheDraftsFingerprints() {
		Preset preset = preset();
		preset.fluvialErosion().lakeAmount = 1.37D;
		preset.fluvialErosion().valleyWidth = 2.0D / 3.0D;
		preset.fluvialErosion().evolutionSeed = -123456789;
		preset.world().properties.spawnX = 321;
		FluvialDraft draft = RealisticPreparation.draft(preset, SEED);
		assertEquals(draft, RealisticPreparation.draft(roundTrip(JavaOps.INSTANCE, preset), SEED), "the Cloner's copy");
		assertEquals(draft, RealisticPreparation.draft(roundTrip(JsonOps.INSTANCE, preset), SEED), "a preset saved and opened again");
		assertEquals(draft, RealisticPreparation.draft(preset.copy(), SEED), "Preset.copy");
	}

	static <T> Preset roundTrip(DynamicOps<T> ops, Preset preset) {
		T encoded = Preset.DIRECT_CODEC.encodeStart(ops, preset).getOrThrow();
		return Preset.DIRECT_CODEC.parse(ops, encoded).getOrThrow();
	}

	static Preset preset() {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		return preset;
	}

	void pumpUntil(BooleanSupplier condition, String what) throws InterruptedException {
		long progressAt = System.nanoTime();
		long progressCpu = processCpuNanos();
		long revision = this.coordinator.stateRevision();
		var progress = this.coordinator.progress();
		while (!condition.getAsBoolean()) {
			Runnable task = this.clientThread.poll(50, TimeUnit.MILLISECONDS);
			if (task != null) {
				task.run();
			}
			long currentRevision = this.coordinator.stateRevision();
			var currentProgress = this.coordinator.progress();
			if (task != null || currentRevision != revision || !currentProgress.equals(progress)) {
				progressAt = System.nanoTime();
				progressCpu = processCpuNanos();
				revision = currentRevision;
				progress = currentProgress;
				continue;
			}
			long wall = System.nanoTime() - progressAt;
			long currentCpu = processCpuNanos();
			long cpu = progressCpu < 0 || currentCpu < 0 ? -1L : currentCpu - progressCpu;
			boolean stalled = wall >= WORK_TIMEOUT_NANOS && cpu >= 0 && cpu < TimeUnit.SECONDS.toNanos(1);
			if (stalled || cpu >= WORK_TIMEOUT_NANOS || wall >= WALL_TIMEOUT_NANOS) {
				String cpuSeconds = cpu < 0 ? "unavailable" : Long.toString(TimeUnit.NANOSECONDS.toSeconds(cpu));
				throw new AssertionError("no progress while waiting for " + what + " in state " + this.coordinator.state()
					+ ", progress=" + progress + ", error=" + this.coordinator.error()
					+ ", seconds since progress: wall=" + TimeUnit.NANOSECONDS.toSeconds(wall) + ", process CPU=" + cpuSeconds
					+ ", " + TestDeadlines.load());
			}
		}
	}

	// What the client thread has queued right now, such as the redraw request that follows a state change.
	void drain() {
		for (Runnable task; (task = this.clientThread.poll()) != null;) {
			task.run();
		}
	}

	// The bundle directory of a datapack ZIP, flattened into a directory the artifact store can read.
	static void unzipBundle(Path zip, Path target) throws IOException {
		String prefix = WorldFluvialBinding.BUNDLE_DIRECTORY + "/";
		try (ZipFile file = new ZipFile(zip.toFile())) {
			for (var entry : file.stream().toList()) {
				if (entry.isDirectory() || !entry.getName().startsWith(prefix)) continue;
				try (InputStream input = file.getInputStream(entry)) {
					Files.copy(input, target.resolve(entry.getName().substring(prefix.length())));
				}
			}
		}
	}

	static Set<String> entries(Path zip) throws IOException {
		Set<String> names = new TreeSet<>();
		try (ZipFile file = new ZipFile(zip.toFile())) {
			file.stream().forEach((entry) -> names.add(entry.getName()));
		}
		return names;
	}

	// The host of Done's export, writing the preset datapack's REALISTIC inputs in their codec form.
	static final class PresetOnlyHost extends RealisticPublicationTest.FakeHost {
		private final Preset preset;
		private final List<String> written;

		PresetOnlyHost(Preset preset, List<String> written) {
			super(Path.of(System.getProperty("java.io.tmpdir")));
			this.preset = preset;
			this.written = written;
		}

		@Override
		public void writePresetDatapack(Path directory) throws IOException {
			this.written.addAll(PresetPackFixture.write(directory, this.preset));
		}
	}
}
