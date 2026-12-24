package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkState;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.InputRules;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

class LatticeSamplerTest {
	private static final int SEED = 0;
	private static final int SIDE = 192;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void rejectsFirstNonFiniteHeightInGridOrderAcrossTiles() {
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, 1,
			TestContexts.BATCH_COUNT, null);
		try (var scheduler = HydrologyScheduler.production(2)) {
			var source = context.generator.getHeightmap();
			var map = new Heightmap((cell, x, z) -> {
				cell.height = x == 192 && z == 0 || x == 0 && z == 12 ? Float.NaN : .5F;
				cell.continentEdge = 1;
			}, (cell, x, z) -> {}, source.continent(), source.climate(), source.levels(), source.controlPoints(),
				1f, source.beachNoise(), source.fakeWaterBiomeResolver());
			var grid = new PreparationLattice(0, 0, 12, 17, 17, false);
			var error = assertThrows(IllegalStateException.class,
				() -> sample(map, grid, scheduler, null, false));
			assertEquals("Non-finite terrain elevation at 192, 0", error.getMessage());
		} finally {
			context.close();
		}
	}

	@ParameterizedTest
	@ValueSource(ints = {12, 16})
	void formalSamplingPreservesPointFieldsAndHandsOffNormalizedPages(int spacing) throws Exception {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, 1,
			TestContexts.BATCH_COUNT, null);
		try (var scheduler = HydrologyScheduler.production(2)) {
			var map = context.generator.getHeightmap();
			var grid = shoreCut(map, spacing);
			var expected = points(map, grid);
			int units = map.levels().worldHeight;
			if (spacing == 12) {
				try (var wrong = Pool.open(units + 1); var epoch = wrong.lease(0)) {
					var raw = wrong.bind(epoch);
					assertThrows(IllegalArgumentException.class, () -> sample(map, grid, scheduler, raw, false));
				}
				try (var mutant = Pool.open(units); var epoch = mutant.lease(0)) {
					int x = grid.blockX(grid.width() / 2), z = grid.blockZ(grid.height() / 2);
					int bits = expected.normalized()[grid.nodes() / 2] ^ 1;
					var raw = mutant.bind(epoch);
					raw.raw(x, z, false, (i, j) -> Float.intBitsToFloat(bits));
					var mismatch = assertThrows(IllegalStateException.class, () -> sample(map, grid, scheduler, raw, false));
					assertEquals("Raw height mismatch at " + x + ", " + z, mismatch.getMessage());
				}
			}
			try (var pool = Pool.open(units); var first = pool.lease(0); var next = pool.lease(1)) {
				var raw = pool.bind(first);
				var result = sample(map, grid, scheduler, raw, false);
				assertEquals(grid, result.lattice());
				assertEquals(0, result.growthSteps());
				assertFields(expected.sampled(), result.sampled());

				pool.pages().handoff("NEXT", next.revision());
				assertThrows(IllegalStateException.class, raw::requireRaw);
				var rebound = pool.bind(next);
				for (int n = 0; n < grid.nodes(); n++) {
					int x = grid.blockX(n % grid.width()), z = grid.blockZ(n / grid.width());
					float hit = rebound.raw(x, z, true, (i, j) -> fail("Missing raw column at " + i + ", " + j));
					assertEquals(expected.normalized()[n], Float.floatToRawIntBits(hit), "raw at " + x + ", " + z);
				}
				if (spacing == 16) {
					assertThrows(CancellationException.class, () -> sample(map, grid, scheduler, rebound, true));
				}
			}
		} finally {
			context.close();
		}
	}

	/** One page per node: more than the 49 pages of this pool, then also more than any pool keeps. */
	@ParameterizedTest
	@ValueSource(ints = {8, 66})
	void latticeBeyondThePoolsMemorySamplesTheSameFieldsAndLeavesThePoolEmpty(int side) throws Exception {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, 1,
			TestContexts.BATCH_COUNT, null);
		try (var scheduler = HydrologyScheduler.production(2)) {
			var map = context.generator.getHeightmap();
			var cut = shoreCut(map, 16);
			int spacing = RawHeightKey.EDGE;
			// The sample's anchor is the middle node, which the small cut has already shown to be land.
			int back = side / 2 * spacing - SIDE / 2;
			var grid = new PreparationLattice(cut.originX() - back, cut.originZ() - back, spacing, side, side, false);
			try (var pool = Pool.open(map.levels().worldHeight); var epoch = pool.lease(0)) {
				var raw = pool.bind(epoch);
				assertTrue(side * side > (side == 8 ? raw.residentPages() : LatticeSampler.KEPT_PAGES));
				var pooled = sample(map, grid, scheduler, raw, false);
				assertFields(sample(map, grid, scheduler, null, false).sampled(), pooled.sampled());
				var evaluated = new AtomicInteger();
				for (int n = 0; n < grid.nodes(); n++) {
					raw.raw(grid.blockX(n % side), grid.blockZ(n / side), false, (x, z) -> evaluated.incrementAndGet());
				}
				assertEquals(grid.nodes(), evaluated.get(), "no lattice height was stored");
			}
		} finally {
			context.close();
		}
	}

	private static LatticeSampler.SampledLattice sample(Heightmap map, PreparationLattice grid, HydrologyScheduler scheduler,
		RawHeightPages.Access raw, boolean cancelAfterBand) throws FluvialPreparationRefusedException {
		var cancelled = new AtomicBoolean();
		return LatticeSampler.sampleGrowing(map, grid, new long[0], 16, grid.blockX(grid.width() / 2), grid.blockZ(grid.height() / 2),
			scheduler, cancelled::get, progress -> {
				if (cancelAfterBand && progress > 0) cancelled.set(true);
			}, ignored -> false, grid.nodes(), (old, next, reclaimable, added) -> fail("Unexpected resize"),
			new LatticeSampler.SamplingMetrics(null, raw));
	}

	// Both spacings contain the same wet/dry pair on the default seed's small island.
	private static PreparationLattice shoreCut(Heightmap map, int spacing) {
		var point = map.coastalProfile() == null ? new Cell() : new Cell.GeometrySample();
		for (int z = 22656; z <= 24192; z += 48) {
			boolean wet = false;
			for (int x = -4224; x <= -2688; x += 48) {
				map.applyLatticeTerrain(point.reset(), x, z);
				if (wet && candidate(map, point)) {
					int side = SIDE / spacing + 1;
					return new PreparationLattice(x - SIDE / 2, z - SIDE / 2, spacing, side, side, false);
				}
				wet = point.height <= map.levels().water;
			}
		}
		return fail("No wet/dry pair in the bounded seed-0 cut");
	}

	private static boolean candidate(Heightmap map, Cell cell) {
		return cell.continentEdge > map.controlPoints().shallowOcean && cell.height > map.levels().water;
	}

	private record Points(int[] normalized, LatticeSampler.Sampled sampled) {}

	private static Points points(Heightmap map, PreparationLattice grid) {
		int width = grid.width(), size = grid.nodes(), units = map.levels().worldHeight;
		int[] normalized = new int[size];
		float[] base = new float[size], erodibility = new float[size], rain = new float[size];
		boolean[] candidates = new boolean[size];
		long[] keys = new long[size];
		var point = map.coastalProfile() == null ? new Cell() : new Cell.GeometrySample();
		for (int j = 0; j < grid.height(); j++) {
			for (int i = 0; i < width; i++) {
				int n = j * width + i;
				map.applyLatticeTerrain(point.reset(), grid.blockX(i), grid.blockZ(j));
				normalized[n] = Float.floatToRawIntBits(point.height);
				base[n] = point.height * units;
				candidates[n] = candidate(map, point);
				keys[n] = ((long) point.continentX << 32) | Integer.toUnsignedLong(point.continentZ);
			}
		}

		byte[] land = new byte[size];
		visit(grid, candidates, land, width / 2, grid.height() / 2);
		var rivers = new TreeSet<Long>();
		int count = 0;
		for (int n = 0; n < size; n++) {
			if (land[n] != 0) {
				count++;
				rivers.add(keys[n]);
			}
		}
		assertTrue(count > 0 && count < size);
		float sea = map.levels().water * units;
		byte[] kind = InputRules.nodeKinds(base, land, sea);
		byte[] owned = InputRules.ownership(kind, width, grid.height(), 96 / grid.spacing());
		drivers(map, grid, erodibility, rain);
		return new Points(normalized, new LatticeSampler.Sampled(base, kind, owned, erodibility, rain,
			rivers.stream().mapToLong(Long::longValue).toArray(), count, sea, units, HydrologyInput.BoundaryMode.LEGACY_CUT));
	}

	// One anchored component on at most 17 x 17 nodes, independent of the production flood queue.
	private static void visit(PreparationLattice grid, boolean[] candidates, byte[] land, int i, int j) {
		if (i < 0 || j < 0 || i >= grid.width() || j >= grid.height()) return;
		int n = j * grid.width() + i;
		if (!candidates[n] || land[n] != 0) return;
		land[n] = 1;
		for (int z = j - 1; z <= j + 1; z++) {
			for (int x = i - 1; x <= i + 1; x++) visit(grid, candidates, land, x, z);
		}
	}

	private static void drivers(Heightmap map, PreparationLattice grid, float[] erodibility, float[] rain) {
		int width = SIDE / 64 + 1;
		float[] e = new float[width * width], r = new float[width * width];
		var cell = new Cell();
		for (int k = 0; k < e.length; k++) {
			int x = grid.originX() + k % width * 64, z = grid.originZ() + k / width * 64;
			map.applyTerrain(cell.reset(), x, z);
			VolcanoPopulator.modifyVolcanoType(cell, map.levels());
			e[k] = Drivers.erodibility(cell.terrain.getId());
			map.applyClimate(cell, x, z, true);
			r[k] = Drivers.rain(cell.moisture, Drivers.MOISTURE_LOW, Drivers.MOISTURE_HIGH);
		}
		for (int n = 0; n < grid.nodes(); n++) {
			int i = Math.round(n % grid.width() * grid.spacing() / 64.0F);
			int j = Math.round(n / grid.width() * grid.spacing() / 64.0F);
			erodibility[n] = e[j * width + i];
			rain[n] = r[j * width + i];
		}
	}

	private static void assertFields(LatticeSampler.Sampled expected, LatticeSampler.Sampled actual) {
		assertEquals(expected.unitsPerNormalized(), actual.unitsPerNormalized());
		assertEquals(Float.floatToRawIntBits(expected.seaLevel()), Float.floatToRawIntBits(actual.seaLevel()));
		assertEquals(expected.boundaryMode(), actual.boundaryMode());
		assertEquals(expected.landNodes(), actual.landNodes());
		assertArrayEquals(expected.nodeKind(), actual.nodeKind());
		assertArrayEquals(expected.owned(), actual.owned());
		assertArrayEquals(expected.riverContinents(), actual.riverContinents());
		assertBits(expected.baseElevation(), actual.baseElevation(), "base");
		assertBits(expected.erodibility(), actual.erodibility(), "erodibility");
		assertBits(expected.rain(), actual.rain(), "rain");
	}

	private static void assertBits(float[] expected, float[] actual, String field) {
		assertEquals(expected.length, actual.length, field);
		for (int n = 0; n < expected.length; n++) {
			assertEquals(Float.floatToRawIntBits(expected[n]), Float.floatToRawIntBits(actual[n]), field + " at " + n);
		}
	}

	private record Pool(WorkKey work, RawHeightPages pages) implements AutoCloseable {
		static Pool open(int units) {
			var terrain = new ChangeSet.Terrain(SEED, "overworld", "default", "registry", "coast", "lattice",
				Double.doubleToRawLongBits(units));
			var identity = new ChangeSet.Identity(ChangeSet.Arm.A0, terrain, "cut", "settings", 1, 1, 1, 1);
			var work = new WorkKey("sample", 1, identity, "cut", 1, false);
			// Both endpoints included, so a 192-block side spans seven 32-block pages.
			var capacity = new RawHeightPages.Capacity(7 * 7, 512, 0, 0, 0);
			return new Pool(work, new RawHeightPages(work, 1, capacity, null, false, null));
		}

		ChangeSet.Lease lease(int epoch) {
			return new ChangeSet.Lease(new ChangeSet.Revision(work.identity(), new EpochKey("cut", 30, epoch),
				epoch, 0, epoch, 0, 0, 0, 0));
		}

		RawHeightPages.Access bind(ChangeSet.Lease epoch) {
			var context = new SurfaceView.Context(SurfaceView.Stage.SAMPLING, "cut", "none", "none", "grid", 0, "hybrid", 1, 0, 0);
			return pages.bind(epoch, new SurfaceView.Key(epoch.revision(), SurfaceView.Layer.RAW, SurfaceView.Unit.NORMALIZED_FLOAT, context, 1));
		}

		@Override public void close() {
			pages.release(new WorkState(work, 0, 5, false, true));
			assertEquals(0, pages.retainedBytes());
		}
	}
}
