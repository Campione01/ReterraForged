package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class NativeAdaptiveTerrainTest {
	static final CanonicalWorldFixture.Land TWO_ISLANDS_WITH_TONGUE = (x, z) ->
		Math.abs(z) <= 16 && (Math.abs(x) <= 16 || Math.abs(x - 512) <= 16)
		|| z == 1 && x >= 426 && x <= 496;

	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	@Test
	void theDraftShoreCannotRelayItsWesternNeighbors64StepAttachment() {
		int seed = 1189627736, x = -2565, z = 2518;
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		preset.fluvialErosion().fastMode = false;
		preset.fluvialErosion().maximumComputedIslands = 1;
		var noises = TestContexts.noise(preset);
		var world = GeneratorContext.makeUncached(preset, noises, seed, 3, 0, 2, null);
		try {
			var heightmap = world.generator.getHeightmap();
			var sampler = TerrainSurfaceSampler.heightmap(heightmap);
			var scope = new CanonicalLandmassResolver().scope(new IslandDomainResolver.Request(
				seed, IslandDomainFingerprint.from(preset), x, z, sampler, () -> false, ignored -> {}));
			var spawn = assertInstanceOf(CanonicalLandmassResolver.Owned.class, scope.resolveDetailed(-3072, 3328));
			var donor = assertInstanceOf(CanonicalLandmassResolver.Owned.class, scope.resolveDetailed(-2592, 2480));
			assertEquals(spawn.descriptor().id(), donor.descriptor().id());
			assertEquals(new CanonicalLandmassResolver.LandProjection(-2592, 2480, 64), scope.projectKnownLand(x - 1, z));
			var miss = new AtomicReference<CanonicalLandmassResolver.SubgridMiss>();
			assertNull(scope.projectKnownLand(x, z, miss::set));
			assertEquals(CanonicalLandmassResolver.SubgridMiss.CONNECTED_BEYOND_LIMIT, miss.get());
			try (var terrain = new NativeAdaptiveTerrain(heightmap, spawn.descriptor(), scope, SolveControl.NONE, 1, null, null)) {
				var west = terrain.sample(x - 1, z);
				assertEquals(Kind.OWNED, west.kind());
				assertFalse(west.unattached(), "the western neighbour has its own certified 64-step path");
				var shore = terrain.sample(x, z);
				assertEquals(Kind.OWNED, shore.kind());
				assertTrue(shore.unattached(), "the shore cannot relay its neighbour's path");
				var far = terrain.farWitness(x, z);
				assertNotNull(far);
				assertEquals(spawn.descriptor().id(), far.ownerId());
				var witnessed = assertInstanceOf(CanonicalLandmassResolver.Owned.class, scope.resolveDetailed(far.x(), far.z()));
				assertEquals(witnessed.descriptor().id(), far.ownerId());
			}
		} finally {
			world.close();
		}
	}

	@Test
	void aForeignWitnessAt71StepsExcludesOnlyTheOtherDomain() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false);
		var preparation = CanonicalWorldFixture.preparation(preset, 0, () -> 512L << 20, TWO_ISLANDS_WITH_TONGUE, new AtomicInteger());
		var world = CanonicalWorldFixture.context(preset, 0, TWO_ISLANDS_WITH_TONGUE, new AtomicInteger());
		try {
			var heightmap = world.generator.getHeightmap();
			var west = assertInstanceOf(LandmassPreparation.Resolved.class, preparation.resolve(BlockPos.ZERO, work)).descriptor();
			var east = assertInstanceOf(LandmassPreparation.Resolved.class, preparation.resolve(new BlockPos(512, 0, 0), work)).descriptor();
			assertNotEquals(west.id(), east.id());
			for (var descriptor : List.of(west, east)) {
				var owner = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(heightmap), () -> false);
				owner.prepare();
				try (var terrain = new NativeAdaptiveTerrain(heightmap, descriptor, owner.adaptiveScope(), SolveControl.NONE, 1, null, null)) {
					var far = terrain.farWitness(426, 1);
					assertNotNull(far);
					assertEquals(496, far.x());
					assertEquals(0, far.z());
					assertEquals(east.id(), far.ownerId());
					boolean ownsTongue = descriptor.id().equals(east.id());
					var tip = terrain.sample(426, 1);
					assertEquals(ownsTongue ? Kind.OWNED : Kind.FOREIGN, tip.kind());
					assertEquals(ownsTongue, tip.unattached());
				}
			}
		} finally {
			world.close();
		}
	}

	@Test
	void aWideCensusAdmitsCompleteFrameRowsAndReusesUnbackedNeighbors() {
		var bounds = new Bounds(-11712, -38592, 39553, 3457);
		assertEquals(2_155_641_985L, bounds.area());
		assertEquals(256, NativeAdaptiveTerrain.bandRows(bounds));
		assertTrue(NativeAdaptiveTerrain.censusWorkspace(bounds) >= 51_265L * 256 * (Float.BYTES + 1));
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 32 && Math.abs(z) <= 32;
		var preparation = CanonicalWorldFixture.preparation(preset, 0, () -> 512L << 20, land, new AtomicInteger());
		var domain = assertInstanceOf(LandmassPreparation.Resolved.class, preparation.resolve(BlockPos.ZERO,
			PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false))).descriptor();
		var reads = new AtomicInteger();
		var world = CanonicalWorldFixture.context(preset, 0, (x, z) -> {
			reads.incrementAndGet();
			return land.land(x, z);
		}, new AtomicInteger());
		try {
			var heightmap = world.generator.getHeightmap();
			var owner = new LandmassOwnership(domain, TerrainSurfaceSampler.heightmap(heightmap), () -> false);
			owner.prepare();
			try (var terrain = new NativeAdaptiveTerrain(heightmap, domain, owner.adaptiveScope(), SolveControl.NONE, 1, null, null)) {
				terrain.census(bounds);
				int before = reads.get();
				float west = terrain.base(-1, 0);
				terrain.base(0, 0);
				assertEquals(Float.floatToRawIntBits(west), Float.floatToRawIntBits(terrain.base(-1, 0)));
				assertEquals(2, reads.get() - before);
			}
		} finally {
			world.close();
		}
	}

	@Test
	void theCensusRetainsExactHeightsAcrossFrameEviction(@TempDir Path dir) {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96;
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false);
		var preparation = CanonicalWorldFixture.preparation(preset, 42, () -> 512L << 20, land, new AtomicInteger());
		var descriptor = assertInstanceOf(LandmassPreparation.Resolved.class, preparation.resolve(BlockPos.ZERO, work)).descriptor();
		var reads = new AtomicInteger();
		var world = CanonicalWorldFixture.context(preset, 42, (x, z) -> {
			reads.incrementAndGet();
			return land.land(x, z);
		}, new AtomicInteger());
		try {
			var heightmap = world.generator.getHeightmap();
			var owner = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(heightmap), () -> false);
			owner.prepare();
			var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("census frame test"), ignored -> 16L << 30);
			try (var terrain = new NativeAdaptiveTerrain(heightmap, descriptor, owner.adaptiveScope(), SolveControl.NONE, 2, null, scratch)) {
				var bounds = new Bounds(-113, -112, 112, 113);
				var census = terrain.census(bounds);
				for (int fromZ : new int[] {-112, 0}) {
					int toZ = fromZ == 0 ? 113 : 0;
					census.sampleBand(fromZ, toZ);
					for (int z = fromZ; z < toZ; z++) {
						for (int x = bounds.x0(); x < bounds.x1(); x++) census.kindAt(x, z);
					}
					census.rememberBand();
				}
				int afterCensus = reads.get();
				float west = terrain.base(-47, 13), east = terrain.base(45, 13);
				assertEquals(Float.floatToRawIntBits(west), Float.floatToRawIntBits(terrain.base(-47, 13)));
				assertEquals(afterCensus, reads.get(), "raw frame recall should perform zero terrain samples");
				assertEquals(Float.floatToRawIntBits(exact(heightmap, -47, 13)), Float.floatToRawIntBits(west));
				assertEquals(Float.floatToRawIntBits(exact(heightmap, 45, 13)), Float.floatToRawIntBits(east));
			}
			int withoutScratch = reads.get();
			try (var terrain = new NativeAdaptiveTerrain(heightmap, descriptor, owner.adaptiveScope(), SolveControl.NONE, 2, null, null)) {
				terrain.base(-47, 13);
				terrain.base(45, 13);
				terrain.base(-47, 13);
			}
			assertEquals(3, reads.get() - withoutScratch, "the demand path samples each evicted point");
		} finally {
			world.close();
		}
	}

	private static float exact(Heightmap heightmap, int x, int z) {
		var cell = new Cell();
		heightmap.applyLatticeTerrain(cell, x, z);
		return (float) (cell.height * (double) heightmap.levels().worldHeight);
	}
}
