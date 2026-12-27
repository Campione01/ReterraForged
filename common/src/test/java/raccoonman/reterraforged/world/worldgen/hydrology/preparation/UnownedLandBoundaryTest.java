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
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Decision 13: a closed raw islet that nobody owns, across water from a river mouth, freezes nothing. */
class UnownedLandBoundaryTest {
	private static final int SEED = 42;
	private static final int SPACING = 8;
	private static final int MOUTH_X = 120, ISLET_X = 136, RIVER_Z = 8;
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

	@Test
	void unownedIsletAcrossWaterLeavesTheRiverMouthOpenToTheSea() throws Exception {
		var sampled = sample();
		var lattice = sampled.lattice();
		int islet = index(lattice, ISLET_X, RIVER_Z), mouth = index(lattice, MOUTH_X, RIVER_Z);
		assertEquals(HydrologyInput.UNOWNED_LAND, sampled.sampled().nodeKind()[islet]);
		assertEquals(0, sampled.sampled().owned()[islet]);
		assertEquals(HydrologyInput.LAND, sampled.sampled().nodeKind()[mouth]);
		assertEquals(1, sampled.sampled().owned()[mouth]);
		// Only OUTSIDE, which lies above sea level, becomes unowned land, so the solver never meets unowned land at or below sea
		// level, the one case where its fixed base at its own height differs from the sea-level base of non-land.
		byte[] kinds = sampled.sampled().nodeKind();
		for (int n = 0; n < kinds.length; n++) {
			if (kinds[n] == HydrologyInput.UNOWNED_LAND) {
				assertTrue(sampled.sampled().baseElevation()[n] > sampled.sampled().seaLevel(), "unowned node " + n + " above sea level");
			}
		}

		var input = input(sampled);
		var result = HydrologySolver.solveDetailed(input, false);
		assertFalse(result.frozen.get(mouth), "the river mouth must not be frozen by unowned land");
		assertTrue(result.state.active(mouth));
		assertEquals(0, result.partition.foreignLandNodes());
		assertEquals(1, result.partition.unownedLandNodes());
		assertEquals(0, result.partition.frozenOwnedLandNodes());
		assertTrue(result.partition.foreignEndingChannels().isEmpty());
		assertTrue(result.partition.unownedEndingChannels().isEmpty());
		assertTrue(result.partition.edgeEndingChannels().isEmpty());
		assertEquals(input.baseElevation[islet], result.state.z[islet]);
		int end = mouth;
		while (result.solve.routing.receiver[end] >= 0) end = result.solve.routing.receiver[end];
		assertEquals(HydrologyInput.OCEAN, result.kinds[end], "the mouth drains into the sea");
		ChannelNetwork.Reach river = result.network.reaches.stream()
			.filter(reach -> Arrays.stream(reach.nodes).anyMatch(node -> node == mouth)).findFirst().orElseThrow();
		assertEquals(HydrologyInput.OCEAN, result.kinds[river.endNode], "the drawn channel ends in the sea");

		// The same islet as another landmass's land lies across water: since decision 14 its band does not cross the strait
		// either, but the square band it replaced would have frozen the mouth.
		byte[] foreign = input.nodeKind.clone();
		foreign[islet] = HydrologyInput.FOREIGN_LAND;
		var divide = HydrologySolver.solveDetailed(withKinds(input, foreign), false);
		assertFalse(divide.frozen.get(mouth));
		assertTrue(divide.partition.foreignBandAcrossWaterNodes() > 0);
		assertTrue(divide.partition.foreignEndingChannels().isEmpty());
	}

	private static LatticeSampler.SampledLattice sample() throws FluvialPreparationRefusedException {
		var terrain = terrain();
		HydrologyDomainDescriptor descriptor = new CanonicalLandmassResolver().resolveContaining(IslandDomainResolver.Request.create(SEED,
			new IslandDomainFingerprint("1".repeat(64)), 0, 0, TerrainSurfaceSampler.heightmap(terrain))).orElseThrow();
		var geometry = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(terrain), () -> false);
		geometry.prepare();
		var candidate = PreparationLattice.coverageCandidate(geometry.seedBounds(), 100_000, SPACING).orElseThrow();
		var scheduler = HydrologyScheduler.production(1);
		try {
			return LatticeSampler.sampleCanonicalGrowing(terrain, candidate, descriptor, scheduler, () -> false, ignored -> {}, 100_000,
				(old, next, reclaimable, added) -> {}, null, true, geometry, new LatticeSampler.SamplingMetrics());
		} finally {
			scheduler.closeAndAwait();
		}
	}

	private static HydrologyInput input(LatticeSampler.SampledLattice sampled) {
		var input = SolveBackends.input(sampled.lattice(), sampled.sampled(), context.preset.fluvialErosion(), SEED, 1, SolveControl.NONE, null);
		input.network.areaChannel = 64.0 * SPACING * SPACING;
		// Scale the density-based trunk threshold to the same 64 lattice cells on this small island.
		ChannelStarts.configure(input.network, 650_000.0 / input.network.areaChannel, null, null);
		return input;
	}

	private static HydrologyInput withKinds(HydrologyInput source, byte[] kinds) {
		return new HydrologyInput(source.originX, source.originZ, source.spacing, source.width, source.height, source.seaLevel,
			source.baseElevation, kinds, source.owned, source.erodibility, source.rain, source.erosion, source.network,
			source.read, source.control, source.threadFactory, source.boundaryMode);
	}

	/** One coarse island draining east along z = 8, and a 5 by 5 block islet with no 16-grid sample across a strait. */
	private static Heightmap terrain() {
		Heightmap original = context.generator.getHeightmap();
		float water = original.levels().water;
		BiPredicate<Integer, Integer> island = (x, z) -> Math.abs(x) <= MOUTH_X && Math.abs(z) <= MOUTH_X;
		BiPredicate<Integer, Integer> islet = (x, z) -> Math.abs(x - ISLET_X) <= 2 && Math.abs(z - RIVER_Z) <= 2;
		return new Heightmap((cell, xf, zf) -> {
			int x = (int) xf, z = (int) zf;
			if (island.test(x, z)) {
				cell.height = water + 0.01F + (MOUTH_X - x) * 0.0002F + Math.abs(z - RIVER_Z) * 0.0003F;
				cell.continentEdge = 1.0F;
			} else if (islet.test(x, z)) {
				cell.height = water + 0.002F;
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
