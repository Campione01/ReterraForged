package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class NativeAdaptiveProofReuseTest {
	private static final Profile PROFILE = new Profile(256, 64, 8);

	@Test
	void repeatedLeafObjectPreservesProofEvictionOrderAndEpochClear() throws ReflectiveOperationException {
		var type = Class.forName(NativeAdaptiveDrainage.class.getName() + "$ProofCache");
		var constructor = type.getDeclaredConstructor(long.class);
		var put = type.getDeclaredMethod("put", Bounds.class, NativeAdaptivePasses.Value.class);
		var get = type.getDeclaredMethod("get", Bounds.class);
		var clear = type.getDeclaredMethod("clear");
		constructor.setAccessible(true);
		put.setAccessible(true);
		get.setAccessible(true);
		clear.setAccessible(true);
		var a = new Bounds(0, 0, 1, 1);
		var b = new Bounds(1, 0, 2, 1);
		var c = new Bounds(2, 0, 3, 1);
		var proof = new NativeAdaptivePasses.Proof(0, 0, new Sample(-0f, 1), null, false, true, 0);
		var cache = constructor.newInstance(2 * proof.estimatedBytes());
		put.invoke(cache, a, proof);
		put.invoke(cache, b, proof);
		var equalA = new Bounds(0, 0, 1, 1);
		assertSame(proof, get.invoke(cache, equalA));
		assertNull(get.invoke(cache, c));
		assertSame(proof, get.invoke(cache, equalA));
		put.invoke(cache, c, proof);
		assertNull(get.invoke(cache, b));
		assertSame(proof, get.invoke(cache, a));
		clear.invoke(cache);
		assertNull(get.invoke(cache, a));

		// The immediately preceding two supports occur in reversed order at the next contact.
		cache = constructor.newInstance(3 * proof.estimatedBytes());
		put.invoke(cache, a, proof);
		put.invoke(cache, b, proof);
		put.invoke(cache, c, proof);
		assertSame(proof, get.invoke(cache, b));
		var d = new Bounds(3, 0, 4, 1);
		var heavy = new NativeAdaptivePasses.Proof(3, 0, proof.sample(), new float[56], false, true, 0);
		put.invoke(cache, d, heavy);
		assertNull(get.invoke(cache, a));
		assertNull(get.invoke(cache, c));
		assertSame(proof, get.invoke(cache, b));
		assertSame(heavy, get.invoke(cache, d));

		// Equal record hashes along a grid diagonal must not alias after table growth and eviction.
		cache = constructor.newInstance(24 * proof.estimatedBytes());
		for (int i = 0; i < 32; i++) {
			int x = i * 8, z = -31 * x;
			put.invoke(cache, new Bounds(x, z, x + 8, z + 8),
				new NativeAdaptivePasses.Proof(x, z, proof.sample(), null, false, true, 0));
		}
		for (int i = 0; i < 32; i++) {
			int x = i * 8, z = -31 * x;
			var value = (NativeAdaptivePasses.Proof) get.invoke(cache, new Bounds(x, z, x + 8, z + 8));
			if (i < 8) assertNull(value);
			else assertEquals(x, value.x());
		}
	}

	@Test
	void rawIndexBindsTheEntireRadialWitnessToItsRootAndKeepsTheOriginalCapacity() {
		var box = new Bounds(-8, 0, 0, 8);
		var coverage = new NativeAdaptiveCoverage(box, SolveControl.NONE, (x, z) -> Kind.OWNED);
		var passes = new NativeAdaptivePasses(8, coverage, SolveControl.NONE);
		var radial = passes.prove(box, box.area(), (x, z) -> new Sample(2f * Math.max(Math.abs(x + 4), Math.abs(z - 3)), 1), null);
		var index = new NativeAdaptiveProofIndex(box, PROFILE, 4096, false);
		long capacity = index.capacity();
		index.putRaw(box, radial);
		int grade = index.grade(box, -4, 3);
		assertTrue(grade >= 2 && NativeAdaptivePasses.rayRise(grade) <= 2);
		assertEquals(0, index.grade(box, -5, 3));
		assertEquals(0, index.get(box, -4, 3));
		var insidePit = passes.prove(box, box.area(), (x, z) -> new Sample(x == -2 && z == 3 ? 0.25f
			: 2f * Math.max(Math.abs(x + 4), Math.abs(z - 3)), 1), null);
		assertEquals(1, insidePit.grade());
		var outOfRange = passes.prove(box, box.area(), (x, z) -> new Sample(4097f + x + 8 + z, 1), null);
		assertEquals(0, outOfRange.grade());
		assertEquals(capacity, index.capacity());
	}

	@Test
	void anEpochChargesRepeatEvaluationsAndAdmitsItsExactLimit() {
		var limits = new NativeAdaptiveDrainage.Limits(PROFILE, 2, 64, 130L);
		long used = limits.chargeEpoch(0, 64);
		used = limits.chargeEpoch(used, 64);
		assertEquals(130L, limits.chargeEpoch(used, 2));
		assertEquals(Reason.NODE_LIMIT, assertThrows(Refusal.class, () -> limits.chargeEpoch(130L, 1)).reason());
	}

	@Test
	void anUnraisedPerimeterCanStillChangeSignedZeroDuringTheExactFlood() {
		var box = new Bounds(-8, 0, 0, 8);
		var coverage = new NativeAdaptiveCoverage(box, SolveControl.NONE, (x, z) -> Kind.OWNED);
		var passes = new NativeAdaptivePasses(8, coverage, SolveControl.NONE);
		var proof = passes.prove(box, box.area(), (x, z) -> {
			boolean ring = Math.max(Math.abs(x + 4), Math.abs(z - 4)) == 1;
			float height = ring ? 1f : x == -8 && z == 0 ? +0f : -0f;
			return new Sample(height, 1.0);
		}, null);
		assertFalse(proof.raisedBoundary());
		assertEquals(Float.floatToRawIntBits(+0f), Float.floatToRawIntBits(proof.at(box, -7, 0)));
		assertFalse(proof.rawBoundary());
	}

	@Test
	void aCertifiedBoundaryReadsOnlyMissingEdgeColumnsInOriginalOrder() {
		var box = new Bounds(-16, -8, -8, 0);
		var coverage = new NativeAdaptiveCoverage(box, SolveControl.NONE, (x, z) -> Kind.OWNED);
		var passes = new NativeAdaptivePasses(8, coverage, SolveControl.NONE);
		for (int rootX : new int[]{-16, -13}) {
			int rootZ = -5;
			NativeAdaptivePasses.Height terrain = (x, z) -> x == rootX && z == rootZ ? -0f : Math.abs(x - rootX) + Math.abs(z - rootZ);
			var original = passes.prove(box, box.area(), (x, z) -> new Sample(terrain.at(x, z), 1.0 / (1 + x - box.x0())), null);
			var site = new Site(rootX, rootZ, original.sample(), Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
			assertTrue(original.rawBoundary());
			int[] previous = {-1}, reads = {0};
			var restored = passes.restoreRawBoundary(box, site, (x, z) -> {
				assertTrue(x == box.x0() || x == box.x1() - 1 || z == box.z0() || z == box.z1() - 1);
				assertTrue(x != rootX || z != rootZ);
				int offset = (z - box.z0()) * 8 + x - box.x0();
				assertTrue(offset > previous[0]);
				previous[0] = offset;
				reads[0]++;
				return terrain.at(x, z);
			});
			assertEquals(rootX == box.x0() ? 27 : 28, reads[0]);
			assertEquals(reads[0], NativeAdaptivePasses.rawBoundaryReads(box, site));
			assertEquals(original.sample(), restored.sample());
			for (int z = box.z0(); z < box.z1(); z++) {
				for (int x = box.x0(); x < box.x1(); x++) {
					if (x != box.x0() && x != box.x1() - 1 && z != box.z0() && z != box.z1() - 1) continue;
					assertEquals(Float.floatToRawIntBits(original.at(box, x, z)), Float.floatToRawIntBits(restored.at(box, x, z)));
				}
			}
		}
	}

	@Test
	void indexRequiresTheExactSupportAndRootAndEndsAtTheAttemptBoundary() {
		var frame = new Bounds(-513, -513, 519, 519);
		var index = new NativeAdaptiveProofIndex(frame, PROFILE, 16L << 20, true);
		var coarse = new Bounds(-256, -256, 0, 0);
		var middle = new Bounds(-64, -64, 0, 0);
		var fine = new Bounds(-8, -8, 0, 0);
		index.put(coarse, -1, -1, -0f); // Local root 65,535 needs a distinct token from an absent certificate.
		index.put(middle, -1, -1, 201.25f);
		index.put(fine, -1, -1, -3.125f);
		assertEquals(Float.floatToRawIntBits(-0f), Float.floatToRawIntBits(index.get(coarse, -1, -1)));
		assertEquals(201.25f, index.get(middle, -1, -1));
		assertEquals(-3.125f, index.get(fine, -1, -1));
		assertTrue(Float.isNaN(index.get(fine, -2, -1)));
		assertTrue(Float.isNaN(index.get(new Bounds(-9, -8, -1, 0), -2, -1)));
		assertTrue(Float.isNaN(index.get(new Bounds(-8, -8, -1, 0), -2, -1)));
		assertTrue(Float.isNaN(new NativeAdaptiveProofIndex(frame, PROFILE, 16L << 20, true).get(fine, -1, -1)));
		index.clear();
		assertTrue(Float.isNaN(index.get(coarse, -1, -1)));
		var bounded = new NativeAdaptiveProofIndex(frame, PROFILE, 64, false);
		bounded.put(fine, -1, -1, 0f);
		assertEquals(0, bounded.capacity());
		assertTrue(Float.isNaN(bounded.get(fine, -1, -1)));
	}

	@Test
	void aWorkingRepresentativeReusesOnlyABitIdenticalRunoffAggregateInItsOwnEpoch() {
		var bounds = new Bounds(-8, -8, 0, 0);
		double aggregated = 1.0 + Math.ulp(1.0);
		var root = new Site(-7, -6, new Sample(12f, aggregated), Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
		var leaf = new Leaf(bounds, 8, new Coverage(64, 0, 0, 0), root);
		var epoch = new NativeAdaptiveProofIndex(bounds, PROFILE, 4096, true);
		epoch.rememberSample(leaf, new Sample(5f, 1.0));
		assertNull(epoch.workingSample(leaf));
		epoch.rememberSample(leaf, new Sample(-0f, aggregated));
		Sample retained = epoch.workingSample(leaf);
		assertEquals(Float.floatToRawIntBits(-0f), Float.floatToRawIntBits(retained.elevation()));
		assertEquals(Double.doubleToRawLongBits(aggregated), Double.doubleToRawLongBits(retained.runoff()));
		assertNull(new NativeAdaptiveProofIndex(bounds, PROFILE, 4096, true).workingSample(leaf));
	}
}
