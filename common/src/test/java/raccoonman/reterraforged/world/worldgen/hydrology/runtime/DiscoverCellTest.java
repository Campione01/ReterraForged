package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.NearestCoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;

/** The discovery of a cell against one search of the rings for each of its blocks, over islands of every kind. */
class DiscoverCellTest {
	private static final int CELL = 16, REACH = 768;

	/** Rectangles of LAND, far enough apart to be landmasses of their own; the corners are inclusive. */
	private enum Island {
		LARGE(-400, -400, 400, 400), ACROSS_THE_STRAIT(460, -300, 900, 300),
		/** No node of the 256-block grid is on these. */
		SMALL(3100, 3100, 3140, 3150), SMALL_NEAR_LARGE(-900, 40, -860, 90), SMALL_NEGATIVE(-5000, -5010, -4960, -4980),
		/** Tiles of the LAND bits are 512 blocks wide. */
		ON_A_TILE_BORDER(8190, 4060, 8210, 4120), WEST_TWIN(5920, 1072, 5936, 1088), EAST_TWIN(6176, 1072, 6192, 1088);

		private final int minX, minZ, maxX, maxZ;

		Island(int minX, int minZ, int maxX, int maxZ) { this.minX = minX; this.minZ = minZ; this.maxX = maxX; this.maxZ = maxZ; }

		static Island at(int x, int z) {
			for (var island : values()) if (x >= island.minX && x <= island.maxX && z >= island.minZ && z <= island.maxZ) return island;
			return null;
		}

		boolean onTheCoarseGrid() {
			return Math.floorDiv(this.maxX, 256) * 256 >= this.minX && Math.floorDiv(this.maxZ, 256) * 256 >= this.minZ;
		}
	}

	private record Expected(Set<String> plans, String[] owners, boolean[] suppressed) {}

	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	private static boolean land(int x, int z) { return Island.at(x, z) != null; }

	private static CanonicalLandmassSource plain() {
		var preset = StoredFloodWorld.preset();
		return new CanonicalLandmassSource(preset, StoredFloodWorld.SEED, CanonicalWorldFixture.context(preset, StoredFloodWorld.SEED, DiscoverCellTest::land, new AtomicInteger()),
			CanonicalWorldFixture.preparation(preset, StoredFloodWorld.SEED, () -> StoredFloodWorld.AMPLE, DiscoverCellTest::land, new AtomicInteger()));
	}

	/** Around every island up to beyond its reach, on it, and in the open sea. */
	private static List<int[]> cells() {
		List<int[]> cells = new ArrayList<>();
		for (var island : Island.values()) {
			for (int dz = -1000; dz <= 1000; dz += 250) for (int dx = -1000; dx <= 1000; dx += 250) {
				cells.add(new int[] {Math.floorDiv((dx < 0 ? island.minX : island.maxX) + dx, CELL), Math.floorDiv((dz < 0 ? island.minZ : island.maxZ) + dz, CELL)});
			}
			// Where the reach ends.
			for (int more = -2; more <= 1; more++) cells.add(new int[] {Math.floorDiv(island.maxX + REACH, CELL) + more, Math.floorDiv(island.minZ, CELL)});
		}
		for (int i = 0; i < 20; i++) cells.add(new int[] {-40_000 / CELL + 97 * i, 1900 - 211 * i});
		return cells;
	}

