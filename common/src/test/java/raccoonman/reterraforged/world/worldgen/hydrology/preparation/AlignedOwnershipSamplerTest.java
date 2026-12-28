package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.RefusedLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;

class AlignedOwnershipSamplerTest {
	@BeforeAll static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	// One 16-grid bridge with two different coarse owners. A raw path via z=11
	// reaches (272,16) first, but (256,16) wins the 14-step tie from (264,12).
	private static boolean bridge(int x, int z) {
		return z == 0 && (x == 0 || x == 512)
			|| z == 16 && x >= 0 && x <= 512 && x % 16 == 0
			|| z == 11 && x >= 256 && x <= 272
			|| (x == 256 || x == 272) && z >= 11 && z <= 16
			|| x == 264 && z == 12
			|| x == 0 && z >= 0 && z <= 16
			|| z == 36 && x >= 0 && x <= 144;
	}

	@ParameterizedTest
	@ValueSource(ints = {12, 16})
	void canonicalFieldsAndSearchCountersMatchTheOrderedProjector(int step) throws Exception {
		var context = CanonicalWorldFixture.context(TestContexts.preset(), 42, AlignedOwnershipSamplerTest::bridge, new AtomicInteger());
		try (var scheduler = HydrologyScheduler.production(4)) {
			Heightmap map = context.generator.getHeightmap();
			var surface = TerrainSurfaceSampler.heightmap(map);
			var descriptor = descriptor(surface);
			var oracle = new LandmassOwnership(descriptor, surface, () -> false);
			var actual = new LandmassOwnership(descriptor, surface, () -> false);
			oracle.prepare();
			actual.prepare();
			var grid = new PreparationLattice(-192, -192, step, 768 / step + 1, 384 / step + 1, true);
			var result = LatticeSampler.sampleCanonicalGrowing(map, grid, descriptor, scheduler, () -> false, ignored -> {},
				100_000, (old, next, reclaimable, added) -> fail("guarded grid"), null, true, actual, new LatticeSampler.SamplingMetrics());
			for (int n = 0; n < grid.nodes(); n++) {
				int x = grid.blockX(n % grid.width()), z = grid.blockZ(n / grid.width());
				boolean expected = bridge(x, z) && oracle.land(x, z);
				assertEquals(expected, result.sampled().nodeKind()[n] == HydrologyInput.LAND, "point " + x + "," + z);
			}
			assertEquals(oracle.subgridStats(), actual.subgridStats());
			if (step == 12) {
				assertEquals(1, actual.subgridStats().reattachedPoints());
				assertEquals(14, actual.subgridStats().maximumSteps());
				assertTrue(actual.subgridStats().unrepresentedMisses() > 0);
			} else {
				assertEquals(0, actual.subgridStats().reattachedPoints());
				assertEquals(0, actual.subgridStats().unrepresentedMisses());
			}
		} finally {
			context.close();
		}
	}

	@Test
	void tilesTakenAheadInANewJvmGiveTheSameLatticeAndAreCountedOnce() throws Exception {
		var context = CanonicalWorldFixture.context(TestContexts.preset(), 42, AlignedOwnershipSamplerTest::bridge, new AtomicInteger());
		boolean before = LatticeSampler.warm;
		try (var scheduler = HydrologyScheduler.production(4)) {
			var map = context.generator.getHeightmap();
			var surface = TerrainSurfaceSampler.heightmap(map);
			var descriptor = descriptor(surface);
			var grid = new PreparationLattice(-2_400, -2_400, 12, 400, 400, true);
			LatticeSampler.Sampled expected = null;
			for (boolean warm : new boolean[] {true, false}) {
				LatticeSampler.warm = warm;
				var geometry = new LandmassOwnership(descriptor, surface, () -> false);
				geometry.prepare();
				var progress = new ArrayList<Double>();
				var sampled = LatticeSampler.sampleCanonicalGrowing(map, grid, descriptor, scheduler, () -> false, progress::add,
					grid.nodes(), (old, next, reclaimable, added) -> fail("guarded grid"), null, true, geometry,
					new LatticeSampler.SamplingMetrics()).sampled();
				assertTrue(LatticeSampler.warm);
				assertEquals(1.0, progress.removeLast());
				assertEquals(0.95, progress.getLast(), 1e-12, "each node once");
				double tile = progress.get(1);
				if (warm) {
					expected = sampled;
					continue;
				}
				for (int i = 1; i <= LatticeSampler.TILES_AHEAD; i++) assertEquals(i * tile, progress.get(i), 1e-12, "tile by tile");
				assertTrue(progress.get(LatticeSampler.TILES_AHEAD + 1) > (LatticeSampler.TILES_AHEAD + 1.5) * tile, "then in bands");
				assertArrayEquals(expected.baseElevation(), sampled.baseElevation());
				assertArrayEquals(expected.nodeKind(), sampled.nodeKind());
				assertArrayEquals(expected.owned(), sampled.owned());
				assertArrayEquals(expected.riverContinents(), sampled.riverContinents());
				assertEquals(expected.landNodes(), sampled.landNodes());
			}
		} finally {
			LatticeSampler.warm = before;
			context.close();
		}
	}

