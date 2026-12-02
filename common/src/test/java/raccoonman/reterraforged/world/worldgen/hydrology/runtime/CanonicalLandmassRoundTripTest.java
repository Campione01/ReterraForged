package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSchedulerTest.await;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.DomainArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExploredLandscape;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;

/** Canonical source, actual preparation and the world's real store, from discovery through reopening. */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CanonicalLandmassRoundTripTest {
	private static final long SEED = 42;
	private static final FluvialQuality QUALITY = FluvialQuality.DRAFT;
	private static final int FINE_MIN_X = 4112, FINE_MAX_X = 4752;
	private static final int SMALL_X = 8256, SMALL_Z = 64;
	private static final Point[] FINE = {new Point(4144, 48), new Point(4401, 329), new Point(4720, 624)};
	private static final Point[] ATTACHED = {new Point(736, 64), new Point(849, 97), new Point(977, 113), new Point(1008, 56)};

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void fineOnlyIslandIsComputedRecalledAndRepairedUnderTheSameIdentity(@TempDir Path directory) throws Exception {
		Preset preset = preset();
		var identity = FluvialRepository.Identity.of(preset, SEED);
		var store = createStore(directory, identity);
		String id;
		LandmassEntry saved;
		int[] expected;
		Session initial = session(preset, store);
		try (var world = initial.world()) {
			var plan = assertPlan(initial.source(), LandmassKind.FINE_ONLY, FINE);
			id = plan.id();
			assertEquals(FINE_MIN_X, plan.startBlockX());
			assertEquals(16, plan.startBlockZ());
			assertEquals(1677, plan.coarseLand().size(), "41 by 41 fine sites minus the four coarse holes");
			long buildsBeforeCompute = initial.source().geodesicBuilds();
			assertTrue(buildsBeforeCompute > 0, "the first lookup must build the complete region");
			assertTrue(initial.source().locate(17, 1).isEmpty(), "the island has no coarse site at the interior hole");
			assertEquals(LandmassStore.State.ABSENT, store.lookup(id).state());
			assertFalse(world.overlay().ready(FINE[0].x, FINE[0].z, FINE[0].x, FINE[0].z));
			request(world.overlay(), FINE[0], LandmassPriority.FAR_VIEW);
			expected = answers(world.overlay(), identity, FINE);
			saved = committed(store, id, plan, false, world.overlay());
			assertEquals(1, initial.computes().get());
			assertEquals(buildsBeforeCompute, initial.source().geodesicBuilds(), "compute must reuse the region discovery already completed");
		}
		assertEquals(1, initial.probeCloses().get());
		assertArrayEquals(expected, answers(initial.world().overlay(), identity, FINE), "closing metadata must preserve published read-layer answers");
		assertThrows(CancellationException.class, () -> initial.source().discoverCell(12345, 12345, 0));
		initial.source().close();
		assertEquals(1, initial.probeCloses().get(), "source closure must be idempotent");

		LandmassStore reopened = LandmassStore.open(directory, identity, ignored -> {});
		Session second = session(preset, reopened);
		try (var world = second.world()) {
			var plan = assertPlan(second.source(), LandmassKind.FINE_ONLY, FINE);
			assertEquals(id, plan.id());
			assertArrayEquals(expected, answers(world.overlay(), identity, FINE));
			assertEquals(saved.hash(), committed(reopened, id, plan, true, world.overlay()).hash());
			assertEquals(0, second.computes().get());
			assertEquals(0L, second.source().geodesicBuilds(), "reopening must use persisted geometry instead of a new region flood");
		}
		assertEquals(1, second.probeCloses().get());

		Path file = reopened.directory().resolve(saved.fileName());
		byte[] good = Files.readAllBytes(file);
		byte[] bad = good.clone();
		bad[bad.length - 1] ^= 0x10;
		Files.write(file, bad);
		LandmassStore damaged = LandmassStore.open(directory, identity, ignored -> {});
		assertEquals(LandmassStore.State.DAMAGED, damaged.lookup(id).state());
		Session repair = session(preset, damaged);
		try (var world = repair.world()) {
			assertArrayEquals(expected, answers(world.overlay(), identity, FINE));
			var repaired = committed(damaged, id, assertPlan(repair.source(), LandmassKind.FINE_ONLY, FINE), false, world.overlay());
			assertEquals(saved.storedForm().storedFormHash(), repaired.storedForm().storedFormHash());
			assertEquals(saved.hash(), repaired.hash());
			assertEquals(1, repair.computes().get(), "one real compute repairs the damaged entry");
			assertEquals(0L, repair.source().geodesicBuilds(), "entry repair must adopt the intact persisted region");
			assertArrayEquals(good, Files.readAllBytes(file));
		}
		assertEquals(1, repair.probeCloses().get());
		assertEquals(LandmassStore.State.COMMITTED, LandmassStore.open(directory, identity, ignored -> {}).lookup(id).state());
	}

	@Test
	void attachedIslandReopensAsAWholeAndUnownedSmallIslandDoesNotSchedule(@TempDir Path directory) throws Exception {
		// Keep the real memory admission at 512 MiB without charging this fixture for earlier suites' retained test state.
		Path scratch = directory.toAbsolutePath();
		Path log = scratch.resolve("attached-roundtrip-child.log");
		Path java = Path.of(System.getProperty("java.home"), "bin", "java");
		Process child = new ProcessBuilder(java.toString(), "-Xmx512m", "-Djava.awt.headless=true", "-Djava.io.tmpdir=" + scratch,
			"-XX:-UsePerfData", "-cp", System.getProperty("java.class.path"), AttachedRoundTripChild.class.getName(), scratch.toString())
			.directory(scratch.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
		boolean exited;
		try {
			exited = child.waitFor(100, TimeUnit.SECONDS);
		} finally {
			if (child.isAlive()) {
				child.destroyForcibly();
				assertTrue(child.waitFor(10, TimeUnit.SECONDS), "the stopped attached-islet child did not exit");
			}
		}
		String output = Files.readString(log, StandardCharsets.UTF_8);
		assertTrue(exited, () -> "attached-islet child timed out:\n" + output);
		assertEquals(0, child.exitValue(), () -> "attached-islet child failed:\n" + output);
		assertTrue(Files.isRegularFile(scratch.resolve("attached-roundtrip.complete")), () -> "round trip did not finish:\n" + output);
	}

	public static final class AttachedRoundTripChild {
		public static void main(String[] args) throws Exception {
			Path scratch = Path.of(args[0]);
			bootstrapMinecraft();
			assertAttachedRoundTrip(scratch);
			Files.createFile(scratch.resolve("attached-roundtrip.complete"));
		}
	}

	private static void assertAttachedRoundTrip(Path directory) throws Exception {
		Preset preset = preset();
		var identity = FluvialRepository.Identity.of(preset, SEED);
		var store = createStore(directory, identity);
		Session initial = session(preset, store);
		String id;
		int[] expected;
		LandmassEntry saved;
		try (var world = initial.world()) {
			// This disconnected 5 by 5 fine component is far from all coarse sites and below the area threshold.
			assertTrue(initial.source().discoverCell(Math.floorDiv(SMALL_X, initial.source().discoveryCellSize()),
				Math.floorDiv(SMALL_Z, initial.source().discoveryCellSize()), 0).plans().isEmpty());
			assertUnowned(world.overlay(), identity, new Point(SMALL_X, SMALL_Z));
			assertUnowned(world.overlay(), identity, new Point(SMALL_X + 1, SMALL_Z + 1));
			assertTrue(store.explored().isEmpty());
			assertEquals(0, initial.computes().get());

			var plan = assertPlan(initial.source(), LandmassKind.COARSE, ATTACHED);
			id = plan.id();
			assertEquals(id, initial.source().locate(0, 0).getFirst().id());
			assertEquals(1, plan.coarseLand().size(), "the attached component does not add an identity site");
			assertEquals(LandmassStore.State.ABSENT, store.lookup(id).state());
			assertTrue(ATTACHED[2].x > 768);
			// The final point has only SEA corners. It reaches an owned fixed-grid donor in 24 raw steps.
			request(world.overlay(), ATTACHED[3], LandmassPriority.PREGENERATION);
			expected = answers(world.overlay(), identity, ATTACHED);
			assertTrue(world.overlay().owns(0, 0));
			saved = committed(store, id, plan, false, world.overlay());
			assertEquals(1, initial.computes().get());
		}
		assertEquals(1, initial.probeCloses().get());

		LandmassStore reopened = LandmassStore.open(directory, identity, ignored -> {});
		Session second = session(preset, reopened);
		try (var world = second.world()) {
			var plan = assertPlan(second.source(), LandmassKind.COARSE, ATTACHED);
			assertEquals(id, plan.id());
			assertArrayEquals(expected, answers(world.overlay(), identity, ATTACHED));
			assertEquals(saved.hash(), committed(reopened, id, plan, true, world.overlay()).hash());
			assertUnowned(world.overlay(), identity, new Point(SMALL_X, SMALL_Z));
			assertEquals(0, second.computes().get());
			assertEquals(0L, second.source().geodesicBuilds(), "attached and unowned regions must both survive reopening");
		}
		assertEquals(1, second.probeCloses().get());
	}

	private static LandmassEntry committed(LandmassStore store, String id, LandmassSource.Plan plan, boolean recalled,
		LazyFluvialOverlay overlay) throws IOException {
		var found = store.lookup(id);
		assertEquals(LandmassStore.State.COMMITTED, found.state());
		var entry = assertReady(found.entry());
		assertEquals(LandmassEntry.Origin.EXPLORED, entry.origin());
		assertEquals(QUALITY.nodeBudget(), entry.nodeBudget());
		assertEquals(plan.coarseLand().spacing(), entry.coarseLand().spacing());
		var codec = new DomainArtifactSerializer();
		assertArrayEquals(codec.serialize(plan.identity()), codec.serialize(entry.descriptor()));
		var explored = store.explored();
		assertEquals(List.of(id), explored.stream().map(LandmassStore.Listed::domainId).toList());
		assertEquals(entry.hash(), explored.getFirst().entry().hash());
		var status = overlay.status().landmasses().stream().filter(item -> id.equals(item.id())).findFirst().orElseThrow();
		assertEquals(ExplorationStatus.State.READY, status.state());
		assertEquals(plan.identityKind(), status.identityKind());
		assertEquals(plan.coarseLand().spacing(), status.identitySpacing());
		assertEquals(recalled, status.recalled());
		assertTrue(status.bytes() > 0);
		return entry;
	}

	private static LandmassEntry assertReady(LandmassEntry entry) {
		assertNotNull(entry);
		assertTrue(entry.ready(), () -> "refused: " + entry.refusalKind());
		return entry;
	}

	private static LandmassSource.Plan assertPlan(CanonicalLandmassSource source, LandmassKind kind, Point... starts) {
		LandmassSource.Plan previous = null;
		for (Point start : starts) {
			var found = source.discoverCell(Math.floorDiv(start.x, source.discoveryCellSize()),
				Math.floorDiv(start.z, source.discoveryCellSize()), 0).plans().stream()
				.filter(plan -> plan.identityKind() == kind).toList();
			assertEquals(1, found.size(), () -> "canonical plans near " + start + ": " + found);
			var current = found.getFirst();
			if (previous != null) {
				assertEquals(previous.id(), current.id());
				assertArrayEquals(previous.coarseLand().nodes(), current.coarseLand().nodes());
			}
			previous = current;
		}
		return previous;
	}

	private static void request(LazyFluvialOverlay overlay, Point point, LandmassPriority priority) throws InterruptedException {
		overlay.request(point.x, point.z, point.x, point.z, priority);
		await(() -> overlay.ready(point.x, point.z, point.x, point.z), "the requested canonical landmass is ready");
	}

	private static int[] answers(LazyFluvialOverlay overlay, FluvialRepository.Identity identity, Point[] points) {
		int[] result = new int[points.length * 4];
		for (int i = 0; i < points.length; i++) {
			Point p = points[i];
			assertTrue(overlay.owns(p.x, p.z), () -> "missing ownership at " + p + ": " + overlay.status().landmasses());
			Cell cell = terrainCell(identity, p);
			overlay.mark(cell, p.x, p.z);
			overlay.compose(cell, p.x, p.z);
			result[4 * i] = Float.floatToRawIntBits(cell.height);
			result[4 * i + 1] = Float.floatToRawIntBits(cell.fluvialWaterLevel);
			result[4 * i + 2] = cell.fluvialLandform;
			result[4 * i + 3] = cell.terrain.getId();
		}
		return result;
	}

	private static void assertUnowned(LazyFluvialOverlay overlay, FluvialRepository.Identity identity, Point p) {
		Cell cell = terrainCell(identity, p);
		float height = cell.height;
		assertFalse(overlay.owns(p.x, p.z));
		assertFalse(overlay.suppressesLegacyRivers(cell, p.x, p.z));
		overlay.mark(cell, p.x, p.z);
		assertFalse(overlay.compose(cell, p.x, p.z));
		assertEquals(height, cell.height);
		assertEquals(TerrainType.FLATS, cell.terrain);
	}

	private static Cell terrainCell(FluvialRepository.Identity identity, Point p) {
		Cell cell = new Cell();
		cell.height = (float) (identity.seaLevel() / identity.unitsPerNormalized()) + .05F + Math.floorMod(p.x + p.z, 7) / 4096F;
		cell.terrain = TerrainType.FLATS;
		return cell;
	}

	private static LandmassStore createStore(Path directory, FluvialRepository.Identity identity) throws IOException, FluvialOverlayUnavailableException {
		LandmassStore.create(directory, identity, QUALITY.nodeBudget()).finish();
		var store = LandmassStore.open(directory, identity, ignored -> {});
		store.saveSettings(store.settings().withWorkers(2, 2));
		return store;
	}

	private static Preset preset() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = QUALITY;
		return preset;
	}

	private static Session session(Preset preset, LandmassStore store) throws IOException {
		var computes = new AtomicInteger();
		var probeCloses = new AtomicInteger();
		var source = new CanonicalLandmassSource(preset, SEED,
			CanonicalWorldFixture.context(preset, SEED, CanonicalLandmassRoundTripTest::land, probeCloses),
			CanonicalWorldFixture.preparation(preset, SEED, () -> 384L << 20, CanonicalLandmassRoundTripTest::land, computes));
		return new Session(new ExploredLandscape(store, source, source.bitmap(), store.identity().unitsPerNormalized(), QUALITY, 4,
			ignored -> {}, ignored -> {}), source, computes, probeCloses);
	}

	private static boolean land(int x, int z) {
		return Math.abs(x) <= 160 && Math.abs(z) <= 160
			|| x >= 736 && x <= 992 && z >= 48 && z <= 144
			|| x > 992 && x <= 1016 && z == 56
			|| x >= FINE_MIN_X && x <= FINE_MAX_X && z >= 16 && z <= 656 && (x % 256 != 0 || z % 256 != 0)
			|| Math.abs(x - SMALL_X) <= 32 && Math.abs(z - SMALL_Z) <= 32;
	}

	private record Point(int x, int z) {}
	private record Session(ExploredLandscape world, CanonicalLandmassSource source, AtomicInteger computes, AtomicInteger probeCloses) {}
}
