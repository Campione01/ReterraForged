package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealIslandFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RepositoryFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.CanonicalRepositoryFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CoarseLandBitmap;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CoarseMask;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.ExplorationStatus;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay;

/**
 * The world loader opens a landscape that follows exploration for the game, and the seeded landmass of the editor's bundle (the real
 * island of the default preset) is opened from the world's store on its first touch, through the path of every committed landmass,
 * and never computed.
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = 300 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ExploredLandscapeTest {
	@TempDir
	static Path temp;
	static RealIslandFixture fixture;
	static CanonicalRepositoryFiles files;
	static Path bundle;
	static int worlds;

	@BeforeAll
	static void setUp() throws IOException {
		FluvialTransportTestBootstrap.bootstrap();
		fixture = RealIslandFixture.get();
		RepositoryFiles legacy = RepositoryFiles.write(fixture, temp.resolve("preview"));
		// D9 migrates transport identity only; zero-compute and bit-level reader assertions below remain the acceptance oracle.
		files = CanonicalRepositoryFiles.rekey(legacy.store, legacy.manifest, legacy.identity, CanonicalRepositoryFiles.resolve(fixture),
			temp.resolve("canonical-preview"), fixture.preset.fluvialErosion().quality.nodeBudget());
		Path pack = temp.resolve("pack");
		WorldFluvialBundleExporter.exportPreparedV4(pack, files.store(), files.manifest(), files.metadata(),
			FluvialTransportIdentities.active(request(temp, true)));
		bundle = pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
	}

	@AfterAll
	static void releaseFixture() {
		fixture = null;
		files = null;
	}

	final List<String> info = new CopyOnWriteArrayList<>(), warn = new CopyOnWriteArrayList<>();

	WorldFluvialRepositoryLoader loader() {
		WorldFluvialRepositoryLoader.BundleSource source = WorldFluvialRepositoryLoaderTest.directory(bundle);
		return new WorldFluvialRepositoryLoader(request -> source, 8, this.info::add, this.warn::add);
	}

	static Path world() throws IOException {
		Path root = temp.resolve("world-" + worlds++);
		Files.createDirectories(root);
		return root;
	}

	static FluvialOverlayRequest request(Path world, boolean noises) {
		return new FluvialOverlayRequest(world, null, WorldFluvialBinding.DIMENSION_ID, RealIslandFixture.SEED, fixture.preset, noises ? fixture.noise : null);
	}

	// The stored reader fixture's actual canonical identity; this source only routes it and is forbidden to solve it again.
	static final class SeededSource implements LandmassSource {
		final CoarseMask mask;
		final Plan plan;
		final AtomicInteger locates = new AtomicInteger(), computes = new AtomicInteger();

		SeededSource() {
			var descriptor = files.descriptor();
			this.mask = CoarseMask.of(descriptor.coarseSpacing(), descriptor.coarseLandMask());
			this.plan = new Plan(descriptor.id().value(), CoarseMask.pack(descriptor.canonicalAnchorX() / descriptor.coarseSpacing(),
				descriptor.canonicalAnchorZ() / descriptor.coarseSpacing()), this.mask, null, descriptor);
		}

		CoarseLandBitmap bitmap() {
			return new CoarseLandBitmap((blockX, blockZ) -> this.mask.contains(Math.floorDiv(blockX, this.mask.spacing()), Math.floorDiv(blockZ, this.mask.spacing())));
		}

		@Override public boolean supportsCellDiscovery() { return true; }

		@Override
		public CellDiscovery discoverCell(int cellX, int cellZ, int reachBlocks) {
			this.locates.incrementAndGet();
			return new CellDiscovery(List.of(this.plan), null);
		}

		@Override
		public List<Plan> locate(int gridX, int gridZ) {
			this.locates.incrementAndGet();
			return List.of(this.plan);
		}

		@Override
		public Outcome compute(Plan plan, Work work) {
			this.computes.incrementAndGet();
			throw new AssertionError("the seeded landmass " + plan.id() + " was computed");
		}
	}

	@Test
	void theGameGetsALandscapeThatFollowsExplorationAndToolsTheSeededLandmassesAlone() throws Exception {
		Path world = world();
		FluvialOverlaySource.Loaded loaded = this.loader().open(request(world, true));
		ExploredLandscape landscape = assertInstanceOf(ExploredLandscape.class, loaded.session());
		try {
			LazyFluvialOverlay overlay = assertInstanceOf(LazyFluvialOverlay.class, loaded.overlay());
			assertSame(landscape.overlay(), overlay, "the level generates with another object than the session's");
			assertTrue(overlay.landmasses().isEmpty(), "opening located or computed a landmass");
			assertTrue(landscape.orphansAtOpen().isEmpty());
			assertEquals(FluvialWorldPolicy.FOLLOWS_EXPLORATION, landscape.policy());
			assertEquals(1, landscape.store().seeded().size());
			assertTrue(fixture.preset.rivers().rillsEnabled);
			assertNull(landscape.store().seeded().getFirst().rills());
			assertFalse(ExploredLandscape.authorsRills(landscape.store(), fixture.preset), "older worlds without a companion keep the core-only profile");
		} finally {
			landscape.close();
		}
		// Closed: an undecided cell fails at once instead of waiting.
		assertThrows(LandmassUnavailableException.class, () -> loaded.overlay().owns(fixture.box[0] + 10, fixture.box[1] + 10));
		assertTrue(this.info.stream().anyMatch(line -> line.contains("REALISTIC exploration of") && line.contains("closed in")), this.info.toString());
		// A tool without the noise registry opens the committed seeds and still owns a world session.
		var reopened = new WorldFluvialRepositoryLoader(request -> name -> {
			throw new AssertionError("A reopened world tried to read " + name);
		}, 8, this.info::add, this.warn::add);
		FluvialOverlaySource.Loaded tool = reopened.open(request(world, false));
		try (var session = assertInstanceOf(FluvialWorldSession.class, tool.session())) {
			assertEquals(FluvialWorldPolicy.FOLLOWS_EXPLORATION, session.policy());
			assertEquals(1, session.store().seeded().size());
			assertFalse(tool.overlay() instanceof LazyFluvialOverlay);
			int owned = 0;
			for (int z = fixture.box[1]; z <= fixture.box[3]; z += 37) {
				for (int x = fixture.box[0]; x <= fixture.box[2]; x += 37) {
					assertEquals(fixture.overlay.owns(x, z), tool.overlay().owns(x, z), "ownership at " + x + "," + z);
					owned += fixture.overlay.owns(x, z) ? 1 : 0;
				}
			}
			assertTrue(owned > 100);
		}
		assertTrue(this.warn.isEmpty(), this.warn.toString());
	}

	@Test
	void anEmptySeededRillCompanionActivatesExplorationOnImportAndReopen(@TempDir Path directory) throws Exception {
		Path world = world();
		var request = request(world, true);
		var source = files.manifest();
		var island = source.island(0);
		var key = RillPlanArtifact.write(files.store(), island.domainId(), island.storedFormHash(), RillPlan.EMPTY);
		var manifest = WorldFluvialManifest.V3.create(source.worldSeed(), source.inputFingerprint(), source.settingsFingerprint(),
			new WorldFluvialManifest.IslandEntryV3[] { island.withRills(key) });
		WorldFluvialBundleExporter.exportPreparedV4(directory, files.store(), manifest, files.metadata(), FluvialTransportIdentities.active(request));
		var bundleSource = WorldFluvialRepositoryLoaderTest.directory(directory.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY));
		var loader = new WorldFluvialRepositoryLoader(ignored -> bundleSource, 8, this.info::add, this.warn::add);
		try (var session = assertInstanceOf(ExploredLandscape.class, loader.open(request).session())) {
			var seeded = session.store().seeded().getFirst();
			assertEquals(key, seeded.rills());
			assertSame(RillPlan.EMPTY, session.store().readRills(seeded));
			assertTrue(ExploredLandscape.authorsRills(session.store(), request.preset()));
			var disabled = request.preset().copy();
			disabled.rivers().rillsEnabled = false;
			assertFalse(ExploredLandscape.authorsRills(session.store(), disabled));
			assertTrue(session.overlay().landmasses().isEmpty());
		}
		var reopened = new WorldFluvialRepositoryLoader(ignored -> name -> {
			throw new AssertionError("A reopened authored world tried to read " + name);
		}, 8, this.info::add, this.warn::add);
		try (var session = assertInstanceOf(ExploredLandscape.class, reopened.open(request).session())) {
			assertTrue(ExploredLandscape.authorsRills(session.store(), request.preset()));
			assertTrue(session.overlay().landmasses().isEmpty());
		}
	}

	// Every lookup of the verified seed hits this cache, so counting disk reads would miss a second lookup for logging.
	private static AtomicInteger countSeededLookups(LandmassStore store) throws ReflectiveOperationException {
		var slots = LandmassStore.class.getDeclaredField("seededSlots");
		slots.setAccessible(true);
		var lookups = new AtomicInteger();
		slots.set(store, new HashMap<Object, Object>((Map<?, ?>) slots.get(store)) {
			@Override
			public Object get(Object key) {
				lookups.incrementAndGet();
				return super.get(key);
			}
		});
		return lookups;
	}

	@Test
	void theSeededLandmassOpensFromTheStoreOnItsFirstTouchAndIsNeverComputed() throws Exception {
		Path world = world();
		// The first start imports the bundle: one seeded entry.
		var request = request(world, false);
		this.loader().verify(request);
		LandmassStore store = LandmassStore.openSealed(WorldFluvialRepositoryLoader.storeRoot(world, WorldFluvialBinding.DIMENSION_ID),
			files.identity(), files.descriptor().presetFingerprint(), FluvialTransportIdentities.active(request), this.warn::add);
		SeededSource source = new SeededSource();
		ExploredLandscape landscape = new ExploredLandscape(store, source, source.bitmap(), store.identity().unitsPerNormalized(), fixture.preset.fluvialErosion().quality,
			8, this.info::add, this.warn::add);
		try {
			AtomicInteger lookups = countSeededLookups(store);
			LazyFluvialOverlay overlay = landscape.overlay();
			Cell expected = new Cell(), actual = new Cell();
			int compared = 0, owned = 0;
			for (int z = fixture.box[1]; z <= fixture.box[3]; z += 37) {
				for (int x = fixture.box[0]; x <= fixture.box[2]; x += 37) {
					boolean owns = fixture.overlay.owns(x, z);
					assertEquals(owns, overlay.owns(x, z), "ownership at " + x + "," + z);
					owned += owns ? 1 : 0;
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
			assertTrue(compared > 100 && owned > 100, compared + " compared, " + owned + " owned");
			assertEquals(0, source.computes.get(), "the seeded landmass was computed");
			ExplorationStatus.Entry entry = overlay.status().landmasses().get(0);
			assertEquals(files.descriptor().id().value(), entry.id());
			assertSame(ExplorationStatus.State.READY, entry.state());
			assertTrue(entry.recalled(), "the seeded landmass was not taken from the store");
			assertTrue(overlay.stats().flights().stream().allMatch(flight -> flight.result().equals("RECALLED")), overlay.stats().flights().toString());
			assertEquals(1, lookups.get(), "logging a successful recall must not look up the entry again");
			String opened = "REALISTIC landmass " + source.plan.id() + " at " + source.plan.startBlockX() + ", " + source.plan.startBlockZ()
				+ " opened from the world's store (seeded, " + fixture.preset.fluvialErosion().quality.name() + ") in ";
			assertEquals(1, this.info.stream().filter(line -> line.startsWith(opened) && line.substring(opened.length()).matches("[0-9]+ ms")).count(), this.info.toString());
		} finally {
			landscape.close();
		}
		assertTrue(this.warn.isEmpty(), this.warn.toString());
	}
}
