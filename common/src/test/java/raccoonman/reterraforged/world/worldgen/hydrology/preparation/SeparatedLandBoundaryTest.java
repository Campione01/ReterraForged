package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.function.BiPredicate;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelStarts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Decision 17: only land of another landmass in this landmass's own 16-block land region seeds the foreign band. */
class SeparatedLandBoundaryTest {
	private static final int SEED = 42;
	private static final IslandDomainFingerprint FINGERPRINT = new IslandDomainFingerprint("1".repeat(64));
	private static GeneratorContext context;

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
	}

	@AfterAll
	static void closeContext() {
		context.close();
	}

	/** At spacing 24 the other landmass touches the mouth diagonally on the lattice; at 16 blocks a strait separates them. */
	@Test
	void anotherRegionsLandTouchingTheMouthOnTheLatticeFreezesNothing() throws Exception {
		var terrain = strait();
		HydrologyDomainDescriptor descriptor = resolve(TerrainSurfaceSampler.heightmap(terrain), 0, 0);
		var other = resolve(TerrainSurfaceSampler.heightmap(terrain), 256, 256);
		assertFalse(descriptor.id().equals(other.id()), "two landmasses");
		var geometry = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(terrain), () -> false);
		geometry.prepare();
		var candidate = PreparationLattice.coverageCandidate(geometry.seedBounds(), 100_000, 24).orElseThrow();
		LatticeSampler.SampledLattice sampled;
		var scheduler = HydrologyScheduler.production(1);
		try {
			sampled = LatticeSampler.sampleCanonicalGrowing(terrain, candidate, descriptor, scheduler, () -> false, ignored -> {}, 100_000,
				(old, next, reclaimable, added) -> {}, null, true, geometry, new LatticeSampler.SamplingMetrics());
		} finally {
			scheduler.closeAndAwait();
		}
		var lattice = sampled.lattice();
		int mouth = index(lattice, 120, 0), touching = index(lattice, 144, 24), strait = index(lattice, 144, 0);
		assertEquals(HydrologyInput.LAND, sampled.sampled().nodeKind()[mouth]);
		assertEquals(HydrologyInput.OCEAN, sampled.sampled().nodeKind()[strait]);
		assertEquals(HydrologyInput.UNOWNED_LAND, sampled.sampled().nodeKind()[touching], "another region's land is not a divide");

		var input = SolveBackends.input(lattice, sampled.sampled(), context.preset.fluvialErosion(), SEED, 1, SolveControl.NONE, null);
		input.network.areaChannel = 16.0 * 24 * 24;
		// Scale the density-based trunk threshold to the same 16 lattice cells on this small island.
		ChannelStarts.configure(input.network, 650_000.0 / input.network.areaChannel, null, null);
		var result = HydrologySolver.solveDetailed(input, false);
		assertFalse(result.frozen.get(mouth), "the mouth is not frozen");
		assertTrue(result.partition.foreignEndingChannels().isEmpty());
		assertTrue(result.partition.unownedEndingChannels().isEmpty());
		ChannelNetwork.Reach river = result.network.reaches.stream()
			.filter(reach -> Arrays.stream(reach.nodes).anyMatch(node -> node == mouth)).findFirst().orElseThrow();
		assertEquals(HydrologyInput.OCEAN, result.kinds[river.endNode], "the river ends in the strait");

		// The same nodes as FOREIGN_LAND touch the mouth through land on the lattice, so decision 14's band would freeze it.
		byte[] foreign = input.nodeKind.clone();
		for (int i = 0; i < foreign.length; i++) if (foreign[i] == HydrologyInput.UNOWNED_LAND) foreign[i] = HydrologyInput.FOREIGN_LAND;
		var divide = HydrologySolver.solveDetailed(new HydrologyInput(input.originX, input.originZ, input.spacing, input.width, input.height,
			input.seaLevel, input.baseElevation, foreign, input.owned, input.erodibility, input.rain, input.erosion, input.network, input.read,
			input.control, input.threadFactory, input.boundaryMode), false);
		assertTrue(divide.frozen.get(mouth));
		assertFalse(divide.partition.foreignEndingChannels().isEmpty());
	}

	/** Two coarse identities joined by land at 16 blocks share one region: their geodesic divide keeps the band. */
	@Test
	void foreignLandInTheOwnLandRegionStillFreezesItsBand() throws Exception {
		BiPredicate<Integer, Integer> land = (x, z) -> z == 0 && (x >= 0 && x <= 16 || x >= 240 && x <= 256)
			|| (x == 16 || x == 240) && z >= 0 && z <= 800 || z == 800 && x >= 16 && x <= 240;
		TerrainSurfaceSampler terrain = (x, z, out) -> {
			boolean dry = land.test(x, z);
			out.set(dry ? 1 : 0, dry ? .75F : .25F, .25F, .5F, 0, 0);
		};
		var a = resolve(terrain, 0, 0);
		var b = resolve(terrain, 256, 0);
		assertFalse(a.id().equals(b.id()));
		var geometry = new LandmassOwnership(a, terrain, () -> false);
		geometry.prepare();
		var lattice = new PreparationLattice(64, 760, 8, 25, 11, true);
		float[] elevation = new float[lattice.nodes()];
		byte[] candidates = new byte[lattice.nodes()];
		long[] riverMaps = new long[lattice.nodes()];
		for (int n = 0; n < candidates.length; n++) {
			int x = lattice.blockX(n % lattice.width()), z = lattice.blockZ(n / lattice.width());
			boolean dry = land.test(x, z);
			elevation[n] = dry ? 80F : 40F;
			if (dry && geometry.land(x, z)) candidates[n] = NodeKindBuilder.CANDIDATE;
		}
		int count = NodeKindBuilder.completePartition(lattice, candidates, () -> false, new NodeKindBuilder.BorderContact());
		var kinds = NodeKindBuilder.classify(lattice, elevation, candidates, riverMaps, 63F, () -> false, ignored -> false, count, geometry);
		int own = index(lattice, 136, 800), neighbour = index(lattice, 144, 800), inner = index(lattice, 128, 800);
		assertEquals(HydrologyInput.LAND, kinds.nodeKind()[own]);
		assertEquals(HydrologyInput.FOREIGN_LAND, kinds.nodeKind()[neighbour]);
		float[] rock = new float[lattice.nodes()], rain = new float[lattice.nodes()];
		Arrays.fill(rock, 1F);
		Arrays.fill(rain, 1F);
		var input = new HydrologyInput(lattice.originX(), lattice.originZ(), lattice.spacing(), lattice.width(), lattice.height(), 63.0,
			elevation, kinds.nodeKind(), kinds.owned(), rock, rain, ErosionParameters.builder().set("threads", "1").build(),
			new ChannelNetwork.Parameters(), new ReadParameters(), null, null, HydrologyInput.BoundaryMode.OWNED_DIVIDE);
		var result = HydrologySolver.solveDetailed(input, false);
		assertTrue(result.foreignFrozen.get(own));
		assertTrue(result.foreignFrozen.get(inner));
	}

	private static HydrologyDomainDescriptor resolve(TerrainSurfaceSampler terrain, int x, int z) {
		return new CanonicalLandmassResolver().resolveContaining(IslandDomainResolver.Request.create(SEED, FINGERPRINT, x, z, terrain)).orElseThrow();
	}

	/** Landmass A drains east along z = 0; landmass B starts across a strait, its corner one diagonal lattice step from A's mouth. */
	private static Heightmap strait() {
		Heightmap original = context.generator.getHeightmap();
		float water = original.levels().water;
		BiPredicate<Integer, Integer> a = (x, z) -> Math.abs(x) <= 124 && Math.abs(z) <= 124;
		BiPredicate<Integer, Integer> b = (x, z) -> x >= 140 && x <= 420 && z >= 20 && z <= 420;
		return new Heightmap((cell, xf, zf) -> {
			int x = (int) xf, z = (int) zf;
			if (a.test(x, z)) {
				cell.height = water + 0.01F + (120 - x) * 0.0002F + Math.abs(z) * 0.0003F;
				cell.continentEdge = 1.0F;
			} else if (b.test(x, z)) {
				cell.height = water + 0.05F;
				cell.continentEdge = 1.0F;
			} else {
				cell.height = water - 0.05F;
				cell.continentEdge = 0.0F;
			}
			cell.continentX = 0;
			cell.continentZ = 0;
		}, (cell, x, z) -> {}, original.continent(), original.climate(), original.levels(), original.controlPoints(),
			1.0F, original.beachNoise(), original.fakeWaterBiomeResolver());
	}

	private static int index(PreparationLattice lattice, int x, int z) {
		return (z - lattice.originZ()) / lattice.spacing() * lattice.width() + (x - lattice.originX()) / lattice.spacing();
	}
}
