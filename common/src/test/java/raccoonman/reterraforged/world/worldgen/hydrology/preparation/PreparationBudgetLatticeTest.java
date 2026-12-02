package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor.pack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Border;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;

class PreparationBudgetLatticeTest {
	private static final HydrologyBounds GUARDED = new HydrologyBounds(-188, -379, 570, 379);
	// A synthetic growth stride deliberately indivisible by all three fine spacings.
	private static final int COARSE_SPACING = 85;
	private static GeneratorContext context;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
	}

	@AfterAll
	static void closeContext() {
		context.close();
	}

	@ParameterizedTest
	@CsvSource({"20,40,588,396", "28,29,592,400", "36,23,600,408"})
	void findsTheFinestCandidateWithoutShrinkingTheAlignedGuard(int spacing, int side, int maxX, int maxZ) {
		var candidate = PreparationLattice.planBudget(GUARDED, side * side).orElseThrow();
		assertEquals(new PreparationLattice(-192, -384, spacing, side, side, true), candidate);
		assertEquals(maxX, candidate.maxX());
		assertEquals(maxZ, candidate.maxZ());
		assertTrue(PreparationLattice.budgetCandidate(GUARDED, side * side, spacing - 4).isEmpty());
		assertEquals(spacing + 4, PreparationLattice.planBudget(GUARDED, side * side - 1).orElseThrow().spacing());
	}

	@ParameterizedTest
	@ValueSource(ints = {8, 12, 16, 24, 32})
	void aBudgetCandidateAtANamedSpacingKeepsTheNamedLattice(int spacing) {
		var candidate = PreparationLattice.budgetCandidate(GUARDED, 100_000, spacing).orElseThrow();
		assertEquals(spacing, PreparationLattice.plan(GUARDED, 0, 0, candidate.nodes()).spacing());
		assertEquals(PreparationLattice.plan(GUARDED, 0, 0, candidate.nodes()), candidate);
	}

	@ParameterizedTest
	@CsvSource({"20,59,776,584", "28,43,792,600", "36,33,768,576"})
	void coverageCandidatesPadLandBeforeAlignmentAndRoundOddSpacingsOutward(int spacing, int side, int maxX, int maxZ) {
		int padding = (NodeKindBuilder.ringNodes(spacing) + 2) * spacing;
		var candidate = PreparationLattice.coverageCandidate(GUARDED, 100_000, spacing).orElseThrow();
		assertEquals(new PreparationLattice(-384, -576, spacing, side, side, true), candidate);
		assertEquals(maxX, candidate.maxX());
		assertEquals(maxZ, candidate.maxZ());
		assertEquals(PreparationLattice.budgetCandidate(GUARDED.expand(padding), 100_000, spacing).orElseThrow(), candidate);
		assertEquals(0, Math.floorMod(candidate.originX(), 192));
		assertEquals(0, Math.floorMod(candidate.originZ(), 192));
		assertTrue(candidate.originX() <= GUARDED.minX() - padding && candidate.originZ() <= GUARDED.minZ() - padding);
		assertTrue(candidate.maxX() >= GUARDED.maxX() + padding && candidate.maxZ() >= GUARDED.maxZ() + padding);
		assertTrue(PreparationLattice.coverageCandidate(GUARDED, candidate.nodes() - 1, spacing).isEmpty());
	}

	@Test
	void coverageRefusesInsufficientRingBudgetOrUnrepresentablePaddingInsteadOfShrinking() {
		var point = new HydrologyBounds(0, 0, 0, 0);
		assertEquals(new PreparationLattice(-384, -384, 96, 9, 9, true), PreparationLattice.coverageCandidate(point, 81, 96).orElseThrow());
		assertTrue(PreparationLattice.coverageCandidate(point, 80, 96).isEmpty());
		assertTrue(PreparationLattice.coverageCandidate(new HydrologyBounds(Integer.MIN_VALUE, 0, Integer.MIN_VALUE + 16, 16),
			Integer.MAX_VALUE, 8).isEmpty());
		assertTrue(PreparationLattice.coverageCandidate(new HydrologyBounds(Integer.MAX_VALUE - 16, 0, Integer.MAX_VALUE, 16),
			Integer.MAX_VALUE, 96).isEmpty());
		assertThrows(IllegalArgumentException.class, () -> PreparationLattice.coverageCandidate(point, 0, 8));
		assertThrows(IllegalArgumentException.class, () -> PreparationLattice.coverageCandidate(point, 1000, 22));
	}

	@ParameterizedTest
	@CsvSource({"20,9,17,26,68", "28,7,13,19,53", "36,5,10,15,44"})
	void growthReusesFineSamplesAndReanchorsTheDriversOnTheFinalBox(int spacing, int first, int second, int third, int landNodes)
		throws FluvialPreparationRefusedException {
		var initial = PreparationLattice.budgetCandidate(GUARDED, 100_000, spacing).orElseThrow();
		var stepOne = expanded(initial, first, first);
		var stepTwo = expanded(initial, second, first);
		var expected = expanded(initial, third, first);
		int westEnd = stepTwo.originX();
		int mainZ = initial.blockZ((384 + spacing / 2) / spacing);
		int bridgeX = initial.originX() - spacing;
		int lobeX = initial.blockX(6), lobeZ = mainZ + 4 * spacing;
		int foreignX = initial.blockX(13), foreignZ = initial.blockZ(3);
		Land land = (x, z) -> z == mainZ && x >= westEnd && x <= initial.maxX()
			|| x == bridgeX && z >= mainZ && z <= lobeZ
			|| z == lobeZ && x >= bridgeX && x <= lobeX
			|| x == foreignX && z == foreignZ;

		var visits = new ConcurrentHashMap<Long, Integer>();
		var steps = new ArrayList<PreparationLattice>();
		var grown = sample(fixture(land, visits), initial, expected.nodes(), (old, next, reclaimed, added) -> {
			assertEquals(old.nodes(), visits.size(), "resize preflight precedes new fine samples");
			assertEquals(13L * old.nodes(), reclaimed);
			assertEquals(13L * next.nodes(), added);
			steps.add(next);
		});
		assertEquals(List.of(stepOne, stepTwo, expected), steps);
		assertEquals(expected, grown.lattice());
		assertEquals(3, grown.growthSteps());
		assertEquals(landNodes, grown.sampled().landNodes());
		assertEquals(HydrologyInput.LAND, grown.sampled().nodeKind()[index(expected, lobeX, lobeZ)], "new strip reconnects the old lobe");
		assertEquals(HydrologyInput.OUTSIDE, grown.sampled().nodeKind()[index(expected, foreignX, foreignZ)]);
		assertEquals(HydrologyInput.OCEAN, grown.sampled().nodeKind()[index(expected, expected.originX(), mainZ)]);
		assertEquals(HydrologyInput.OCEAN, grown.sampled().nodeKind()[index(expected, expected.maxX(), mainZ)]);
		assertNotEquals(Math.floorMod(initial.originX(), 64), Math.floorMod(expected.originX(), 64), "fixture must expose a changed phase");
		assertDriverFieldsAndVisits(expected, grown.sampled(), land, visits);

		var fresh = sample(fixture(land, null), expected, expected.nodes(), (old, next, reclaimed, added) -> {
			throw new AssertionError("the final box already has room for the ring and spline margin");
		});
		assertEquals(0, fresh.growthSteps());
		assertArrayEquals(fresh.sampled().baseElevation(), grown.sampled().baseElevation());
		assertArrayEquals(fresh.sampled().nodeKind(), grown.sampled().nodeKind());
		assertArrayEquals(fresh.sampled().owned(), grown.sampled().owned());
		assertArrayEquals(fresh.sampled().erodibility(), grown.sampled().erodibility());
		assertArrayEquals(fresh.sampled().rain(), grown.sampled().rain());
	}

	@Test
	void anInitiallyFittingCandidateCanRunOutOfBudgetDuringGrowth() throws FluvialPreparationRefusedException {
		int budget = 3500;
		var bounds = new HydrologyBounds(-192, -384, 192, 384);
		var finest = PreparationLattice.planBudget(bounds, budget).orElseThrow();
		assertEquals(new PreparationLattice(-192, -384, 12, 33, 65, true), finest);
		Land strip = (x, z) -> x >= -430 && x <= 270 && Math.abs(z) <= 32;
		var sites = contact(finest, strip, 0, 0);
		assertTrue(sites.touches(NodeKindBuilder.WEST) && sites.touches(NodeKindBuilder.EAST));
		assertEquals(4095, new LatticeGrowth(finest, COARSE_SPACING, 4095, true).next(sites).nodes());
		assertThrows(LatticeGrowth.BudgetExceeded.class, () -> new LatticeGrowth(finest, COARSE_SPACING, budget, true).next(sites));
		assertEquals(Kind.ISLAND_NOT_ENCLOSED, assertThrows(FluvialPreparationRefusedException.class,
			() -> new LatticeGrowth(finest, COARSE_SPACING, budget).next(sites)).kind(), "the named-quality path still refuses rather than retrying");

		var coarser = PreparationLattice.budgetCandidate(bounds, budget, 16).orElseThrow();
		var accepted = sample(fixture(strip, null), coarser, budget, (old, next, reclaimed, added) -> {});
		assertEquals(new PreparationLattice(-544, -384, 16, 69, 49, true), accepted.lattice());
		assertEquals(3381, accepted.lattice().nodes());
		assertEquals(2, accepted.growthSteps());
	}

	@Test
	void cannotUseSpacingAbove96OrWrapCandidateCoordinatesOrNodeCounts() {
		var point = new HydrologyBounds(0, 0, 0, 0);
		assertEquals(8, PreparationLattice.planBudget(point, 625).orElseThrow().spacing());
		assertEquals(96, PreparationLattice.planBudget(point, 9).orElseThrow().spacing());
		assertTrue(PreparationLattice.planBudget(point, 8).isEmpty());
		assertTrue(PreparationLattice.planBudget(new HydrologyBounds(0, 0, 193, 192), 9).isEmpty());
		assertThrows(IllegalArgumentException.class, () -> PreparationLattice.budgetCandidate(point, 20, 100));
		assertThrows(IllegalArgumentException.class, () -> PreparationLattice.budgetCandidate(point, 20, 22));
		assertTrue(PreparationLattice.planBudget(new HydrologyBounds(-1_500_000_000, -1_500_000_000, 1_500_000_000, 1_500_000_000),
			Integer.MAX_VALUE).isEmpty(), "the node count exceeds int even at spacing 96");
		assertTrue(PreparationLattice.planBudget(new HydrologyBounds(Integer.MIN_VALUE, 0, Integer.MIN_VALUE + 8, 20), 10_000).isEmpty(),
			"guard alignment at the west edge goes below the block coordinate range");
		assertTrue(PreparationLattice.planBudget(new HydrologyBounds(Integer.MAX_VALUE - 64, 0, Integer.MAX_VALUE, 64), 10_000).isEmpty(),
			"guard alignment at the east edge exceeds the block coordinate range");
	}

	@Test
	void coordinateAndSideLimitsRemainGeometryRefusalsNotBudgetExhaustion() throws FluvialPreparationRefusedException {
		var edge = new PreparationLattice(Integer.MIN_VALUE + 64, -20, 20, 3, 3, true);
		var west = contact(edge, (x, z) -> x == edge.originX() && z == 0, edge.originX(), 0);
		var overflow = assertThrows(FluvialPreparationRefusedException.class,
			() -> new LatticeGrowth(edge, COARSE_SPACING, edge.nodes(), true).next(west));
		assertEquals(Kind.ISLAND_NOT_ENCLOSED, overflow.kind());
		assertEquals(new Border(edge.originX(), 0), overflow.border());

		var local = new PreparationLattice(-20, -20, 20, 3, 3, true);
		var localWest = contact(local, (x, z) -> x == -20 && z == 0, -20, 0);
		var exhaustedSide = new LatticeGrowth(local, COARSE_SPACING, 1000, true);
		for (int i = 0; i < 32; i++) exhaustedSide.next(localWest);
		assertEquals(Kind.ISLAND_NOT_ENCLOSED, assertThrows(FluvialPreparationRefusedException.class, () -> exhaustedSide.next(localWest)).kind());

		var corner = contact(local, (x, z) -> x == -20 && z == -20, -20, -20);
		assertThrows(LatticeGrowth.BudgetExceeded.class,
			() -> new LatticeGrowth(local, 1_000_000_000, Integer.MAX_VALUE, true).next(corner), "nodes must not wrap for valid coordinates");
	}

	private static void assertDriverFieldsAndVisits(PreparationLattice lattice, LatticeSampler.Sampled result, Land land, Map<Long, Integer> visits) {
		int[] xs = driverAxis(lattice.originX(), lattice.maxX()), zs = driverAxis(lattice.originZ(), lattice.maxZ());
		var expectedVisits = new HashMap<Long, Integer>();
		var drivers = new HashMap<Long, Driver>();
		var sampler = FluvialDriverSampler.heightmap(fixture(land, null));
		var sample = new FluvialDriverSampler.Sample();
		for (int z : zs) {
			for (int x : xs) {
				sampler.sample(x, z, sample);
				long key = pack(x, z);
				expectedVisits.put(key, 1);
				drivers.put(key, new Driver(Drivers.erodibility(sample.terrainClass()), Drivers.rain(sample.moisture(), Drivers.MOISTURE_LOW, Drivers.MOISTURE_HIGH)));
			}
		}
		assertNotEquals(drivers.get(pack(xs[0], zs[0])).erodibility(), drivers.get(pack(xs[1], zs[0])).erodibility());
		for (int j = 0; j < lattice.height(); j++) {
			int z = lattice.blockZ(j), nearestZ = nearest(z, zs);
			for (int i = 0; i < lattice.width(); i++) {
				int x = lattice.blockX(i), node = j * lattice.width() + i;
				expectedVisits.merge(pack(x, z), 1, Integer::sum);
				Driver expected = drivers.get(pack(nearest(x, xs), nearestZ));
				assertEquals(expected.erodibility(), result.erodibility()[node], "erodibility at " + x + "," + z);
				assertEquals(expected.rain(), result.rain()[node], "rain at " + x + "," + z);
			}
		}
		assertEquals(expectedVisits, visits, "each fine node plus each final 64-block driver point is sampled once");
	}

	private static int[] driverAxis(int min, int max) {
		return java.util.stream.IntStream.iterate(min, x -> x <= max, x -> x + 64).toArray();
	}

	private static int nearest(int block, int[] axis) {
		int chosen = axis[0];
		for (int coordinate : axis) {
			if (Math.abs(block - coordinate) <= Math.abs(block - chosen)) chosen = coordinate;
		}
		return chosen;
	}

	private static NodeKindBuilder.BorderContact contact(PreparationLattice lattice, Land land, int x, int z)
		throws FluvialPreparationRefusedException {
		byte[] candidates = new byte[lattice.nodes()];
		for (int j = 0; j < lattice.height(); j++) {
			for (int i = 0; i < lattice.width(); i++) {
				if (land.contains(lattice.blockX(i), lattice.blockZ(j))) candidates[j * lattice.width() + i] = NodeKindBuilder.CANDIDATE;
			}
		}
		var contact = new NodeKindBuilder.BorderContact();
		NodeKindBuilder.initialFlood(lattice, candidates, new long[] {pack(x, z)}, 1, x, z, () -> false, contact);
		assertTrue(contact.hit());
		return contact;
	}

	private static LatticeSampler.SampledLattice sample(Heightmap heightmap, PreparationLattice lattice, int budget, LatticeSampler.GrowthPreflight preflight)
		throws FluvialPreparationRefusedException {
		var scheduler = HydrologyScheduler.production(4);
		try {
			return LatticeSampler.sampleGrowing(heightmap, lattice, new long[] {pack(0, 0)}, COARSE_SPACING, 0, 0,
				scheduler, () -> false, ignored -> {}, key -> false, budget, preflight);
		} finally {
			scheduler.closeAndAwait();
		}
	}

	private static Heightmap fixture(Land land, Map<Long, Integer> visits) {
		Heightmap template = context.generator.getHeightmap();
		return new Heightmap((cell, xf, zf) -> {
			int x = (int) xf, z = (int) zf;
			if (visits != null) visits.merge(pack(x, z), 1, Integer::sum);
			boolean ground = land.contains(x, z);
			cell.continentEdge = ground ? 1.0F : 0.0F;
			cell.height = (ground ? 0.5F : 0.125F) + Math.floorMod(x + 3 * z, 31) / 1024.0F;
			cell.terrain = (Math.floorDiv(x, 64) & 1) == 0 ? TerrainType.FLATS : TerrainType.BADLANDS;
		}, (cell, x, z) -> {}, template.continent(), template.climate(), template.levels(), template.controlPoints(),
			1.0F, template.beachNoise(), template.fakeWaterBiomeResolver());
	}

	private static PreparationLattice expanded(PreparationLattice initial, int west, int east) {
		return new PreparationLattice(initial.originX() - west * initial.spacing(), initial.originZ(), initial.spacing(),
			initial.width() + west + east, initial.height(), true);
	}

	private static int index(PreparationLattice lattice, int x, int z) {
		return (z - lattice.originZ()) / lattice.spacing() * lattice.width() + (x - lattice.originX()) / lattice.spacing();
	}

	private record Driver(float erodibility, float rain) {
	}

	@FunctionalInterface
	private interface Land {
		boolean contains(int x, int z);
	}
}