	@Test
	void aRefusalBetweenProbeAndCommitSuppressesOnlyTheBfsHit() {
		var context = CanonicalWorldFixture.context(TestContexts.preset(), 42, AlignedOwnershipSamplerTest::bridge, new AtomicInteger());
		try {
			var map = context.generator.getHeightmap();
			var surface = TerrainSurfaceSampler.heightmap(map);
			var geometry = new LandmassOwnership(descriptor(surface), surface, () -> false);
			geometry.prepare();
			var grid = new PreparationLattice(0, 0, 12, 23, 3, true);
			int direct = grid.width(), tied = direct + 22;
			byte[] decisions = new byte[grid.nodes()];
			decisions[direct] = decisions[tied] = NodeKindBuilder.CANDIDATE;
			var batch = new AlignedOwnershipSampler(map, geometry, map.terrainBatch(256), () -> false);
			batch.resolve(grid, new int[] {direct, tied}, 2, decisions);
			assertEquals(new CanonicalLandmassResolver.LandProjection(256, 16, 14),
				geometry.adaptiveScope().projectKnownLand(264, 12));
			assertTrue(decisions[tied] > NodeKindBuilder.CANDIDATE, "the worker resolved the tie before publication");
			var refused = geometry.adaptiveScope().cache().refused();
			refused.add(RefusedLand.Patch.of(RefusedLand.Grid.RAW, CanonicalLandmassResolver.Limits.PRODUCTION,
				CanonicalLandmassResolver.IncompleteReason.CLASSIFIED_NODES,
				new long[] {HydrologyDomainDescriptor.pack(0, 12), HydrologyDomainDescriptor.pack(264, 12)}));
			assertTrue(geometry.land(0, 12));
			assertFalse(geometry.land(264, 12));
			assertEquals(NodeKindBuilder.CANDIDATE, AlignedOwnershipSampler.commit(geometry, 0, 12, decisions[direct]));
			assertEquals(0, AlignedOwnershipSampler.commit(geometry, 264, 12, decisions[tied]));
			assertEquals(0, geometry.subgridStats().reattachedPoints());
		} finally {
			context.close();
		}
	}

	@Test
	void aNativeCoastMatchesTheOrderedProjector() throws Exception {
		var preset = TestContexts.preset();
		preset.world().continent.continentScale = 600;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 5, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
		try (var scheduler = HydrologyScheduler.production(4)) {
			var map = context.generator.getHeightmap();
			var surface = TerrainSurfaceSampler.heightmap(map);
			var descriptor = nativeIsland(surface);
			var oracle = new LandmassOwnership(descriptor, surface, () -> false);
			var actual = new LandmassOwnership(descriptor, surface, () -> false);
			oracle.prepare();
			actual.prepare();
			var grid = PreparationLattice.coverageCandidate(actual.seedBounds(), 400_000, 12).orElseThrow();
			var result = LatticeSampler.sampleCanonicalGrowing(map, grid, descriptor, scheduler, () -> false, ignored -> {},
				400_000, (old, next, reclaimable, added) -> {}, null, true, actual, new LatticeSampler.SamplingMetrics());
			grid = result.lattice();
			var sample = new TerrainSurfaceSampler.Sample();
			int land = 0;
			for (int n = 0; n < grid.nodes(); n++) {
				int x = grid.blockX(n % grid.width()), z = grid.blockZ(n / grid.width());
				surface.sample(x, z, sample);
				boolean expected = sample.land() && oracle.land(x, z);
				if (expected) land++;
				assertEquals(expected, result.sampled().nodeKind()[n] == HydrologyInput.LAND, "point " + x + "," + z);
			}
			assertEquals(land, result.sampled().landNodes());
			assertEquals(oracle.subgridStats(), actual.subgridStats());
			assertTrue(land > 1_000 && actual.subgridStats().reattachedPoints() > 0, land + " LAND, " + actual.subgridStats());
		} finally {
			context.close();
		}
	}

