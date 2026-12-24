package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.stream.LongStream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput.BoundaryMode;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class CanonicalFixedCoverageTest {
	private static final int SEED = 42;
	private static final int COARSE = 256;
	private static final PreparationLattice WEST = new PreparationLattice(-128, -128, 8, 33, 33, true);
	private static final PreparationLattice EAST = new PreparationLattice(64, -128, 8, 73, 33, true);
	private static final HydrologyBounds FRINGE_SEEDS = new HydrologyBounds(-16, 0, 144, 80);
	private static final PreparationLattice FRINGE_COVERAGE = new PreparationLattice(-192, -192, 8, 73, 49, true);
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
	void completeGeodesicFringeAndConnectedLobeArePlannedBeforeSampling() throws Exception {
		Set<Long> visits = ConcurrentHashMap.newKeySet();
		var heightmap = terrain(visits, CanonicalFixedCoverageTest::connectedFringe);
		var descriptor = resolved(heightmap, 0, 0);
		var geometry = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(heightmap), () -> false);
		geometry.prepare();
		assertEquals(FRINGE_SEEDS, geometry.seedBounds());
		assertEquals(FRINGE_COVERAGE, PreparationLattice.coverageCandidate(geometry.seedBounds(), 100_000, WEST.spacing()).orElseThrow());
		var result = sample(heightmap, WEST, descriptor, 4);
		assertEquals(FRINGE_COVERAGE, result.lattice());
		assertEquals(0, result.growthSteps());
		assertEquals(result.lattice().nodes(), result.sampled().baseElevation().length);
		assertEquals(BoundaryMode.OWNED_DIVIDE, result.sampled().boundaryMode());
		assertCompleteFringe(result);
		assertTrue(visits.contains(pack(152, 0)));
		assertUnownedBorder(result);
	}

	@Test
	void differentPlansNeverDuplicateForeignLand() throws Exception {
		var terrain = terrain(ConcurrentHashMap.newKeySet());
		var left = sample(terrain, WEST, descriptor(0, WEST), 1);
		var right = sample(terrain, EAST, descriptor(512, EAST), 4);
		assertEquals(EAST, right.lattice());
		assertEquals(0, right.growthSteps());
		assertNode(right, 512, 0, HydrologyInput.LAND, 1);
		assertNode(right, 128, 0, HydrologyInput.FOREIGN_LAND, 0);
		assertNode(right, 192, 32, HydrologyInput.FOREIGN_LAND, 0);
		assertNode(left, 192, 32, HydrologyInput.FOREIGN_LAND, 0);
		assertEquals(LandmassKind.FINE_ONLY, resolved(terrain, 192, 32).canonicalKind().orElseThrow());
		for (int z = -128; z <= 128; z += 8) {
			for (int x = 64; x <= 128; x += 8) {
				int leftOwns = left.sampled().owned()[index(left.lattice(), x, z)];
				int rightOwns = right.sampled().owned()[index(right.lattice(), x, z)];
				assertFalse(leftOwns != 0 && rightOwns != 0, "duplicate ownership at " + x + ", " + z);
			}
		}
	}

	@Test
	void plannedFringeSamplingIsBitIdenticalWithOneAndFourWorkers() throws Exception {
		var descriptor = descriptor(0, WEST);
		var terrain = terrain(ConcurrentHashMap.newKeySet(), CanonicalFixedCoverageTest::connectedFringe);
		var serial = sample(terrain, WEST, descriptor, 1);
		var parallel = sample(terrain, WEST, descriptor, 4);
		assertEquals(FRINGE_COVERAGE, serial.lattice());
		assertEquals(FRINGE_COVERAGE, parallel.lattice());
		assertEquals(0, serial.growthSteps());
		assertEquals(0, parallel.growthSteps());
		assertCompleteFringe(serial);
		assertUnownedBorder(serial);
		assertUnownedBorder(parallel);
		var a = serial.sampled();
		var b = parallel.sampled();
		assertArrayEquals(a.baseElevation(), b.baseElevation());
		assertArrayEquals(a.nodeKind(), b.nodeKind());
		assertArrayEquals(a.owned(), b.owned());
		assertArrayEquals(a.erodibility(), b.erodibility());
		assertArrayEquals(a.rain(), b.rain());
		assertArrayEquals(a.riverContinents(), b.riverContinents());
		assertEquals(a.landNodes(), b.landNodes());
		assertEquals(a.seaLevel(), b.seaLevel());
		assertEquals(a.unitsPerNormalized(), b.unitsPerNormalized());
		assertEquals(a.boundaryMode(), b.boundaryMode());
		assertEquals(SampledInputFingerprint.of(serial.lattice(), a, () -> false), SampledInputFingerprint.of(parallel.lattice(), b, () -> false));
	}

	@Test
	void detachedFineIslandCrossingTheFormerAttachmentRadiusIsPlannedAsAWhole() throws Exception {
		var terrain = terrain(ConcurrentHashMap.newKeySet(), (x, z) -> Math.abs(x) <= 16 && Math.abs(z) <= 16
			|| x >= 736 && x <= 880 && z >= 48 && z <= 80);
		var coarse = resolved(terrain, 0, 0);
		var descriptor = resolved(terrain, 736, 64);
		assertNotEquals(coarse.id(), descriptor.id());
		assertEquals(LandmassKind.FINE_ONLY, descriptor.canonicalKind().orElseThrow());
		assertEquals(descriptor.id(), resolved(terrain, 880, 64).id());
		var geometry = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(terrain), () -> false);
		geometry.prepare();
		assertEquals(new HydrologyBounds(736, 48, 880, 80), geometry.seedBounds());
		var candidate = PreparationLattice.coverageCandidate(geometry.seedBounds(), 100_000, WEST.spacing()).orElseThrow();
		var result = samplePrepared(terrain, candidate, descriptor, 4, 100_000, geometry, new LatticeSampler.SamplingMetrics());
		assertEquals(candidate, result.lattice());
		assertEquals(0, result.growthSteps());
		assertNode(result, 736, 64, HydrologyInput.LAND, 1);
		assertNode(result, 880, 64, HydrologyInput.LAND, 1);
		assertUnownedBorder(result);
	}

	@ParameterizedTest
	@ValueSource(ints = {8, 12})
	void fineOnlyLandmassUsesItsSixteenBlockIdentityMask(int spacing) throws Exception {
		// Removing exact 256-grid sites keeps this component source-free while leaving its 16-grid paths connected.
		BiPredicate<Integer, Integer> land = (x, z) -> x >= 1040 && x <= 1680 && z >= 16 && z <= 656
			&& (Math.floorMod(x, COARSE) != 0 || Math.floorMod(z, COARSE) != 0);
		var terrain = terrain(ConcurrentHashMap.newKeySet(), land);
		long[] mask = LongStream.rangeClosed(65, 105).flatMap(x -> LongStream.rangeClosed(1, 41)
			.filter(z -> land.test((int) x * 16, (int) z * 16)).map(z -> pack((int) x, (int) z))).toArray();
		var identity = new HydrologyBounds(1040, 16, 1680, 656);
		var descriptor = resolved(terrain, 1040, 16);
		assertEquals(LandmassKind.FINE_ONLY, descriptor.canonicalKind().orElseThrow());
		assertEquals(identity, descriptor.landBounds());
		assertArrayEquals(mask, descriptor.coarseLandMask());
		var geometry = new LandmassOwnership(descriptor, TerrainSurfaceSampler.heightmap(terrain), () -> false);
		geometry.prepare();
		var candidate = PreparationLattice.coverageCandidate(geometry.seedBounds(), 100_000, spacing).orElseThrow();
		var result = samplePrepared(terrain, candidate, descriptor, 4, 100_000, geometry, new LatticeSampler.SamplingMetrics());
		assertNode(result, 1200, 48, HydrologyInput.LAND, 1);
		assertTrue(result.sampled().landNodes() > 1000);
		assertEquals(BoundaryMode.OWNED_DIVIDE, result.sampled().boundaryMode());
		assertUnownedBorder(result);
	}

	@Test
	void canonicalRejectsCutPlansAndLegacySampleConstructionKeepsItsMode() throws Exception {
		var cut = new PreparationLattice(WEST.originX(), WEST.originZ(), WEST.spacing(), WEST.width(), WEST.height(), false);
		assertThrows(IllegalArgumentException.class, () -> sample(terrain(ConcurrentHashMap.newKeySet()), cut, descriptor(0, WEST), 1));
		var f = new float[0];
		var b = new byte[0];
		assertEquals(BoundaryMode.LEGACY_CUT, new LatticeSampler.Sampled(f, b, b, f, f, new long[0], 0, 62.0F, 256).boundaryMode());
	}

	@Test
	void fingerprintDistinguishesTheBoundaryContractWithoutChangingItsArrays() throws Exception {
		var result = sample(terrain(ConcurrentHashMap.newKeySet()), WEST, descriptor(0, WEST), 1);
		var sampled = result.sampled();
		var legacy = new LatticeSampler.Sampled(sampled.baseElevation(), sampled.nodeKind(), sampled.owned(),
			sampled.erodibility(), sampled.rain(), sampled.riverContinents(), sampled.landNodes(), sampled.seaLevel(), sampled.unitsPerNormalized());
		assertNotEquals(SampledInputFingerprint.of(result.lattice(), legacy, () -> false), SampledInputFingerprint.of(result.lattice(), sampled, () -> false));
		var input = SolveBackends.input(result.lattice(), sampled, context.preset.fluvialErosion(), SEED, 1, SolveControl.NONE, null);
		assertEquals(BoundaryMode.OWNED_DIVIDE, input.boundaryMode);
	}

	@Test
	void solvedCoverageKeepsOwnedFringeWithinItsPlannedBox() throws Exception {
		var terrain = terrain(ConcurrentHashMap.newKeySet(), CanonicalFixedCoverageTest::connectedFringe);
		var result = sample(terrain, WEST, descriptor(0, WEST), 1);
		var solved = HydrologySolver.solve(SolveBackends.input(result.lattice(), result.sampled(), context.preset.fluvialErosion(), SEED, 1, SolveControl.NONE, null));
		assertEquals(0, solved.excludedNodes);
		var ownership = PreparedOwnership.ofBounded(result.lattice(), solved.stored, () -> false);
		assertTrue(ownership.owns(152, 0));
		assertFalse(ownership.owns(result.lattice().maxX() + 1, 0));
	}

	@Test
	void canonicalGrowthCanContinueBeyondTheEditorLimitAndSeparatesBudgetOverflow() throws Exception {
		var tiny = new PreparationLattice(0, -16, 16, 3, 3, true);
		byte[] candidates = new byte[tiny.nodes()];
		candidates[index(tiny, 0, 0)] = NodeKindBuilder.CANDIDATE;
		var contact = new NodeKindBuilder.BorderContact();
		NodeKindBuilder.initialFlood(tiny, candidates, new long[] {pack(0, 0)}, COARSE, 0, 0, () -> false, contact);
		var legacy = new LatticeGrowth(tiny, COARSE, 10_000);
		var canonical = LatticeGrowth.canonical(tiny, 10_000, true);
		for (int i = 0; i < 32; i++) assertEquals(legacy.next(contact), canonical.next(contact));
		assertEquals(FluvialPreparationRefusedException.Kind.ISLAND_NOT_ENCLOSED,
			assertThrows(FluvialPreparationRefusedException.class, () -> legacy.next(contact)).kind());
		assertEquals(-33 * 512, canonical.next(contact).originX());
		assertThrows(LatticeGrowth.BudgetExceeded.class, () -> LatticeGrowth.canonical(tiny, tiny.nodes(), true).next(contact));
	}

	@Test
	void worldLimitMeasuresOwnedGeometryRatherThanThePaddedBox() throws Exception {
		var lattice = new PreparationLattice(0, -96, 96, 1701, 3, true);
		byte[] candidates = new byte[lattice.nodes()];
		candidates[index(lattice, 96, 0)] = NodeKindBuilder.CANDIDATE;
		var contact = new NodeKindBuilder.BorderContact();
		NodeKindBuilder.initialFlood(lattice, candidates, new long[] {pack(1, 0)}, 96, 96, 0, () -> false, contact);
		var limits = CanonicalLandmassResolver.Limits.PRODUCTION;
		contact.requireCanonicalExtent(lattice, new HydrologyBounds(96, 0, 160_625, 0), limits);
		var refused = assertThrows(LandmassLimitException.class,
			() -> contact.requireCanonicalExtent(lattice, new HydrologyBounds(96, 0, 160_626, 0), limits));
		assertEquals(limits, refused.limits());
	}

	private static LatticeSampler.SampledLattice sample(Heightmap heightmap, PreparationLattice lattice, HydrologyDomainDescriptor descriptor,
		int workers) throws FluvialPreparationRefusedException {
		var scheduler = HydrologyScheduler.production(workers);
		try {
			if (lattice.enclosed()) descriptor = resolved(heightmap, descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ());
			return LatticeSampler.sampleCanonical(heightmap, lattice, descriptor, scheduler, () -> false, ignored -> {}, 100_000,
				(old, next, reclaimable, added) -> {}, null, true);
		} finally {
			scheduler.closeAndAwait();
		}
	}

	private static HydrologyDomainDescriptor resolved(Heightmap heightmap, int x, int z) {
		return new CanonicalLandmassResolver().resolveContaining(IslandDomainResolver.Request.create(SEED,
			new IslandDomainFingerprint("1".repeat(64)), x, z, TerrainSurfaceSampler.heightmap(heightmap))).orElseThrow();
	}

	private static LatticeSampler.SampledLattice samplePrepared(Heightmap heightmap, PreparationLattice lattice, HydrologyDomainDescriptor descriptor,
		int workers, int budget, LandmassOwnership geometry, LatticeSampler.SamplingMetrics metrics) throws FluvialPreparationRefusedException {
		var scheduler = HydrologyScheduler.production(workers);
		try {
			var result = LatticeSampler.sampleCanonicalGrowing(heightmap, lattice, descriptor, scheduler, () -> false, ignored -> {}, budget,
				(old, next, reclaimable, added) -> {}, null, true, geometry, metrics);
			assertTrue(metrics.coverageNanos() > 0);
			return result;
		} finally {
			scheduler.closeAndAwait();
		}
	}

	private static HydrologyDomainDescriptor descriptor(int anchorX, PreparationLattice lattice) {
		var bounds = new HydrologyBounds(lattice.originX(), lattice.originZ(), lattice.maxX(), lattice.maxZ());
		return descriptor(LandmassKind.COARSE, new HydrologyBounds(anchorX, 0, anchorX, 0), bounds, new long[] {pack(anchorX / COARSE, 0)});
	}

	private static HydrologyDomainDescriptor descriptor(LandmassKind kind, HydrologyBounds identity, HydrologyBounds bounds, long[] mask) {
		var fingerprint = new IslandDomainFingerprint("1".repeat(64));
		int version = kind.identityVersion(), spacing = kind.spacing();
		int x = HydrologyDomainDescriptor.unpackX(mask[0]) * spacing, z = HydrologyDomainDescriptor.unpackZ(mask[0]) * spacing;
		var id = HydrologyDomainId.create(SEED, fingerprint, x, z, version);
		return new HydrologyDomainDescriptor(id, SEED, fingerprint, version, x, z, identity, bounds, spacing, 16, 2, mask, new long[0], new long[0], 0L);
	}

	private static Heightmap terrain(Set<Long> visits) {
		return terrain(visits, (x, z) -> connectedFringe(x, z)
			|| x >= 184 && x <= 200 && z >= 24 && z <= 40
			|| Math.abs(x - 512) <= 16 && Math.abs(z) <= 16);
	}

	private static boolean connectedFringe(int x, int z) {
		return x >= -16 && x <= 152 && Math.abs(z) <= 8
			|| x == 80 && z >= 8 && z <= 72
			|| x >= 80 && x <= 96 && z >= 72 && z <= 88;
	}

	private static Heightmap terrain(Set<Long> visits, BiPredicate<Integer, Integer> isLand) {
		Heightmap original = context.generator.getHeightmap();
		return new Heightmap((cell, xf, zf) -> {
			int x = (int) xf, z = (int) zf;
			visits.add(pack(x, z));
			boolean land = isLand.test(x, z);
			cell.height = (land ? 0.5F : 0.125F) + Math.floorMod(x + z, 16) / 1024.0F;
			cell.continentEdge = land ? 1.0F : 0.0F;
			cell.continentX = x < 256 ? 0 : 1;
			cell.continentZ = 0;
		}, (cell, x, z) -> {}, original.continent(), original.climate(), original.levels(), original.controlPoints(),
			1.0F, original.beachNoise(), original.fakeWaterBiomeResolver());
	}

	private static void assertUnownedBorder(LatticeSampler.SampledLattice result) {
		var grid = result.lattice();
		for (int j = 0; j < grid.height(); j++) for (int i = 0; i < grid.width(); i++) {
			if (i != 0 && i != grid.width() - 1 && j != 0 && j != grid.height() - 1) continue;
			int n = j * grid.width() + i;
			assertNotEquals(HydrologyInput.LAND, result.sampled().nodeKind()[n]);
			assertEquals(0, result.sampled().owned()[n]);
		}
	}

	private static void assertCompleteFringe(LatticeSampler.SampledLattice result) {
		// Check the two rectangles and their fixed-grid connection, including the fringe beyond the seed bounds.
		for (int z = -8; z <= 8; z += 8) {
			for (int x = -16; x <= 152; x += 8) assertNode(result, x, z, HydrologyInput.LAND, 1);
		}
		for (int z = 16; z <= 64; z += 8) assertNode(result, 80, z, HydrologyInput.LAND, 1);
		for (int z = 72; z <= 88; z += 8) {
			for (int x = 80; x <= 96; x += 8) assertNode(result, x, z, HydrologyInput.LAND, 1);
		}
		assertEquals(82, result.sampled().landNodes());
	}

	private static void assertNode(LatticeSampler.SampledLattice result, int x, int z, byte kind, int owned) {
		int n = index(result.lattice(), x, z);
		assertEquals(kind, result.sampled().nodeKind()[n]);
		assertEquals(owned, result.sampled().owned()[n]);
	}

	private static int index(PreparationLattice lattice, int x, int z) {
		return (z - lattice.originZ()) / lattice.spacing() * lattice.width() + (x - lattice.originX()) / lattice.spacing();
	}

	private static long pack(int x, int z) { return HydrologyDomainDescriptor.pack(x, z); }
}
