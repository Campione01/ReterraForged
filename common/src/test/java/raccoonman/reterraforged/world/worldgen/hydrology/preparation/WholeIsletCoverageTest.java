package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

class WholeIsletCoverageTest {
	private static final IslandDomainFingerprint FINGERPRINT = new IslandDomainFingerprint("7".repeat(64));

	@Test
	void allAssignedIsletsEnlargeTheSameCoarsePlanFromAnIsletOrCoarseStart() {
		var terrain = terrain((x, z) -> square(x, z, 0) || square(x, z, 512)
			|| x >= 160 && x <= 384 && z == 32 || x == 1024 && z == -16);
		var ownA = resolve(terrain, 0, 0);
		var ownB = resolve(terrain, 512, 0);
		var fromIslet = resolve(terrain, 160, 32);
		assertEquals(ownB.id(), fromIslet.id());
		assertEquals(ownB.id(), resolve(terrain, 1024, -16).id());
		for (boolean reverse : new boolean[] {false, true}) {
			var first = prepared(reverse ? ownB : ownA, terrain);
			var second = prepared(reverse ? ownA : ownB, terrain);
			var a = reverse ? second : first;
			var b = reverse ? first : second;
			assertEquals(new HydrologyBounds(-16, -16, 16, 16), a.seedBounds());
			assertEquals(new HydrologyBounds(160, -16, 1024, 32), b.seedBounds());
			var preparedFromIslet = prepared(fromIslet, terrain);
			assertEquals(b.seedBounds(), preparedFromIslet.seedBounds());
			assertEquals(1, a.geometryArtifacts().size());
			assertEquals(3, b.geometryArtifacts().size());
			assertEquals(b.geometryArtifacts().stream().map(binding -> binding.key()).toList(),
				preparedFromIslet.geometryArtifacts().stream().map(binding -> binding.key()).toList());
			for (int x = 160; x <= 384; x += 16) {
				assertFalse(a.land(x, 32));
				assertTrue(b.land(x, 32), "entire islet belongs to B, including the end closer pointwise to A");
			}
			assertTrue(b.land(1024, -16));
		}
	}

	@Test
	void followsWholeIsletPast768ButRejectsADifferentIsletBeyondReach() {
		var terrain = terrain((x, z) -> square(x, z, 0) || x >= 752 && x <= 1024 && z == 16 || x == 768 && z == -16);
		var d = resolve(terrain, 0, 0);
		var owner = prepared(d, terrain);
		assertEquals(d.id(), resolve(terrain, 1024, 16).id());
		assertEquals(new HydrologyBounds(-16, -16, 1024, 16), owner.seedBounds());
		assertEquals(2, owner.geometryArtifacts().size());
		assertTrue(owner.land(752, 16));
		assertTrue(owner.land(1024, 16));
		assertFalse(owner.land(768, -16));
		assertTrue(owner.sea(768, 0));
		assertFalse(owner.sea(776, 0));
	}

	@Test
	void fineOnlyDoesNotStealCoarseSeaAndFineSeaTieIsDisjointInBothOrders() {
		var terrain = terrain((x, z) -> square(x, z, 0) || (x == 1040 || x == 1072) && z >= -12496 && z <= 12496);
		var coarse = resolve(terrain, 0, 0);
		var left = resolve(terrain, 1040, 0);
		var right = resolve(terrain, 1072, 0);
		assertEquals(LandmassKind.FINE_ONLY, left.canonicalKind().orElseThrow());
		assertEquals(LandmassKind.FINE_ONLY, right.canonicalKind().orElseThrow());
		assertEquals(left.id(), resolve(terrain, 1040, 12496).id());
		for (boolean reverse : new boolean[] {false, true}) {
			var first = prepared(reverse ? right : left, terrain);
			var second = prepared(reverse ? left : right, terrain);
			var c = prepared(coarse, terrain);
			var a = reverse ? second : first;
			var b = reverse ? first : second;
			assertEquals(new HydrologyBounds(1040, -12496, 1040, 12496), a.seedBounds());
			assertTrue(a.land(1040, 8));
			assertFalse(b.land(1040, 8));
			assertFalse(c.land(1040, 8));
			assertTrue(c.sea(768, 0));
			assertFalse(a.sea(768, 0));
			assertFalse(b.sea(768, 0));
			assertTrue(a.sea(784, 0));
			assertFalse(c.sea(784, 0));
			assertTrue(a.sea(1056, 0));
			assertFalse(b.sea(1056, 0));
			assertFalse(a.sea(1057, 0));
			assertTrue(b.sea(1057, 0));
			assertTrue(b.sea(1840, 0));
			assertFalse(b.sea(1841, 0));
		}
	}

	@Test
	void preflightSeesTheUnionBeforeTileSamplingAndFailurePublishesNothing() {
		var terrain = terrain((x, z) -> square(x, z, 0));
		var d = resolve(terrain, 0, 0);
		var cache = new CanonicalLandmassResolver.SharedCache(d.seed(), d.presetFingerprint());
		new LandmassOwnership(d, terrain, () -> false, null, cache).prepare();
		var samples = new AtomicInteger();
		var rejected = new AtomicBoolean();
		var owner = new LandmassOwnership(d, (x, z, s) -> { samples.incrementAndGet(); terrain.sample(x, z, s); }, () -> false, null, cache);
		long baseline = owner.estimatedRetainedBytes();
		assertThrows(IllegalStateException.class, () -> owner.prepare(required -> {
			if (required > baseline) {
				rejected.set(true);
				throw new IllegalStateException("synthetic heap refusal");
			}
		}));
		assertTrue(rejected.get());
		assertEquals(0, samples.get());
		assertThrows(IllegalStateException.class, owner::seedBounds);
		owner.prepare();
		assertEquals(new HydrologyBounds(-16, -16, 16, 16), owner.seedBounds());
	}

	@Test
	void anIndividuallyClosedIsletCanProveCombinedOwnerTooLarge() {
		var terrain = terrain((x, z) -> square(x, z, 0) || x >= 752 && x <= 161264 && z == 16);
		var d = resolve(terrain, 0, 0);
		var owner = new LandmassOwnership(d, terrain, () -> false);
		assertThrows(LandmassLimitException.class, owner::prepare);
	}

	private static boolean square(int x, int z, int centerX) { return Math.abs(x - centerX) <= 16 && Math.abs(z) <= 16; }
	private static HydrologyDomainDescriptor resolve(TerrainSurfaceSampler terrain, int x, int z) {
		return new CanonicalLandmassResolver().resolveContaining(IslandDomainResolver.Request.create(42, FINGERPRINT, x, z, terrain)).orElseThrow();
	}
	private static LandmassOwnership prepared(HydrologyDomainDescriptor d, TerrainSurfaceSampler terrain) {
		var owner = new LandmassOwnership(d, terrain, () -> false);
		owner.prepare();
		return owner;
	}
	private static TerrainSurfaceSampler terrain(Land shape) {
		return (x, z, sample) -> {
			boolean land = shape.test(x, z);
			sample.set(land ? 1f : 0f, land ? .75f : .25f, .25f, .5f, 0, 0);
		};
	}
	@FunctionalInterface private interface Land { boolean test(int x, int z); }
}
