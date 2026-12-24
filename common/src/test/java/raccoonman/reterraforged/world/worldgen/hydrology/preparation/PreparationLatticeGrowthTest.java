package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import java.util.function.LongPredicate;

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
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Border;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;

class PreparationLatticeGrowthTest {
	private static final PreparationLattice ORIGINAL = new PreparationLattice(-192, -192, 12, 33, 33, true);
	private static final PreparationLattice FIRST_STEP = new PreparationLattice(-708, -708, 12, 76, 76, true);
	private static final PreparationLattice SECOND_STEP = new PreparationLattice(-1224, -708, 12, 119, 76, true);
	private static GeneratorContext context;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, 1,
			TestContexts.BATCH_COUNT, null);
	}

	@AfterAll
	static void closeContext() {
		context.close();
	}

	@Test
	void growsBothContactedSidesAndReusesFineSamplesWhileContinuingFlood() throws Exception {
		var sampled = new ConcurrentHashMap<Long, Integer>();
		var steps = new ArrayList<PreparationLattice>();
		var progress = new ArrayList<Double>();
		long alreadyOwned = pack(-240, 0);
		var result = grow(fixture(PreparationLatticeGrowthTest::spit, sampled), ORIGINAL, 20_000, 4, () -> false, progress::add,
			key -> key == alreadyOwned, (old, next, reclaimable, resize) -> {
				assertEquals(old.nodes(), sampled.size(), "preflight runs before any new ground is sampled");
				assertEquals(13L * old.nodes(), reclaimable);
				assertEquals(13L * next.nodes(), resize);
				steps.add(next);
			});
		assertIterableEquals(List.of(FIRST_STEP, SECOND_STEP), steps);
		assertEquals(2, result.growthSteps());
		assertEquals(SECOND_STEP, result.lattice());
		assertEquals(0.0, progress.getFirst().doubleValue());
		assertEquals(1.0, progress.getLast().doubleValue());
		for (int i = 1; i < progress.size(); i++) assertTrue(progress.get(i) >= progress.get(i - 1), "sampling progress must not fall on resize");
		assertExpectedSamples(sampled, SECOND_STEP);

		var fields = result.sampled();
		assertEquals(HydrologyInput.LAND, fields.nodeKind()[index(SECOND_STEP, -84, 72)], "old disconnected land is reached via the new strips");
		assertEquals(HydrologyInput.OUTSIDE, fields.nodeKind()[index(SECOND_STEP, 144, 144)], "isolated other land remains outside");
		assertEquals(HydrologyInput.LAND, fields.nodeKind()[index(SECOND_STEP, -1008, 0)]);
		assertEquals(HydrologyInput.OCEAN, fields.nodeKind()[index(SECOND_STEP, -1224, 0)]);
		assertEquals(0, fields.owned()[index(SECOND_STEP, -240, 0)], "ownership tests the final block coordinate");
		assertEquals(1, fields.owned()[index(SECOND_STEP, -252, 0)]);
		assertArrayEquals(new long[] {pack(-19, 13), pack(11, -7)}, fields.riverContinents());
		assertEquals(Float.floatToRawIntBits(height(true, -84, 72) * context.levels.worldHeight),
			Float.floatToRawIntBits(fields.baseElevation()[index(SECOND_STEP, -84, 72)]));

		var serial = grow(fixture(PreparationLatticeGrowthTest::spit, new ConcurrentHashMap<>()), ORIGINAL, 20_000, 1,
			() -> false, ignored -> {}, key -> key == alreadyOwned, (old, next, reclaimable, resize) -> {});
		assertEquals(result.lattice(), serial.lattice());
		assertEquals(result.growthSteps(), serial.growthSteps());
		assertSameSamples(fields, serial.sampled());
		assertClearance(result);
	}

	@ParameterizedTest
	@CsvSource({"8,8", "12,8", "16,6", "24,4", "32,3", "44,3", "48,2", "96,2"})
	void seaRingUsesNinetySixBlocksWithTwoToEightNodes(int spacing, int ring) {
		assertEquals(ring, NodeKindBuilder.ringNodes(spacing));
	}

	@ParameterizedTest
	@ValueSource(ints = {12, 24})
	void westAndNorthGrowthMatchesFreshSamplingOnFinalBox(int spacing) throws Exception {
		int size = 384 / spacing + 1;
		var original = new PreparationLattice(-192, -192, spacing, size, size, true);
		var grown = grow(fixture(PreparationLatticeGrowthTest::spit, new ConcurrentHashMap<>()), original, 20_000, 4,
			() -> false, ignored -> {}, key -> false, (old, next, reclaimable, resize) -> {});
		assertTrue(grown.lattice().originX() < original.originX() && grown.lattice().originZ() < original.originZ());
		var fresh = grow(fixture(PreparationLatticeGrowthTest::spit, new ConcurrentHashMap<>()), grown.lattice(), grown.lattice().nodes(), 1,
			() -> false, ignored -> {}, key -> false, (old, next, reclaimable, resize) -> { throw new AssertionError("final box must not grow"); });
		assertSameSamples(grown.sampled(), fresh.sampled());
		assertClearance(grown);
	}

	@Test
	void initialEnclosedBoxGrowsForPaddingEvenWithoutBorderContact() throws Exception {
		var steps = new ArrayList<PreparationLattice>();
		var map = fixture((x, z) -> x >= -180 && x <= 0 && z == 0, new ConcurrentHashMap<>());
		var result = grow(map, ORIGINAL, 20_000, 1, () -> false, ignored -> {}, key -> false,
			(old, next, reclaimable, resize) -> steps.add(next));
		assertIterableEquals(List.of(-708), steps.stream().map(PreparationLattice::originX).toList());
		assertEquals(1, result.growthSteps());
		assertClearance(result);
	}

	@Test
	void readerMarginKeepsGrowingAfterTheSeaRingFits() throws Exception {
		var steps = new ArrayList<PreparationLattice>();
		// After one step x=-600 is nine nodes away from the west edge: room for the eight ocean nodes, but not the reader stencil.
		var map = fixture((x, z) -> x >= -600 && x <= 0 && z == 0, new ConcurrentHashMap<>());
		var result = grow(map, ORIGINAL, 20_000, 1, () -> false, ignored -> {}, key -> false,
			(old, next, reclaimable, resize) -> steps.add(next));
		assertIterableEquals(List.of(-708, -1224), steps.stream().map(PreparationLattice::originX).toList());
		assertEquals(2, result.growthSteps());
		assertClearance(result);
	}

	@Test
	void classificationUsesTheShorterRingAtTwentyFourBlockSpacing() throws Exception {
		var lattice = new PreparationLattice(-192, -192, 24, 17, 17, true);
		var map = fixture((x, z) -> x == 0 && z == 0, new ConcurrentHashMap<>());
		var result = grow(map, lattice, lattice.nodes(), 1, () -> false, ignored -> {}, key -> false,
			(old, next, reclaimable, resize) -> { throw new AssertionError("ring and margin already fit"); });
		assertEquals(0, result.growthSteps());
		assertEquals(1, result.sampled().owned()[index(lattice, 96, 0)]);
		assertEquals(0, result.sampled().owned()[index(lattice, 120, 0)]);
	}

	@Test
	void roundsFromOriginalEdgeAndPadsTheLobeAfterFourthStep() throws Exception {
		var steps = new ArrayList<PreparationLattice>();
		var map = fixture((x, z) -> (z == 0 && x <= 0 && x >= -1548)
			|| (x >= -1620 && x <= -1500 && Math.abs(z) <= 84), new ConcurrentHashMap<>());
		var result = grow(map, ORIGINAL, 32_000, 1, () -> false, ignored -> {}, key -> false,
			(old, next, reclaimable, resize) -> steps.add(next));
		assertEquals(4, result.growthSteps());
		assertIterableEquals(List.of(-708, -1224, -1728, -2244), steps.stream().map(PreparationLattice::originX).toList());
		assertEquals(HydrologyInput.LAND, result.sampled().nodeKind()[index(result.lattice(), -1608, 48)]);
		assertEquals(HydrologyInput.OCEAN, result.sampled().nodeKind()[index(result.lattice(), -2244, 0)]);
		assertClearance(result);
	}

	@Test
	void budgetAndPreflightRefuseBeforeAllocatingOrSamplingTheNewStep() throws Exception {
		var visits = new ConcurrentHashMap<Long, Integer>();
		var map = fixture(PreparationLatticeGrowthTest::spit, visits);
		var limited = assertThrows(FluvialPreparationRefusedException.class,
			() -> grow(map, ORIGINAL, FIRST_STEP.nodes() - 1, 1, () -> false, ignored -> {}, key -> false,
				(old, next, reclaimable, resize) -> { throw new AssertionError("no preflight beyond node budget"); }));
		assertEquals(Kind.ISLAND_NOT_ENCLOSED, limited.kind());
		assertEquals(new Border(0, -192), limited.border());
		assertEquals(ORIGINAL.nodes(), visits.size());

		visits.clear();
		var refusal = FluvialPreparationRefusedException.islandNotEnclosed(123, 456);
		assertSame(refusal, assertThrows(FluvialPreparationRefusedException.class,
			() -> grow(map, ORIGINAL, FIRST_STEP.nodes(), 1, () -> false, ignored -> {}, key -> false,
				(old, next, reclaimable, resize) -> {
					assertEquals(FIRST_STEP, next);
					throw refusal;
				})));
		assertEquals(ORIGINAL.nodes(), visits.size());

		visits.clear();
		var cancel = new AtomicBoolean();
		assertThrows(CancellationException.class, () -> grow(map, ORIGINAL, FIRST_STEP.nodes(), 1, cancel::get,
			ignored -> {}, key -> false, (old, next, reclaimable, resize) -> cancel.set(true)));
		assertEquals(ORIGINAL.nodes(), visits.size());
	}

	@Test
	void unendingLandPreservesCutBehaviorAndReportsLastContactAtSideLimit() throws Exception {
		var map = fixture((x, z) -> z == 0 && x <= 0, new ConcurrentHashMap<>());
		var tiny = new PreparationLattice(-16, -128, 16, 10, 17, true);
		var calls = new ArrayList<PreparationLattice>();
		var limited = assertThrows(FluvialPreparationRefusedException.class, () -> grow(map, tiny, 20_000, 1, () -> false,
			ignored -> {}, key -> false, (old, next, reclaimable, resize) -> calls.add(next)));
		assertEquals(32, calls.size());
		assertEquals(Kind.ISLAND_NOT_ENCLOSED, limited.kind());
		assertEquals(new Border(-16 - 512 * 32, 0), limited.border());

		var cut = new PreparationLattice(-16, -16, 16, 3, 3, false);
		var result = grow(map, cut, 5000, 1, () -> false, ignored -> {}, key -> false,
			(old, next, reclaimable, resize) -> { throw new AssertionError("a cut must not grow"); });
		assertEquals(cut, result.lattice());
		assertEquals(0, result.growthSteps());
		assertEquals(HydrologyInput.LAND, result.sampled().nodeKind()[index(cut, -16, 0)]);
	}

	private static void assertExpectedSamples(Map<Long, Integer> sampled, PreparationLattice lattice) {
		for (int j = 0; j < lattice.height(); j++) {
			for (int i = 0; i < lattice.width(); i++) {
				int x = lattice.blockX(i), z = lattice.blockZ(j);
				int expected = Math.floorMod(x - lattice.originX(), 64) == 0 && Math.floorMod(z - lattice.originZ(), 64) == 0 ? 2 : 1;
				assertEquals(expected, sampled.getOrDefault(pack(x, z), 0).intValue(), "fine visit count at " + x + "," + z);
			}
		}
		for (long p : sampled.keySet()) {
			int x = (int) (p >> 32), z = (int) p;
			assertTrue(x >= lattice.originX() && x <= lattice.maxX() && z >= lattice.originZ() && z <= lattice.maxZ());
		}
	}

	private static void assertSameSamples(LatticeSampler.Sampled expected, LatticeSampler.Sampled actual) {
		assertArrayEquals(expected.baseElevation(), actual.baseElevation());
		assertArrayEquals(expected.nodeKind(), actual.nodeKind());
		assertArrayEquals(expected.owned(), actual.owned());
		assertArrayEquals(expected.erodibility(), actual.erodibility());
		assertArrayEquals(expected.rain(), actual.rain());
		assertArrayEquals(expected.riverContinents(), actual.riverContinents());
		assertEquals(expected.landNodes(), actual.landNodes());
	}

	private static void assertClearance(LatticeSampler.SampledLattice result) {
		var lattice = result.lattice();
		var fields = result.sampled();
		int clearance = NodeKindBuilder.ringNodes(lattice.spacing()) + 2;
		for (int j = 0; j < lattice.height(); j++) {
			for (int i = 0; i < lattice.width(); i++) {
				int n = j * lattice.width() + i;
				int toEdge = Math.min(Math.min(i, lattice.width() - 1 - i), Math.min(j, lattice.height() - 1 - j));
				if (fields.nodeKind()[n] == HydrologyInput.LAND) assertTrue(toEdge >= clearance, "land needs the ring and spline margin");
				if (fields.owned()[n] != 0) assertTrue(toEdge >= 2, "every owned node needs the spline margin");
			}
		}
	}

	private static LatticeSampler.SampledLattice grow(Heightmap heightmap, PreparationLattice lattice, int budget, int workers,
		BooleanSupplier cancelled, DoubleConsumer progress, LongPredicate alreadyOwned, LatticeSampler.GrowthPreflight preflight)
		throws FluvialPreparationRefusedException {
		var scheduler = HydrologyScheduler.production(workers);
		try {
			return LatticeSampler.sampleGrowing(heightmap, lattice, new long[] {pack(0, 0)}, 256, 0, 0,
				scheduler, cancelled, progress, alreadyOwned, budget, preflight);
		} finally {
			scheduler.closeAndAwait();
		}
	}

	private static Heightmap fixture(Land land, Map<Long, Integer> visited) {
		Heightmap original = context.generator.getHeightmap();
		return new Heightmap((cell, xf, zf) -> {
			int x = (int) xf, z = (int) zf;
			visited.merge(pack(x, z), 1, Integer::sum);
			boolean isLand = land.test(x, z);
			cell.continentEdge = isLand ? 1.0F : 0.0F;
			cell.continentX = x < -192 || z < -192 ? -19 : 11;
			cell.continentZ = x < -192 || z < -192 ? 13 : -7;
			cell.height = height(isLand, x, z);
			cell.terrain = TerrainType.get(terrainId(x, z));
		}, (cell, x, z) -> {}, original.continent(), original.climate(), original.levels(), original.controlPoints(),
			1.0F, original.beachNoise(), original.fakeWaterBiomeResolver());
	}

	private static boolean spit(int x, int z) {
		return Math.abs(x) <= 24 && Math.abs(z) <= 24
			|| x <= 0 && x >= -1008 && z == 0
			|| x == 0 && z <= 0 && z >= -540
			|| x == -252 && z >= 0 && z <= 72
			|| x >= -252 && x <= -84 && z == 72
			|| x == 144 && z == 144;
	}

	private static float height(boolean land, int x, int z) {
		return (land ? 0.5F : 0.125F) + Math.floorMod(x + 3 * z, 31) / 1024.0F;
	}

	private static int terrainId(int x, int z) {
		return ((Math.floorDiv(x, 64) + Math.floorDiv(z, 64)) & 1) == 0 ? TerrainType.FLATS.getId() : TerrainType.BADLANDS.getId();
	}

	private static int index(PreparationLattice lattice, int x, int z) {
		return (z - lattice.originZ()) / lattice.spacing() * lattice.width() + (x - lattice.originX()) / lattice.spacing();
	}

	private static long pack(int x, int z) { return (long) x << 32 | Integer.toUnsignedLong(z); }

	@FunctionalInterface
	private interface Land {
		boolean test(int x, int z);
	}
}
