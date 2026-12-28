package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.test.TestJvm;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CanonicalSettingsFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreSteps;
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
