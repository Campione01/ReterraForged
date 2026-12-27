package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class SubgridLandSearchTest {
	@Test
	void shorelineLandPathRejectsAnUnreachableNearDonorAndReachesTheFartherOne() {
		Land land = (x, z) -> x == 0 && z == 0 || z == 1 && x >= 1 && x <= 16 || x == 16 && z >= 1 && z <= 16;
		for (boolean reverse : new boolean[] {false, true}) {
			var checked = new ArrayList<Site>();
			var result = new SubgridLandSearch(reverse).findDetailed(1, 1, terrain(land), (x, z) -> {
				assertOwnedCandidate(land, x, z);
				checked.add(new Site(x, z));
				return true;
			}, () -> false);
			assertEquals(new SubgridLandSearch.Hit(16, 16, 30), result.hit());
			assertEquals(30, result.completedSteps());
			assertEquals(31, result.landVisited());
			assertEquals(List.of(new Site(16, 16)), checked, "neither the isolated (0,0) nor SEA (16,0) may be an ownership query");
		}
	}

	@Test
	void decision12CoordinatesHaveTheBoundedTwentyFourStepShorePath() {
		Land land = (x, z) -> x == 1304 && z >= 9808 && z <= 9824 || z == 9808 && x >= 1304 && x <= 1312;
		for (int x : new int[] {1296, 1312}) for (int z : new int[] {9824, 9840}) assertFalse(land.at(x, z));
		for (boolean reverse : new boolean[] {false, true}) {
			var hit = new SubgridLandSearch(reverse).find(1304, 9824, terrain(land), (x, z) -> {
				assertOwnedCandidate(land, x, z);
				return x == 1312 && z == 9808;
			}, () -> false);
			assertEquals(new SubgridLandSearch.Hit(1312, 9808, 24), hit);
		}
	}

	@Test
	void step64IsInclusiveAndStep65IsNeitherSampledNorReturned() {
		for (int distance : new int[] {64, 65}) {
			var donors = new ArrayList<Site>();
			Land land = (x, z) -> z == 0 && x >= 0 && x <= distance;
			TerrainSurfaceSampler surface = terrain(land);
			TerrainSurfaceSampler bounded = (x, z, sample) -> {
				assertTrue(manhattan(x, z, distance, 0) <= 64, "the search must never inspect step 65");
				surface.sample(x, z, sample);
			};
			var result = new SubgridLandSearch().findDetailed(distance, 0, bounded, (x, z) -> {
				assertOwnedCandidate(land, x, z);
				donors.add(new Site(x, z));
				return x == 0 && z == 0;
			}, () -> false);
			assertEquals(64, result.completedSteps());
			assertEquals(65, result.landVisited());
			if (distance == 64) {
				assertEquals(new SubgridLandSearch.Hit(0, 0, 64), result.hit());
				assertTrue(donors.contains(new Site(0, 0)));
			} else {
				assertNull(result.hit());
				assertFalse(donors.contains(new Site(0, 0)));
			}
		}
	}

	@Test
	void diagonalOnlyLandAndASeaGapNeverBecomeFourNeighborPaths() {
		for (boolean reverse : new boolean[] {false, true}) {
			Land diagonal = (x, z) -> x == z && x >= 0 && x <= 16;
			var isolated = new SubgridLandSearch(reverse).findDetailed(1, 1, terrain(diagonal), (x, z) -> fail("no aligned LAND is reachable"), () -> false);
			assertNull(isolated.hit());
			assertEquals(0, isolated.completedSteps());
			assertEquals(1, isolated.landVisited());
			assertEquals(5, isolated.terrainSamples());
			assertEquals(0, isolated.ownershipChecks());
			Land split = (x, z) -> z == 0 && (x >= 1 && x <= 7 || x == 16);
			assertNull(new SubgridLandSearch(reverse).find(1, 0, terrain(split), (x, z) -> fail("the gap and off-grid LAND cannot be donors"), () -> false));
		}
	}

	@Test
	void unownedAlignedLandDoesNotStopTheSearchBeforeAnOwnedDonor() {
		Land land = (x, z) -> z == 0 && x >= 1 && x <= 32;
		var checked = new ArrayList<Site>();
		var result = new SubgridLandSearch().findDetailed(1, 0, terrain(land), (x, z) -> {
			assertOwnedCandidate(land, x, z);
			checked.add(new Site(x, z));
			return x == 32;
		}, () -> false);
		assertEquals(new SubgridLandSearch.Hit(32, 0, 31), result.hit());
		assertEquals(List.of(new Site(16, 0), new Site(32, 0)), checked);
		assertEquals(2, result.ownershipChecks());
	}

	@Test
	void shortestLayerSignedXTiesAndNegativeZTiesIgnoreBothVisitOrders() {
		var cases = List.of(new Tie(new Site(8, 0), new Site(0, 0), new Site(16, 0)),
			new Tie(new Site(-8, -16), new Site(-16, -16), new Site(0, -16)),
			new Tie(new Site(0, -8), new Site(0, -16), new Site(0, 0)));
		for (Tie test : cases) {
			Land land = (x, z) -> x >= test.first().x() && x <= test.second().x() && z >= test.first().z() && z <= test.second().z();
			for (boolean reverse : new boolean[] {false, true}) {
				var checked = new ArrayList<Site>();
				var result = new SubgridLandSearch(reverse).findDetailed(test.start().x(), test.start().z(), terrain(land), (x, z) -> {
					assertOwnedCandidate(land, x, z);
					checked.add(new Site(x, z));
					return true;
				}, () -> false);
				assertEquals(new SubgridLandSearch.Hit(test.first().x(), test.first().z(), 8), result.hit());
				assertEquals(2, result.ownershipChecks(), "both equal-distance candidates must be considered");
				assertEquals(reverse ? List.of(test.first(), test.second()) : List.of(test.second(), test.first()), checked);
			}
		}
	}

	@Test
	void cancellationBeforeOrDuringSearchAllowsCleanScratchReuse() throws Exception {
		var search = new SubgridLandSearch();
		var samples = new AtomicInteger();
		TerrainSurfaceSampler allLand = (x, z, sample) -> { samples.incrementAndGet(); sample.set(1, 1, .25F, .5F, 0, 0); };
		assertThrows(CancellationException.class, () -> search.find(1, 1, allLand, (x, z) -> false, () -> true));
		assertEquals(0, samples.get());
		assertNull(field(search, "seen"));
		assertNull(field(search, "queue"));
		assertThrows(CancellationException.class, () -> search.find(1, 1, allLand, (x, z) -> false, () -> samples.get() >= 20));
		Object seen = field(search, "seen"), queue = field(search, "queue");
		assertNotNull(seen);
		assertNotNull(queue);
		assertEquals(new SubgridLandSearch.Hit(16, 0, 15), search.find(1, 0, terrain((x, z) -> z == 0 && x >= 1 && x <= 16),
			(x, z) -> x == 16 && z == 0, () -> false));
		assertNull(search.find(0, 0, terrain((x, z) -> false), (x, z) -> fail("SEA must not query ownership"), () -> false));
		assertEquals(new SubgridLandSearch.Hit(-16, 0, 15), search.find(-1, 0, terrain((x, z) -> z == 0 && x >= -16 && x <= -1),
			(x, z) -> x == -16 && z == 0, () -> false));
		assertSame(seen, field(search, "seen"));
		assertSame(queue, field(search, "queue"));
	}

	@Test
	void cancellationWhileCheckingATieNeverReturnsAnEarlierPartialHit() {
		var cancelled = new AtomicBoolean();
		var checked = new ArrayList<Site>();
		Land land = (x, z) -> z == 0 && x >= 0 && x <= 16;
		var search = new SubgridLandSearch();
		assertThrows(CancellationException.class, () -> search.find(8, 0, terrain(land), (x, z) -> {
			checked.add(new Site(x, z));
			if (x == 0) cancelled.set(true);
			return true;
		}, cancelled::get));
		assertEquals(List.of(new Site(16, 0), new Site(0, 0)), checked);
		assertEquals(new SubgridLandSearch.Hit(0, 0, 8), search.find(8, 0, terrain(land), (x, z) -> true, () -> false));
	}

	@Test
	void fullNoHitHorizonHasExactBoundedCountsAndNeverResamplesAPoint() throws Exception {
		var search = new SubgridLandSearch();
		var sampled = new HashSet<Site>();
		var checked = new HashSet<Site>();
		TerrainSurfaceSampler allLand = (x, z, sample) -> {
			assertTrue(manhattan(x, z, 1, 1) <= 64);
			assertTrue(sampled.add(new Site(x, z)), "each point is sampled at most once in a call");
			sample.set(1, 1, .25F, .5F, 0, 0);
		};
		var result = search.findDetailed(1, 1, allLand, (x, z) -> {
			assertEquals(0, x % 16);
			assertEquals(0, z % 16);
			assertTrue(checked.add(new Site(x, z)));
			return false;
		}, () -> false);
		assertNull(result.hit());
		assertEquals(64, result.completedSteps());
		assertEquals(8321, result.landVisited());
		assertEquals(8321, result.terrainSamples());
		int gridPoints = 0;
		for (int x = -64; x <= 64; x += 16) for (int z = -64; z <= 64; z += 16) if (manhattan(x, z, 1, 1) <= 64) gridPoints++;
		assertEquals(gridPoints, result.ownershipChecks());
		assertEquals(gridPoints, checked.size());
		assertEquals(129 * 129, ((byte[]) field(search, "seen")).length);
		assertEquals(8321, ((int[]) field(search, "queue")).length);
	}

	@Test
	void aReusedSearchAnswersLikeANewOneAfterMoreSearchesThanThereAreMarks() {
		var reused = new SubgridLandSearch();
		// A wide search leaves its number on every point, the small ones after it only on the start and beside it, until that number comes again.
		for (int i = 0; i <= 510; i++) {
			boolean wide = i > 0 && i % 255 == 0;
			Land land = (x, z) -> wide || x == 1 && z == 1;
			assertEquals(new SubgridLandSearch().findDetailed(1, 1, terrain(land), (x, z) -> false, () -> false),
				reused.findDetailed(1, 1, terrain(land), (x, z) -> false, () -> false), "search " + i);
		}
	}

	@Test
	void intCoordinateBoundariesCannotWrapIntoAnotherLandPath() {
		var cases = List.of(new Boundary(new Site(Integer.MIN_VALUE + 1, 0), new Site(Integer.MIN_VALUE + 16, 0),
			(x, z) -> z == 0 && x <= Integer.MIN_VALUE + 16, 15),
			new Boundary(new Site(Integer.MAX_VALUE - 1, 0), new Site(Integer.MAX_VALUE - 15, 0),
				(x, z) -> z == 0 && x >= Integer.MAX_VALUE - 15, 14),
			new Boundary(new Site(Integer.MIN_VALUE + 1, Integer.MAX_VALUE - 1), new Site(Integer.MIN_VALUE + 16, Integer.MAX_VALUE - 15),
				(x, z) -> x <= Integer.MIN_VALUE + 16 && z >= Integer.MAX_VALUE - 15, 29));
		for (Boundary test : cases) for (boolean reverse : new boolean[] {false, true}) {
			TerrainSurfaceSampler surface = terrain(test.land());
			var result = new SubgridLandSearch(reverse).find(test.start().x(), test.start().z(), (x, z, sample) -> {
				assertTrue(manhattan(x, z, test.start().x(), test.start().z()) <= 64, "wrapped coordinates are not nearby");
				surface.sample(x, z, sample);
			}, (x, z) -> {
				assertOwnedCandidate(test.land(), x, z);
				return x == test.donor().x() && z == test.donor().z();
			}, () -> false);
			assertEquals(new SubgridLandSearch.Hit(test.donor().x(), test.donor().z(), test.steps()), result);
		}
	}

	@Test
	void seaStartDoesNotAllocateTraversalScratchOrInvokeOwnership() throws Exception {
		var search = new SubgridLandSearch();
		var result = search.findDetailed(0, 0, terrain((x, z) -> false), (x, z) -> fail("SEA cannot be a donor"), () -> false);
		assertEquals(new SubgridLandSearch.Result(null, 0, 0, 1, 0), result);
		assertNull(field(search, "seen"));
		assertNull(field(search, "queue"));
	}

	private static void assertOwnedCandidate(Land land, int x, int z) {
		assertEquals(0, x % 16);
		assertEquals(0, z % 16);
		assertTrue(land.at(x, z), "ownership must never be asked about SEA");
	}
	private static TerrainSurfaceSampler terrain(Land land) {
		return (x, z, sample) -> { boolean dry = land.at(x, z); sample.set(dry ? 1 : 0, dry ? .75F : .25F, .25F, .5F, 0, 0); };
	}
	private static long manhattan(int x, int z, int ox, int oz) { return Math.abs((long) x - ox) + Math.abs((long) z - oz); }
	private static Object field(SubgridLandSearch search, String name) throws ReflectiveOperationException {
		Field field = SubgridLandSearch.class.getDeclaredField(name);
		field.setAccessible(true);
		return field.get(search);
	}
	private record Site(int x, int z) {}
	private record Tie(Site start, Site first, Site second) {}
	private record Boundary(Site start, Site donor, Land land, int steps) {}
	@FunctionalInterface private interface Land { boolean at(int x, int z); }
}