	/** The search as it was: every block for itself, coarse LAND first, then the 16-block grid. */
	private static Expected expected(int cellX, int cellZ, Map<Island, String> ids) {
		TerrainSurfaceSampler terrain = (x, z, output) -> output.set(1, land(x, z) ? 1 : 0, 0.25F, 0.5F, 0, 0);
		var coarse = new NearestCoarseLand(256, terrain, () -> false);
		var fine = new NearestCoarseLand(CELL, terrain, () -> false);
		int x = cellX * CELL, z = cellZ * CELL;
		Set<String> plans = new TreeSet<>();
		// The fixtures are disjoint rectangles. Opposite corners suffice to put the entire ring on one island.
		var inside = Island.at(x - CELL, z - CELL);
		if (inside != null && inside == Island.at(x + 2 * CELL, z + 2 * CELL)) {
			String[] owners = new String[CELL * CELL];
			Arrays.fill(owners, ids.get(inside));
			return new Expected(Set.of(ids.get(inside)), owners, new boolean[owners.length]);
		}
		for (int gz = Math.floorDiv(z - REACH, 256); gz <= Math.floorDiv(z + CELL + REACH, 256); gz++) {
			for (int gx = Math.floorDiv(x - REACH, 256); gx <= Math.floorDiv(x + CELL + REACH, 256); gx++) {
				long dx = Math.max(x - gx * 256, Math.max(0, gx * 256 - (x + CELL - 1))), dz = Math.max(z - gz * 256, Math.max(0, gz * 256 - (z + CELL - 1)));
				if (dx * dx + dz * dz <= REACH * REACH && land(gx * 256, gz * 256)) plans.add(ids.get(Island.at(gx * 256, gz * 256)));
			}
		}
		String[] owners = new String[CELL * CELL];
		boolean[] suppressed = new boolean[owners.length];
		for (int dz = 0; dz < CELL; dz++) for (int dx = 0; dx < CELL; dx++) {
			int at = dz * CELL + dx, px = x + dx, pz = z + dz;
			owners[at] = LandmassSource.CellDiscovery.UNOWNED;
			var here = Island.at(px, pz);
			if (here != null) owners[at] = ids.get(here);
			else {
				var node = coarse.nearestWithin(px, pz, REACH);
				suppressed[at] = node.isPresent();
				if (node.isPresent()) owners[at] = ids.get(island(node.getAsLong(), 256));
				else if ((node = fine.nearestWithin(px, pz, REACH)).isPresent()) {
					var island = island(node.getAsLong(), CELL);
					if (!island.onTheCoarseGrid()) owners[at] = ids.get(island);
				}
			}
			if (!owners[at].isEmpty()) plans.add(owners[at]);
		}
		return new Expected(plans, owners, suppressed);
	}

	private static Island island(long node, int spacing) {
		return Island.at(HydrologyDomainDescriptor.unpackX(node) * spacing, HydrologyDomainDescriptor.unpackZ(node) * spacing);
	}

	/** @param stored a cell that the store answers alone names the owner without the suppression */
	private static void compare(int[] cell, Expected expected, LandmassSource.CellDiscovery found, boolean stored) {
		String name = "cell " + cell[0] + ", " + cell[1];
		assertEquals(expected.plans(), new TreeSet<>(found.plans().stream().map(LandmassSource.Plan::id).toList()), name);
		var exact = found.exactOwnership();
		assertNotNull(exact, name);
		int[] starts = exact.starts();
		String[] owners = new String[CELL * CELL];
		boolean[] suppressed = new boolean[owners.length];
		for (int run = 0; run < starts.length; run++) {
			int end = run + 1 < starts.length ? starts[run + 1] : owners.length;
			Arrays.fill(owners, starts[run], end, exact.owners()[run]);
			Arrays.fill(suppressed, starts[run], end, exact.regularSeaSuppression()[run]);
		}
		assertArrayEquals(expected.owners(), owners, name);
		if (!stored || starts.length > 1) assertArrayEquals(expected.suppressed(), suppressed, name);
		assertNull(exact.unattachedRuns(), name);
	}

	@Test
	void aDryPatchInsideALakeBelongsToTheSurroundingIslandBeforeAndAfterPublication(@TempDir Path directory) throws Exception {
		// All sixteen aligned nodes belong to the mainland. The block at (8,8) has no LAND path to any of them.
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 1024 && Math.abs(z) <= 1024
			&& (x < 5 || x > 11 || z < 5 || z > 11 || x == 8 && z == 8);
		try (var world = StoredFloodWorld.open(directory, land)) {
			var initial = world.source.discoverCell(0, 0, 0);
			var before = initial.exactOwnership();
			assertArrayEquals(new int[] { 0 }, before.starts());
			assertArrayEquals(new String[] { initial.plans().getFirst().id() }, before.owners());
			assertArrayEquals(new boolean[] { false }, before.regularSeaSuppression());
			world.awaitPublications();
			assertEquals(before.owners()[0], world.source.screenGeometry().page(0, 0).owner(0, 0));
			var samples = new AtomicInteger();
			var after = world.source.discoverCell(0, 0, 0, () -> false, samples::incrementAndGet).exactOwnership();
			assertEquals(0, samples.get());
			assertArrayEquals(before.starts(), after.starts());
			assertArrayEquals(before.owners(), after.owners());
			assertArrayEquals(before.regularSeaSuppression(), after.regularSeaSuppression());
			assertEquals(before.unattachedRuns(), after.unattachedRuns());
		}
	}

