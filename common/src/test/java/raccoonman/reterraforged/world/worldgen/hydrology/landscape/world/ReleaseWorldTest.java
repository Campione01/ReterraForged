package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.test.TestJvm;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CanonicalSettingsFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.OlderBuildFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreSteps;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoredFormReaders;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverBandTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.structure.StrongholdRingLookup;

/** A world of the release 0.0.9 stays the player's world in this build. {@link ReleaseWorldFixture} says where it comes from. */
@ExtendWith(TestDeadlines.class)
@Timeout(value = TestDeadlines.WATCHDOG_MULTIPLIER * 150, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ReleaseWorldTest {
	private static final int RELEASED = StoredFormFiles.BANK_AND_LAKE_PROD_ALGORITHM_VERSION;
	private static final String READS_DIFFERENTLY = "What the release 0.0.9 stored reads differently in this build, so players would see a seam in the"
		+ " landscape they know. Make the change depend on a parameter in the stored header, as ReadParameters.heldBetweenRivers does; ";
	private static final String REFUSED = "A world made with this preset in the release 0.0.9 would be refused. Write no new field of world, terrain,"
		+ " island or climate at its default, and leave the two noises as they are; ";
	private static final String MARK = "00000000000000000000000000000000.pending-commit";
	private static final String COMPLETE = "release-world.complete";
	@TempDir Path temp;

	@BeforeAll
	static void bootstrap() {
		ReleaseWorldFixture.bootstrap();
	}

	@Test
	void whatTheReleaseStoredReadsAsItDidThere() throws Exception {
		Path world = unpacked(this.temp);
		var before = WorldFluvialRepositoryLoaderTest.tree(world);
		Preset preset = preset();
		var noises = ReleaseWorldFixture.noises(preset);
		try (var session = ReleaseWorldFixture.open(world, preset, noises, ignored -> {})) {
			assertEquals(RELEASED, session.store().world().prodAlgorithmVersion());
			assertRead(session, preset, noises);
		}
		assertEquals(before, WorldFluvialRepositoryLoaderTest.tree(world), "a world that is only read must not change");
	}

	/** Read the two archived islands without asking for the third, unexplored one. */
	@ParameterizedTest
	@ValueSource(ints = { StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION, StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION })
	void releasedLandmassesReadWithoutExploring(int producer) throws Exception {
		boolean deltas = producer == StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION;
		String root = deltas ? ReleaseWorldFixture.DELTAS : ReleaseWorldFixture.COMPACT;
		Path world = Files.createDirectory(this.temp.resolve("world"));
		ReleaseWorldFixture.unpack(world, root);
		var before = WorldFluvialRepositoryLoaderTest.tree(world);
		var preset = ReleaseWorldFixture.decode(JsonParser.parseString(ReleaseWorldFixture.resource(root + ReleaseWorldFixture.PRESET)));
		assertEquals(deltas ? WorldRules.SURFACE_SETTINGS : WorldRules.ORIGINAL, preset.rulesVersion());
		var noises = ReleaseWorldFixture.noises(preset);
		try (var session = ReleaseWorldFixture.open(world, preset, noises, ignored -> {})) {
			assertEquals(producer, session.store().world().prodAlgorithmVersion());
			var stored = entries(session.store());
			assertEquals(2, stored.size());
			for (var entry : stored.values()) assertEquals(producer, entry.storedForm().prodAlgorithmVersion());
			if (deltas) {
				assertEquals(ReleaseWorldFixture.resource(root + ReleaseWorldFixture.COLUMNS).lines().toList(),
					ReleaseWorldFixture.oldTile(session.overlay(), preset, noises));
			} else {
				assertRead(session, preset, noises, producer, root);
			}
			assertTrue(session.overlay().stats().flights().stream().allMatch(flight -> flight.result().equals("RECALLED")));
		}
		assertEquals(before, WorldFluvialRepositoryLoaderTest.tree(world));
	}

	/** A drawn river in a rules 5 world. Compare its original columns to the ones served by each producer's file reader. */
	@ParameterizedTest
	@ValueSource(ints = { StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION, StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION,
		StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION, StoredFormFiles.FINER_RIVERS_PROD_ALGORITHM_VERSION,
		StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION, StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION })
	void storedRiversKeepTheirPlacement(int producer) throws Exception {
		var preset = TestContexts.withRules(preset(), WorldRules.EXTRA_AIR);
		checkStoredRiver(producer, preset, preset);
	}

	@Test
	void devThreeKeepsTheAirAndMountainReferenceOfItsSavedRiver() throws Exception {
		var original = TestContexts.withRules(preset(), WorldRules.EXTRA_AIR);
		var properties = original.world().properties;
		properties.worldHeight = 1536;
		properties.airSections = 16;
		properties.heightReference = 1024;
		var saved = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, original).getOrThrow();
		var reopened = ReleaseWorldFixture.decode(saved).copy();
		assertEquals(WorldRules.EXTRA_AIR, reopened.rulesVersion());
		assertEquals(1792, WorldHeight.get(reopened.world().properties));
		assertEquals(1.5F, WorldHeight.factor(reopened.world().properties));
		checkStoredRiver(StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION, original, reopened);
		assertEquals(saved.toString(), Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, reopened).getOrThrow().toString());
	}

	private void checkStoredRiver(int producer, Preset preset, Preset reopened) throws Exception {
		var identity = FluvialRepository.Identity.ofWorld(preset, ReleaseWorldFixture.SEED, producer);
		assertEquals(identity, FluvialRepository.Identity.ofWorld(reopened, ReleaseWorldFixture.SEED, producer));
		var river = RiverBandTest.table(RiverBandTest.straight(16));
		var h = river.header;
		var read = ReadParameters.stored();
		read.riverTable = read.riverSurface = read.valleySides = read.riverPlants = read.lakeEnds = true;
		read.poolLips = producer >= StoredFormFiles.POOL_LIPS_PROD_ALGORITHM_VERSION;
		read.bayGrass = read.shortRims = producer >= StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION;
		read.softWaters = producer >= StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION;
		var header = new StoredForm.Header(StoredFormFiles.STORED_FORM_VERSION, h.originX, h.originZ, h.spacing, h.width, h.height, identity.seaLevel(), read);
		var form = new StoredForm(header, river.tiles, river.vectors);
		var details = StoreLandmasses.details(0, form);
		String id = details.domainId();
		var files = OlderBuildFiles.write(this.temp, identity, id, ArtifactFingerprint.hashUtf8("drawn river"), form, producer);
		var entry = OlderBuildFiles.explore(this.temp, identity.inputFingerprint(), id, files, details.nodeBudget(), details.coarseLand(),
			details.enclosed(), details.riverContinents(), null);
		var before = WorldFluvialRepositoryLoaderTest.tree(this.temp);
		var artifacts = HydrologyArtifactStore.at(this.temp, LandmassStore.LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.NONE,
			HydrologyArtifactStore.Mode.WORLD);
		var reader = StoredFormReaders.require(id, entry.storedForm().storedFormVersion(), entry.storedForm().prodAlgorithmVersion());
		var keys = files.keys();
		Path raster = this.temp.resolve(keys.raster().fileName());
		var verified = reader.verifyContent(artifacts, raster, keys.raster(), keys.vectors());
		var opened = reader.open(artifacts, raster, verified.raster(), entry, 4, HydrologyParallelism.direct());
		try (var original = new FluvialReader(form); var restored = opened.reader()) {
			assertEquals(read.asMap(), restored.header().read.asMap());
			var box = entry.ownedBox();
			var drawn = new RealisticFluvialOverlay.Island(original, box.minX(), box.minZ(), box.maxX(), box.maxZ(), entry.riverContinents());
			var noises = ReleaseWorldFixture.noises(preset);
			var expected = riverColumns(preset, noises, drawn, identity.unitsPerNormalized());
			var actual = riverColumns(reopened, noises, opened, identity.unitsPerNormalized());
			assertEquals(expected.size(), actual.size());
			for (int i = 0; i < expected.size(); i++) assertEquals(expected.get(i), actual.get(i));
		}
		assertEquals(before, WorldFluvialRepositoryLoaderTest.tree(this.temp));
	}

	private static List<String> riverColumns(Preset preset, HolderGetter<Noise> noises, RealisticFluvialOverlay.Island island, int units) {
		var context = context(preset, noises, new RealisticFluvialOverlay(List.of(island), units));
		try {
			var columns = new ArrayList<String>();
			var cell = new Cell();
			int channel = 0, bank = 0;
			for (int z = 180; z <= 220; z++) {
				for (int x = 80; x <= 280; x++) {
					context.lookup.applyCell(cell.reset(), x, z, true, true);
					if (cell.fluvialLandform == FluvialLandform.CHANNEL) channel++;
					if (cell.fluvialLandform == FluvialLandform.BANK) bank++;
					columns.add(x + " " + z + " " + ReleaseWorldFixture.column(cell) + " class " + cell.fluvialClass + " flags " + cell.fluvialFlags
						+ " reach " + cell.fluvialReach + " growth " + cell.fluvialGrowth);
				}
			}
			assertTrue(channel > 0 && bank > 0, "the window must cross the channel and its banks");
			return columns;
		} finally {
			context.close();
		}
	}

	@Test
	void theRingsOfTheReleaseArePlacedFromTheTerrainWithoutReadingALandmass() throws Exception {
		Path world = unpacked(this.temp);
		Preset preset = preset();
		var noises = ReleaseWorldFixture.noises(preset);
		int x = ReleaseWorldFixture.EXPLORED.getX(), z = ReleaseWorldFixture.EXPLORED.getZ();
		try (var session = ReleaseWorldFixture.open(world, preset, noises, ignored -> {})) {
			var played = context(preset, noises, session.overlay());
			var terrain = context(preset, noises, null);
			try {
				var lookup = new StrongholdRingLookup(played);
				assertEquals(heights(terrain.lookup, x, z), StrongholdRingLookup.forRings(lookup, () -> heights(lookup, x, z)).get());
				assertTrue(session.overlay().landmasses().isEmpty(), "the ring search touched a landmass");
				assertNotEquals(heights(terrain.lookup, x, z), heights(lookup, x, z), "no river of the release lies here: nothing tested");
			} finally {
				terrain.close();
				played.close();
			}
		}
	}

	private static GeneratorContext context(Preset preset, HolderGetter<Noise> noises, FluvialOverlay overlay) {
		return GeneratorContext.makeCached(preset, noises, (int) ReleaseWorldFixture.SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, true, overlay);
	}

	/** The ground around a block, as a biome search reads it: single columns, no tile. */
	private static List<Float> heights(WorldLookup lookup, int centreX, int centreZ) {
		var heights = new ArrayList<Float>();
		var cell = new Cell();
		for (int z = centreZ - 256; z <= centreZ + 256; z += 16) {
			for (int x = centreX - 256; x <= centreX + 256; x += 16) {
				lookup.applyCell(cell.reset(), x, z, false, true);
				heights.add(cell.height);
			}
		}
		return heights;
	}

	@Test
	void theBuiltInPresetsKeepTheIdentityTheyHadInTheRelease() throws Exception {
		var presets = JsonParser.parseString(ReleaseWorldFixture.resource(ReleaseWorldFixture.PRESETS)).getAsJsonObject();
		var expected = identities();
		expected.remove(ReleaseWorldFixture.OWNER);
		assertEquals(expected.keySet(), presets.keySet());
		var actual = new TreeMap<String, String>();
		for (String name : presets.keySet()) actual.put(name, identity(name, ReleaseWorldFixture.decode(presets.get(name))));
		assertSame(expected, actual, REFUSED);
	}

	@Test
	void theOwnersPresetKeepsTheIdentityItHadInTheRelease() throws Exception {
		String file = System.getenv(ReleaseWorldFixture.OWNER_PRESET);
		assumeTrue(file != null && !file.isBlank(), ReleaseWorldFixture.OWNER_PRESET + " is not set");
		assertSame(Map.of(ReleaseWorldFixture.OWNER, identities().get(ReleaseWorldFixture.OWNER)),
			Map.of(ReleaseWorldFixture.OWNER, identity(ReleaseWorldFixture.OWNER, ReleaseWorldFixture.ownersPreset(file))), REFUSED);
	}

	@Test
	void fullExplorationContinuesAcrossTheReleaseElevenBoundary() throws Exception {
		int old = StoredFormFiles.RIVER_DELTAS_PROD_ALGORITHM_VERSION;
		int current = StoredFormFiles.PROD_ALGORITHM_VERSION;
		String root = ReleaseWorldFixture.DELTAS;
		Path world = Files.createDirectory(this.temp.resolve("world"));
		ReleaseWorldFixture.unpack(world, root);
		var preset = ReleaseWorldFixture.decode(JsonParser.parseString(ReleaseWorldFixture.resource(root + ReleaseWorldFixture.PRESET)));
		var noises = ReleaseWorldFixture.noises(preset);
		var tile = ReleaseWorldFixture.resource(root + ReleaseWorldFixture.COLUMNS).lines().toList();
		Set<String> original;
		var next = ReleaseWorldFixture.UNTOUCHED;
		try (var session = ReleaseWorldFixture.open(world, preset, noises, ignored -> {})) {
			assertEquals(1, preset.rulesVersion());
			assertEquals(old, session.store().world().prodAlgorithmVersion());
			assertEquals(0, StoreSteps.checkMark(session.store(), old));
			original = entries(session.store()).keySet();
			assertEquals(2, original.size());
			assertEquals(tile, ReleaseWorldFixture.oldTile(session.overlay(), preset, noises));
			assertFalse(session.overlay().effectiveFastMode(session.store().settings()));
			assertTrue(session.overlay().owns(next.getX(), next.getZ()));
		}
		try (var session = ReleaseWorldFixture.open(world, preset, noises, ignored -> {})) {
			var store = session.store();
			assertEquals(1, preset.rulesVersion());
			assertEquals(old, store.world().prodAlgorithmVersion());
			var all = entries(store);
			assertEquals(3, all.size());
			assertTrue(all.keySet().containsAll(original));
			for (var entry : all.values()) {
				assertEquals(original.contains(entry.domainId()) ? old : current, entry.storedForm().prodAlgorithmVersion());
				assertEquals(ComputationProfile.STANDARD, entry.profile());
			}
			assertEquals(tile, ReleaseWorldFixture.oldTile(session.overlay(), preset, noises));
			assertTrue(session.overlay().owns(next.getX(), next.getZ()));
			assertTrue(session.overlay().stats().flights().stream().allMatch(f -> f.result().equals("RECALLED")));
			assertEquals(current, StoreSteps.checkMark(store, current));
			var refusal = assertThrows(FluvialOverlayUnavailableException.class, () -> StoreSteps.checkMark(store, old));
			assertEquals(FluvialOverlayUnavailableException.Reason.UNSUPPORTED_VERSION, refusal.reason());
			assertEquals(FluvialOverlayUnavailableException.VersionDirection.NEWER, refusal.versionDirection());
		}
	}

	@ParameterizedTest
	@ValueSource(ints = { RELEASED, StoredFormFiles.COMPACT_FILES_PROD_ALGORITHM_VERSION })
	void theNextLandmassIsComputedByThisBuildAndBothAreThereAfterReopening(int producer) throws Exception {
		Path scratch = this.temp.toAbsolutePath(), log = scratch.resolve("release-world-child.log");
		// Its own memory, so that no other test of the shared JVM decides whether the landmass can be computed.
		Process child = new ProcessBuilder(TestJvm.fixedBudget("release-world", 1024, "-Djava.awt.headless=true", "-Djava.io.tmpdir=" + scratch, "-XX:-UsePerfData",
			"-cp", System.getProperty("java.class.path"), Player.class.getName(), scratch.toString(), Integer.toString(producer)))
			.directory(scratch.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
		boolean exited;
		try {
			exited = TestDeadlines.await(child, 120, TimeUnit.SECONDS);
		} finally {
			if (child.isAlive()) {
				child.destroyForcibly();
				assertTrue(TestDeadlines.await(child, 10, TimeUnit.SECONDS), "the stopped child did not exit");
			}
		}
		String output = Files.readString(log);
		assertTrue(exited, () -> "the child timed out; " + TestDeadlines.load() + "\n" + output);
		assertEquals(0, child.exitValue(), () -> "the child failed:\n" + output);
		assertTrue(Files.isRegularFile(scratch.resolve(COMPLETE)), () -> "the child did not finish its assertions:\n" + output);
	}

	/** Goes on in the world of the release: to a landmass nobody had reached, out of the world, and in again. */
	public static final class Player {
		public static void main(String[] args) throws Exception {
			int producer = Integer.parseInt(args[1]);
			String root = producer == RELEASED ? ReleaseWorldFixture.ROOT : ReleaseWorldFixture.COMPACT;
			Path scratch = Path.of(args[0]), world = Files.createDirectory(scratch.resolve("world"));
			ReleaseWorldFixture.unpack(world, root);
			ReleaseWorldFixture.bootstrap();
			Preset preset = ReleaseWorldFixture.decode(JsonParser.parseString(ReleaseWorldFixture.resource(root + ReleaseWorldFixture.PRESET)));
			var noises = ReleaseWorldFixture.noises(preset);
			var before = WorldFluvialRepositoryLoaderTest.tree(world);
			Set<String> released;
			List<String> added;
			try (var session = ReleaseWorldFixture.open(world, preset, noises, System.out::println)) {
				released = entries(session.store()).keySet();
				assertEquals(2, released.size());
				Path mark = session.store().directory().resolve(MARK);
				var marked = new TreeMap<String, Boolean>();
				StoreSteps.watch(session.store(), step -> marked.put(step, Files.exists(mark)));
				assertTrue(session.overlay().owns(ReleaseWorldFixture.UNTOUCHED.getX(), ReleaseWorldFixture.UNTOUCHED.getZ()));
				added = ReleaseWorldFixture.addedColumns(session.overlay(), preset, noises);
				assertEquals(true, marked.get("ENTRY_PARTIAL"), "the release must refuse this world before the newer landmass is in it");
				var export = session.exportService().export(ExportSelection.all(), RegistryAccess.EMPTY).toCompletableFuture().get(1, TimeUnit.MINUTES);
				assertEquals(ExportFailure.OLDER_WORLD, assertInstanceOf(ExportResult.Refused.class, export).reason());
			}
			assertReleasedFilesUntouched(before, WorldFluvialRepositoryLoaderTest.tree(world));

			try (var session = ReleaseWorldFixture.open(world, preset, noises, System.out::println)) {
				assertEquals(producer, session.store().world().prodAlgorithmVersion(), "the record of the world is never rewritten");
				assertTrue(Files.isRegularFile(session.store().directory().resolve(MARK)), "the release must refuse this world when it opens it");
				var entries = entries(session.store());
				assertEquals(3, entries.size());
				assertTrue(entries.keySet().containsAll(released));
				for (var entry : entries.values()) {
					boolean old = released.contains(entry.domainId());
					assertEquals(old ? producer : StoredFormFiles.PROD_ALGORITHM_VERSION, entry.storedForm().prodAlgorithmVersion());
					try (var opened = session.store().open(entry, 4)) {
						var read = opened.island().reader().header().read;
						assertEquals(!old || producer != RELEASED, read.heldBetweenRivers);
						assertEquals(!old, read.riverTable);
						assertEquals(!old, read.poolLips);
					}
				}
				assertEquals(added, ReleaseWorldFixture.addedColumns(session.overlay(), preset, noises), "the new landmass reads as when it was computed");
				assertRead(session, preset, noises, producer, root);
				assertTrue(session.overlay().stats().flights().stream().allMatch(flight -> flight.result().equals("RECALLED")), "nothing is computed twice");
			}
			Files.createFile(scratch.resolve(COMPLETE));
		}
	}

	/** The two landmasses of the release, whose fixture has what the comparison is there for, and their columns. */
	private static void assertRead(ExploredLandscape session, Preset preset, HolderGetter<Noise> noises) throws Exception {
		assertRead(session, preset, noises, RELEASED, ReleaseWorldFixture.ROOT);
	}

	private static void assertRead(ExploredLandscape session, Preset preset, HolderGetter<Noise> noises, int producer, String root) throws Exception {
		int streams = 0, joins = 0, lakes = 0;
		for (var entry : entries(session.store()).values()) {
			if (entry.storedForm().prodAlgorithmVersion() != producer) continue;
			try (var opened = session.store().open(entry, 4)) {
				var vectors = opened.island().reader().vectors();
				streams += vectors.streamCount;
				lakes += vectors.lakeCount;
				for (byte end : vectors.end) if (end == 0) joins++;
			}
		}
		assertEquals(List.of(2, 1, 1), List.of(streams, joins, lakes), "rivers, joins and lakes of the release");
		assertSame(lines(root + ReleaseWorldFixture.COLUMNS), numbered(ReleaseWorldFixture.columns(session.overlay(), preset, noises)), READS_DIFFERENTLY);
	}

	/** Everything the release wrote stays byte for byte. Only the index of the coarse land, which is rebuilt from it, takes in the new landmass. */
	private static void assertReleasedFilesUntouched(Map<String, String> before, Map<String, String> after) {
		var kept = new TreeMap<>(before);
		kept.keySet().removeIf(file -> file.contains("geodesic-index-v1"));
		var found = new TreeMap<>(after);
		found.keySet().retainAll(kept.keySet());
		assertEquals(kept, found);
		assertFalse(after.keySet().stream().anyMatch(file -> file.startsWith("exports")), "a refused export leaves nothing behind");
	}

	private static Map<String, LandmassEntry> entries(LandmassStore store) throws IOException {
		var entries = new TreeMap<String, LandmassEntry>();
		for (var entry : store.seeded()) entries.put(entry.domainId(), entry);
		for (var listed : store.explored()) entries.put(listed.domainId(), listed.entry());
		return entries;
	}

	private static Path unpacked(Path temp) throws IOException {
		Path world = Files.createDirectory(temp.resolve("world"));
		ReleaseWorldFixture.unpack(world);
		return world;
	}

	private static Preset preset() throws IOException {
		return ReleaseWorldFixture.decode(JsonParser.parseString(ReleaseWorldFixture.resource(ReleaseWorldFixture.PRESET)));
	}

	private static String identity(String name, Preset preset) throws IOException {
		return ReleaseWorldFixture.identity(name, preset, CanonicalSettingsFingerprint.ofWorld(preset.fluvialErosion(), RELEASED));
	}

	private static TreeMap<String, String> identities() throws IOException {
		var identities = new TreeMap<String, String>();
		ReleaseWorldFixture.resource(ReleaseWorldFixture.IDENTITIES).lines().forEach(line -> identities.put(line.substring(0, line.indexOf(' ')), line));
		return identities;
	}

	private static Map<String, String> lines(String resource) throws IOException {
		return numbered(ReleaseWorldFixture.resource(resource).lines().toList());
	}

	private static Map<String, String> numbered(List<String> lines) {
		var numbered = new TreeMap<String, String>();
		for (int line = 0; line < lines.size(); line++) numbered.put(String.format("line %04d", line + 1), lines.get(line));
		return numbered;
	}

	/** Names only what differs, and how much of it there is. */
	private static void assertSame(Map<String, String> expected, Map<String, String> actual, String rule) {
		var names = new TreeMap<>(expected);
		names.putAll(actual);
		var changed = new ArrayList<String>();
		for (String name : names.keySet()) {
			if (!java.util.Objects.equals(expected.get(name), actual.get(name))) changed.add("\n  0.0.9  " + expected.get(name) + "\n  now    " + actual.get(name));
		}
		assertTrue(changed.isEmpty(), () -> rule + changed.size() + " of " + names.size() + " differ:" + String.join("", changed.subList(0, Math.min(12, changed.size()))));
	}
}
