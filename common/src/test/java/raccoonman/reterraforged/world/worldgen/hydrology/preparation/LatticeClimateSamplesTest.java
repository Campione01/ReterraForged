package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class LatticeClimateSamplesTest {
	@Test
	void stagedDriverSitesSaveNativeReadsAndPreserveBothClimateHashesAndSampledFields() throws Exception {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
		try (var scheduler = HydrologyScheduler.production(4)) {
			var terrainCalls = new AtomicInteger();
			var nativeMap = context.generator.getHeightmap();
			var map = new Heightmap((cell, x, z) -> {
				terrainCalls.incrementAndGet();
				boolean land = Math.abs(x) <= 16 && Math.abs(z) <= 16;
				cell.height = land ? 0.51f : 0.12f;
				cell.continentEdge = land ? 1f : 0f;
			}, (cell, x, z) -> {}, nativeMap.continent(), nativeMap.climate(), nativeMap.levels(), nativeMap.controlPoints(),
				1f, nativeMap.beachNoise(), nativeMap.fakeWaterBiomeResolver());
			var surface = TerrainSurfaceSampler.heightmap(map);
			var descriptor = new CanonicalLandmassResolver().resolveContaining(IslandDomainResolver.Request.create(42,
				new IslandDomainFingerprint("1".repeat(64)), 0, 0, surface)).orElseThrow();
			var geometry = new LandmassOwnership(descriptor, surface, () -> false);
			geometry.prepare();
			var lattice = new PreparationLattice(-192, -128, 8, 49, 41, true);
			var key = ArtifactFingerprint.hashUtf8("climate sampling fixture");
			var stagedCalls = new AtomicInteger();
			var output = new AtomicReference<float[]>();
			var metrics = new LatticeSampler.SamplingMetrics((heightmap, grid, staged) -> {
				output.set(staged.erodibility);
				int before = terrainCalls.get();
				var controls = FluvialDriverSampler.climateRunoff(heightmap, grid, 42, key, SolveControl.NONE, staged);
				stagedCalls.set(terrainCalls.get() - before);
				return controls;
			});
			var actual = LatticeSampler.sampleCanonicalGrowing(map, lattice, descriptor, scheduler, () -> false, ignored -> {},
				100_000, (old, next, reclaimable, added) -> {}, null, true, geometry, metrics);
			assertEquals(lattice, actual.lattice());
			assertSame(output.get(), actual.sampled().erodibility());
			int before = terrainCalls.get();
			var reference = FluvialDriverSampler.climateRunoff(map, lattice, 42, key, SolveControl.NONE);
			int scalarCalls = terrainCalls.get() - before;
			var bounds = ClimateRunoffControls.ControlBounds.enclosing(lattice.originX(), lattice.originZ(), lattice.spacing(), lattice.width(), lattice.height());
			assertEquals(bounds.width() * bounds.height(), scalarCalls - stagedCalls.get());
			assertEquals(reference.sample(-192, -128, 8, 49, 41, SolveControl.NONE).receipt(),
				actual.climate().sample(-192, -128, 8, 49, 41, SolveControl.NONE).receipt());
			var scalar = LatticeSampler.sampleCanonicalGrowing(map, lattice, descriptor, scheduler, () -> false, ignored -> {},
				100_000, (old, next, reclaimable, added) -> {}, null, true, geometry, new LatticeSampler.SamplingMetrics());
			assertEquals(SampledInputFingerprint.of(lattice, scalar.sampled(), () -> false), SampledInputFingerprint.of(lattice, actual.sampled(), () -> false));
			assertNull(scalar.climate());
			assertNull(LatticeClimateSamples.forLattice(new PreparationLattice(-191, -128, 8, 49, 41, true), 7, 6));
			assertNull(LatticeClimateSamples.forLattice(new PreparationLattice(0, 0, 64, 7, 6, true), 7, 6));
			assertNull(LatticeClimateSamples.forLattice(new PreparationLattice(0, 0, 8, 3, 3, true), 1, 1));
		} finally {
			context.close();
		}
	}
}