	private static HydrologyDomainDescriptor nativeIsland(TerrainSurfaceSampler surface) {
		var sample = new TerrainSurfaceSampler.Sample();
		for (int i = 0; i < 400; i++) {
			int x = (i % 20 - 10) * 256, z = (i / 20 - 10) * 256;
			surface.sample(x, z, sample);
			if (!sample.land()) continue;
			var found = new CanonicalLandmassResolver().resolveContaining(IslandDomainResolver.Request.create(5,
				new IslandDomainFingerprint("1".repeat(64)), x, z, surface));
			if (found.isPresent() && found.get().coarseLandMask().length > 4) return found.get();
		}
		throw new AssertionError("no island near the origin");
	}

	@Test
	void aSharedWetStepRejectsBothPathsAndADryBatchKeepsItsLanes() {
		var context = CanonicalWorldFixture.context(TestContexts.preset(), 42, AlignedOwnershipSamplerTest::bridge, new AtomicInteger());
		try {
			var map = context.generator.getHeightmap();
			var batch = new OwnershipRequestBatch(map, map.terrainBatch(256));
			var wet = new boolean[256];
			// Both approaches meet the same gap at (264,13). The other approach stays on the western bank.
			batch.path(15, 264, 12, 272, 16, false, true);
			batch.path(2, 264, 12, 256, 16, false, true);
			batch.path(17, 0, 12, 0, 16, true, true);
			batch.resolve(wet, () -> false);
			assertTrue(wet[15] && wet[2]);
			assertFalse(wet[17]);
			wet[15] = false;
			batch.path(15, 0, 4, 0, 0, true, true);
			batch.resolve(wet, () -> false);
			assertFalse(wet[15]);
			assertTrue(wet[2]);
		} finally {
			context.close();
		}
	}

	@Test
	void splitWindowsKeepWetStepsAcrossFlushesAndNegativeSquareEdges() {
		var context = CanonicalWorldFixture.context(TestContexts.preset(), 42,
			(x, z) -> (x & 31) != 31 || (z & 31) != 8, new AtomicInteger());
		try {
			var map = context.generator.getHeightmap();
			var batch = new OwnershipRequestBatch(map, map.terrainBatch(256));
			var wet = new boolean[256];
			for (int lane = 0; lane < wet.length; lane++) {
				int sx = 32 * ((lane & 15) - 8), sz = 32 * ((lane >> 4) - 8);
				// Only the X-first path steps on (sx - 1, sz + 8).
				batch.path(lane, sx - 7, sz + 8, sx, sz, lane % 3 == 0, true);
			}
			batch.resolve(wet, () -> false);
			for (int lane = 0; lane < wet.length; lane++) assertEquals(lane % 3 == 0, wet[lane], "lane " + lane);
		} finally {
			context.close();
		}
	}

	@Test
	void landBlocksAnswerAsThePointSampler() {
		var preset = TestContexts.preset();
		preset.world().continent.continentScale = 600;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 5, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
		try {
			var map = context.generator.getHeightmap();
			var point = TerrainSurfaceSampler.heightmap(map);
			var blocks = new LandBlocks(map, map.terrainBatch(256));
			var random = new Random(9);
			var sample = new TerrainSurfaceSampler.Sample();
			int land = 0, count = 0;
			for (int walk = 0; walk < 60; walk++) {
				int x = random.nextInt(8_000) - 4_000, z = random.nextInt(8_000) - 4_000;
				for (int i = 0; i < 200; i++, count++) {
					point.sample(x, z, sample);
					boolean expected = sample.land();
					if (expected) land++;
					blocks.sample(x, z, sample);
					assertEquals(expected, sample.land(), "point " + x + "," + z);
					// 128 blocks away lies the block that shares the place in the memory.
					if (i % 7 == 6) x += random.nextBoolean() ? 128 : -128;
					else if (random.nextBoolean()) x += random.nextInt(3) - 1;
					else z += random.nextInt(3) - 1;
				}
			}
			assertTrue(land > count / 5 && land < count * 4 / 5, land + " of " + count);
		} finally {
			context.close();
		}
	}

	private static HydrologyDomainDescriptor descriptor(TerrainSurfaceSampler surface) {
		var request = IslandDomainResolver.Request.create(42, new IslandDomainFingerprint("1".repeat(64)), 0, 0, surface);
		return new CanonicalLandmassResolver().resolveContaining(request).orElseThrow();
	}
}