	@Test
	void aWitnessAcrossTheRimAndTheNextCellShareOnlyRawLand() {
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		try {
			var pool = new DiscoveryLand.Pool();
			var terrain = TerrainSurfaceSampler.heightmap(context.generator.getHeightmap());
			var calls = new AtomicInteger();
			var checked = new CanonicalLandmassResolver.CheckedTerrain(terrain, calls::incrementAndGet);
			var expected = new TerrainSurfaceSampler.Sample();
			var actual = new TerrainSurfaceSampler.Sample();
			int left = 4800, top = 22672;
			var first = pool.take(checked);
			assertNotNull(first);
			first.sample(left, top + 9, actual);
			pool.release(first);
			var next = pool.take(checked);
			assertNotNull(next);
			next.fill(left, top, () -> {});
			for (int z = top; z < top + CELL; z++) for (int x = left; x < left + CELL; x++) {
				terrain.sample(x, z, expected);
				next.sample(x, z, actual);
				assertEquals(expected.land(), actual.land());
			}
			assertEquals(CELL * CELL, calls.get());
			// Same page index. A different cell must not see the first cell's answers.
			next.sample(left + 128, top + 9, actual);
			terrain.sample(left + 128, top + 9, expected);
			assertEquals(expected.land(), actual.land());
			assertEquals(CELL * CELL + 1, calls.get());
			pool.release(next);
		} finally {
			context.close();
		}
	}

	@Test
	void everyCellHasTheAnswersOfASearchForEachBlock(@TempDir Path directory) throws Exception {
		Map<Island, String> ids = new LinkedHashMap<>();
		try (var reference = plain()) {
			for (var island : Island.values()) {
				int x = Math.ceilDiv(island.minX, CELL) * CELL, z = Math.ceilDiv(island.minZ, CELL) * CELL;
				String id = reference.landOwner(x, z);
				assertFalse(id == null || id.isEmpty(), island + " has an owner");
				ids.put(island, id);
			}
			assertEquals(Island.values().length, Set.copyOf(ids.values()).size());
		}
		var cells = cells();
		List<Expected> expected = new ArrayList<>();
		int sea = 0, fineOnly = 0;
		for (int[] cell : cells) {
			var answer = expected(cell[0], cell[1], ids);
			expected.add(answer);
			if (answer.plans().isEmpty()) sea++;
			else if (Arrays.asList(answer.owners()).contains(ids.get(Island.SMALL))) fineOnly++;
		}
		System.out.printf("[cells] %d cells, %d without a landmass, %d with the small island%n", cells.size(), sea, fineOnly);
		assertTrue(cells.size() > 600 && sea > 50 && fineOnly > 20);

		// Bits that nobody knows yet, then the same cells again.
		try (var source = plain()) {
			for (int pass = 0; pass < 2; pass++) for (int i = 0; i < cells.size(); i++) {
				compare(cells.get(i), expected.get(i), source.discoverCell(cells.get(i)[0], cells.get(i)[1], 0), false);
			}
		}
		// Two threads at once from the two ends, over a store that fills meanwhile.
		try (var world = StoredFloodWorld.open(directory, DiscoverCellTest::land); var threads = Executors.newFixedThreadPool(2)) {
			var work = threads.invokeAll(List.of(walk(world, cells, expected, 1), walk(world, cells, expected, -1)));
			for (var walked : work) walked.get();
		}
	}

	private static Callable<Void> walk(StoredFloodWorld world, List<int[]> cells, List<Expected> expected, int step) {
		return () -> {
			for (int i = step > 0 ? 0 : cells.size() - 1; i >= 0 && i < cells.size(); i += step) {
				compare(cells.get(i), expected.get(i), world.source.discoverCell(cells.get(i)[0], cells.get(i)[1], 0), true);
			}
			return null;
		};
	}
}
