package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkState;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

class NativeCensusPagesTest {
	private static final int SEED = 42;
	private final PreparationLattice GRID = new PreparationLattice(-19, -13, 12, 7, 5, false);
	private final Bounds CUT = new Bounds(GRID.originX(), GRID.originZ(), GRID.maxX() + 1, GRID.maxZ() + 1);
	private final Bounds PROVEN = new Bounds(-19, -13, 13, 19);

	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	@Test
	void fourClippedBandsDoNotCarryLastGroupsMaskIntoTheTail() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		// Clip both axes off tile, anchor and 256-row boundaries. A narrow land
		// bridge crosses zero. The following group contains only water.
		var world = CanonicalWorldFixture.context(preset, SEED, (x, z) -> Math.abs(x) <= 32 && Math.abs(z) <= 32
			|| x == 1 && z > 32 && z <= 102, new AtomicInteger());
		var map = world.generator.getHeightmap();
		var bounds = new Bounds(-129, -171, 127, 813);
		var scope = new CanonicalLandmassResolver().scope(new IslandDomainResolver.Request(
			SEED, IslandDomainFingerprint.from(preset), 0, 0, TerrainSurfaceSampler.heightmap(map), () -> false, ignored -> {}));
		var descriptor = assertInstanceOf(CanonicalLandmassResolver.Owned.class, scope.resolveDetailed(0, 0)).descriptor();
		try (var pool = Pool.open(SEED, map.levels().worldHeight, new RawHeightPages.Capacity(5, 2, 0, 0, 0), false);
				var lease = pool.lease(1);
				var terrain = new NativeAdaptiveTerrain(map, descriptor, scope, SolveControl.NONE, 4, null, null)) {
			var access = pool.bind(lease, SurfaceView.Layer.RAW);
			var actual = terrain.census(bounds, null, null, access);
			var reference = terrain.census(bounds);
			for (int z0 = bounds.z0(); z0 < bounds.z1();) {
				int z1 = Math.min(bounds.z1(), z0 + 256 - Math.floorMod(z0, 256));
				actual.sampleBand(z0, z1, true);
				if (z0 == bounds.z0()) assertEquals(256L * (768 - z0), actual.metrics.exactColumns);
				reference.sampleBandSerial(z0, z1, true);
				for (int z = z0; z < z1; z++) {
					for (int x = bounds.x0(); x < bounds.x1(); x++) {
						assertEquals(reference.kindAt(x, z), actual.kindAt(x, z));
						assertEquals(reference.unattachedAt(x, z), actual.unattachedAt(x, z));
					}
				}
				assertEquals(reference.baseAt(1, z1 - 1), actual.baseAt(1, z1 - 1));
				z0 = z1;
			}
			assertEquals(bounds.area(), actual.metrics.exactColumns);
		} finally {
			world.close();
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void censusAddsOnlyExactColumnsAndRejectsOneBitPollution(boolean polluted) throws Exception {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var world = CanonicalWorldFixture.context(preset, SEED, (x, z) -> Math.abs(x) <= 32 && Math.abs(z) <= 32, new AtomicInteger());
		var map = world.generator.getHeightmap();
		int units = map.levels().worldHeight;
		try (var scheduler = HydrologyScheduler.production(2); var pool = Pool.open(SEED, units);
				var first = pool.lease(0); var next = pool.lease(1)) {
			var sampling = pool.bind(first, SurfaceView.Layer.RAW);
			var completed = LatticeSampler.sampleGrowing(map, GRID, new long[0], 16, 0, 0, scheduler, () -> false,
				ignored -> {}, ignored -> false, GRID.nodes(), (old, grid, reclaimable, added) -> fail("Unexpected growth"),
				new LatticeSampler.SamplingMetrics(null, sampling));
			assertEquals(GRID.nodes(), pool.drain("SAMPLING").costs().rawNewlyEvaluated());
			try (var held = sampling.pin(RawHeightKey.address(GRID.originX(), GRID.originZ()))) {
				assertNotNull(held);
				assertThrows(IllegalStateException.class, () -> pool.pages.handoff("CENSUS", next.revision()));
			}
			pool.pages.handoff("CENSUS", next.revision());
			assertThrows(IllegalStateException.class, sampling::requireRaw);
			var raw = pool.bind(next, SurfaceView.Layer.RAW);
			var scope = new CanonicalLandmassResolver().scope(new IslandDomainResolver.Request(
				SEED, IslandDomainFingerprint.from(preset), 0, 0, TerrainSurfaceSampler.heightmap(map), () -> false, ignored -> {}));
			var owner = assertInstanceOf(CanonicalLandmassResolver.Owned.class, scope.resolveDetailed(0, 0));
			try (var terrain = new NativeAdaptiveTerrain(map, owner.descriptor(), scope, SolveControl.NONE, 2, null, null, CensusMode.PROOF)) {
				if (!polluted) {
					assertThrows(IllegalStateException.class, () -> terrain.census(CUT, completed, sampling));
					var filtered = pool.bind(next, SurfaceView.Layer.FILTERED);
					assertThrows(IllegalStateException.class, () -> terrain.census(CUT, completed, filtered));
					rejectRecipe(terrain, completed, SEED + 1, units);
					rejectRecipe(terrain, completed, SEED, units + 1);
				}
				var census = terrain.census(CUT, completed, raw);
				// Only the first tile has every path to its nearest fine anchors inside this dry box.
				NativeCensusTile.DryBox dry = (x0, z0, x1, z1) -> x0 >= -32 && z0 >= -32 && x1 <= 24 && z1 <= 24;
				if (polluted) {
					// Off-grid, inside an exact tile. A prior lattice hit cannot mask the mutation.
					var cell = new Cell();
					map.applyLatticeTerrain(cell, 31, 7);
					int bits = Float.floatToRawIntBits(cell.height) ^ 1;
					float bad = raw.raw(31, 7, false, (x, z) -> Float.intBitsToFloat(bits));
					assertEquals(bits, Float.floatToRawIntBits(bad));
					assertThrows(IllegalStateException.class, () -> census.sampleBand(CUT.z0(), CUT.z1(), true, dry));
					return;
				}
				census.sampleBand(CUT.z0(), CUT.z1(), true, dry);
				assertEquals(PROVEN.area(), census.metrics.dryOwnedColumns);
				assertTrue(census.metrics.heightReads < census.metrics.exactColumns, "consume covered F8 sites before batch evaluation");
				assertEquals(CUT.area() - PROVEN.area(), census.metrics.exactColumns);
				var invoice = pool.drain("CENSUS");
				int hits = GRID.nodes() - 3 * 3; // Nine lattice samples were inside the proof.
				assertEquals(census.metrics.exactColumns, invoice.volumes().rawRequests());
				assertEquals(hits, invoice.costs().rawAlreadyPresent());
				assertEquals(census.metrics.exactColumns - hits, invoice.costs().rawNewlyEvaluated());
				assertEquals(0, invoice.costs().rawRecomputed());
				checkPages(map, raw);
			}
		} finally {
			world.close();
		}
	}

	@Test
	void aKnownPinIsKeptOnlyByAPoolThatHoldsItsLattice() throws Exception {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var world = CanonicalWorldFixture.context(preset, SEED, (x, z) -> true, new AtomicInteger());
		var map = world.generator.getHeightmap();
		try {
			for (var grid : new PreparationLattice[] {GRID, new PreparationLattice(-19, -13, 12, 2_000, 1_000, false)}) {
				try (var pool = Pool.open(SEED, map.levels().worldHeight); var lease = pool.lease(1)) {
					var lane = new CensusProofLane(map, CensusMode.PROOF, grid, null, pool.bind(lease, SurfaceView.Layer.RAW), null);
					var metrics = new NativeCensusMetrics();
					var cell = new Cell();
					map.applyLatticeTerrain(cell, 5, 11);
					assertEquals(cell.height, lane.point(5, 11, cell.height, metrics));
					assertEquals(1, metrics.fixedPinHeightReads);
					assertEquals(cell.height, lane.point(5, 11, Float.NaN, metrics));
					boolean kept = grid == GRID;
					assertEquals(kept ? 1 : 2, metrics.fixedPinHeightReads);
					assertEquals(kept ? 2 : 1, pool.drain("CENSUS").volumes().rawRequests());
				}
			}
		} finally {
			world.close();
		}
	}

	private void rejectRecipe(NativeAdaptiveTerrain terrain, LatticeSampler.SampledLattice completed, int seed, int units) {
		try (var pool = Pool.open(seed, units); var lease = pool.lease(1)) {
			var raw = pool.bind(lease, SurfaceView.Layer.RAW);
			assertThrows(IllegalArgumentException.class, () -> terrain.census(CUT, completed, raw));
		}
	}

	private void checkPages(Heightmap map, RawHeightPages.Access raw) {
		var point = new Cell();
		// Read validity without populating a miss, including the margins of each clipped page.
		for (int top = -32; top < CUT.z1(); top += RawHeightKey.EDGE) {
			for (int left = -32; left < CUT.x1(); left += RawHeightKey.EDGE) {
				try (var held = raw.pin(RawHeightKey.address(left, top))) {
					assertNotNull(held);
					var view = held.view(left, top);
					for (int z = top; z < top + RawHeightKey.EDGE; z++) {
						for (int x = left; x < left + RawHeightKey.EDGE; x++) {
							boolean grid = (x - GRID.originX()) % GRID.spacing() == 0 && (z - GRID.originZ()) % GRID.spacing() == 0;
							boolean valid = CUT.contains(x, z) && (grid || !PROVEN.contains(x, z));
							assertEquals(valid, view.valid(view.key(), x, z), "valid at " + x + ", " + z);
							if (!valid) continue;
							map.applyLatticeTerrain(point.reset(), x, z);
							long bits = Integer.toUnsignedLong(Float.floatToRawIntBits(point.height));
							assertEquals(bits, view.bitsAt(view.key(), x, z), "raw at " + x + ", " + z);
						}
					}
				}
			}
		}
	}

	record Pool(WorkKey work, RawHeightPages pages) implements AutoCloseable {
		static Pool open(int seed, int units) {
			return open(seed, units, new RawHeightPages.Capacity(9, 512, 9, 0, 0), true);
		}

		static Pool open(int seed, int units, RawHeightPages.Capacity capacity, boolean measured) {
			var terrain = new ChangeSet.Terrain(seed, "overworld", "fixture", "registry", "coast", "lattice",
				Double.doubleToRawLongBits(units));
			var identity = new ChangeSet.Identity(ChangeSet.Arm.A0, terrain, "cut", "settings", 1, 1, 1, 1);
			var work = new WorkKey("sample", 1, identity, "cut", 1, false);
			return new Pool(work, new RawHeightPages(work, 1, capacity, null, measured, null));
		}

		ChangeSet.Lease lease(int epoch) {
			return new ChangeSet.Lease(new ChangeSet.Revision(work.identity(), new EpochKey("cut", 30, epoch),
				epoch, 0, epoch, 0, 0, 0, 0));
		}

		RawHeightPages.Access bind(ChangeSet.Lease epoch, SurfaceView.Layer layer) {
			var context = new SurfaceView.Context(SurfaceView.Stage.SAMPLING, "cut", "none", "none", "grid", 0, "hybrid", 1, 0, 0);
			return pages.bind(epoch, new SurfaceView.Key(epoch.revision(), layer, SurfaceView.Unit.NORMALIZED_FLOAT, context, 1));
		}

		RawHeightPages.Invoice drain(String phase) {
			var timing = new PreparationMetrics.Timing(1, 1, -1, -1, -1, -1);
			return pages.drain(new PreparationMetrics.WorkSample(work, phase, 1, phase, "raw", 0, timing, false, null), null, null);
		}

		@Override public void close() {
			pages.release(new WorkState(work, 0, 5, false, true));
			assertEquals(0, pages.retainedBytes());
		}
	}
}
