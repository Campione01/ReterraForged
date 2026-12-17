package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineLandComponents.ClosedIslet;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineLandComponents.ConnectedToCoarse;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineLandComponents.Disposition;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineLandComponents.LimitReached;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineLandComponents.NotLand;

class FineLandComponentsTest {
	@Test
	void bothSidesOfTheRetiredAreaThresholdCloseFromSeveralStarts() {
		for (int count : new int[] {1562, 1563}) {
			int first = -8000, last = first + (count - 1) * 16;
			var terrain = terrain((x, z) -> x == 16 && z >= first && z <= last || x == 1024 && z == 0);
			var a = closed(components(terrain).discover(16, first));
			var b = closed(components(terrain).discover(16, last));
			var c = closed(components(terrain).discover(16, 0));
			assertEquals(count, a.nodeCount());
			assertEquals(count == 1562 ? 399_872 : 400_128, a.areaBlocksSquared());
			assertEquals(Disposition.FINE_ONLY, a.disposition());
			assertTrue(a.nearestMatch().isEmpty());
			assertEquals(new HydrologyBounds(16, first, 16, last), a.bounds());
			assertEquals(16, a.canonicalAnchorX());
			assertEquals(first, a.canonicalAnchorZ());
			assertEquals(pack(1, first / 16), a.nodes()[0]);
			assertEquals(pack(1, last / 16), a.nodes()[count - 1]);
			assertArrayEquals(a.nodes(), b.nodes());
			assertArrayEquals(a.nodes(), c.nodes());
			assertEquals(a.canonicalAnchorZ(), b.canonicalAnchorZ());
			assertEquals(a.canonicalAnchorZ(), c.canonicalAnchorZ());
			assertEquals(a.disposition(), b.disposition());
			assertEquals(a.disposition(), c.disposition());
		}
	}

	@Test
	void extentAfterThresholdStillReturnsOnlyAnIncompleteLimit() {
		var strip = terrain((x, z) -> x == 16 && z >= -32000 && z <= 0);
		var limits = new CanonicalLandmassResolver.Limits(100_000, 25_600);
		assertEquals(LimitReached.EXTENT, new FineLandComponents(strip, () -> false, limits).discover(16, -32000));
		assertEquals(LimitReached.EXTENT, new FineLandComponents(strip, () -> false, limits).discover(16, 0));
	}

	@Test
	void wholeIsletIsIndependentAcrossTheNearestCoarseSiteBoundary() {
		var terrain = terrain((x, z) -> z == 0 && (x == 0 || x == 512) || z == 16 && x >= 160 && x <= 384);
		var a = closed(components(terrain).discover(160, 16));
		var b = closed(components(terrain).discover(384, 16));
		assertArrayEquals(a.nodes(), b.nodes());
		assertEquals(15, a.nodeCount());
		assertEquals(Disposition.FINE_ONLY, a.disposition());
		assertTrue(a.nearestMatch().isEmpty());
		assertEquals(a.nearestMatch(), b.nearestMatch());
	}

	@Test
	void tiedCoarseSitesLeaveAClosedIsletIndependent() {
		var terrain = terrain((x, z) -> x == 16 && z == 0 || x == 0 && Math.abs(z) == 256);
		var islet = closed(components(terrain).discover(16, 0));
		assertEquals(Disposition.FINE_ONLY, islet.disposition());
		assertArrayEquals(new long[] {pack(1, 0)}, islet.nodes());
		assertTrue(islet.nearestMatch().isEmpty());
	}

	@Test
	void closedIsletsOnBothSidesOfTheRetired768AttachmentRadiusAreIndependent() {
		// An axis-aligned 768-block endpoint is itself a coarse-grid sample, not an islet.
		var nearTerrain = terrain((x, z) -> x == 0 && z == 0 || x == 752 && z == 16);
		var farTerrain = terrain((x, z) -> x == 0 && z == 0 || x == 768 && z == 16);
		var near = closed(components(nearTerrain).discover(752, 16));
		var far = closed(components(farTerrain).discover(768, 16));
		assertTrue(near.nearestMatch().isEmpty());
		assertEquals(Disposition.FINE_ONLY, near.disposition());
		assertArrayEquals(new long[] {pack(47, 1)}, near.nodes());
		assertTrue(far.nearestMatch().isEmpty());
		assertEquals(Disposition.FINE_ONLY, far.disposition());
		assertArrayEquals(new long[] {pack(48, 1)}, far.nodes());
	}

	@Test
	void eitherCoarseHitProvesConnectionWithoutPickingAnOwner() {
		var terrain = terrain((x, z) -> z == 0 && x >= 0 && x <= 512);
		assertEquals(ConnectedToCoarse.INSTANCE, components(terrain).discover(16, 0));
		assertEquals(ConnectedToCoarse.INSTANCE, components(terrain).discover(496, 0));
		assertEquals(NotLand.INSTANCE, components(terrain).discover(16, 16));
		assertThrows(IllegalArgumentException.class, () -> components(terrain).discover(16, -1));
	}

	@Test
	void previousCoarseHitDoesNotBypassFixedDiscoveryLimit() {
		var terrain = terrain((x, z) -> z == 0 && x >= 0 && x <= 256);
		var limits = new CanonicalLandmassResolver.Limits(6, 256);
		var warmed = new FineLandComponents(terrain, () -> false, limits);
		assertEquals(ConnectedToCoarse.INSTANCE, warmed.discover(16, 0));
		var cold = new FineLandComponents(terrain, () -> false, limits);
		assertEquals(LimitReached.CLASSIFIED_NODES, cold.discover(32, 0));
		assertEquals(LimitReached.CLASSIFIED_NODES, warmed.discover(32, 0));
	}

	@Test
	void diagonalLandDoesNotConnectToTheCoarseGrid() {
		var terrain = terrain((x, z) -> x == 0 && z == 0 || x == 16 && z == 16);
		var islet = closed(components(terrain).discover(16, 16));
		assertEquals(1, islet.nodeCount());
		assertEquals(Disposition.FINE_ONLY, islet.disposition());
		assertTrue(islet.nearestMatch().isEmpty());
	}

	@Test
	void closedMemoSharesOneResultWithDefensiveNodeAccessAndSkipsOversizeAdmission() {
		var terrain = terrain((x, z) -> x == 16 && z >= -16 && z <= 16);
		var limits = CanonicalLandmassResolver.Limits.PRODUCTION;
		var fitting = new FineLandComponents(terrain, () -> false, limits, 6);
		var a = closed(fitting.discover(16, 16));
		a.nodes()[0] = 0;
		assertSame(a, fitting.discover(16, -16));
		assertEquals(pack(1, -1), a.nodes()[0]);
		var undersized = new FineLandComponents(terrain, () -> false, limits, 5);
		var first = closed(undersized.discover(16, 16));
		var second = closed(undersized.discover(16, -16));
		assertNotSame(first, second);
		assertArrayEquals(first.nodes(), second.nodes());
	}

	@Test
	void cancellationAndNodeLimitNeverReturnAPartialClassification() {
		var strip = terrain((x, z) -> x == 16 && z >= -64 && z <= 64);
		var limited = new FineLandComponents(strip, () -> false, new CanonicalLandmassResolver.Limits(4, 256));
		assertEquals(LimitReached.CLASSIFIED_NODES, limited.discover(16, -64));
		assertEquals(LimitReached.CLASSIFIED_NODES, limited.discover(16, 64));

		var calls = new AtomicInteger();
		var cancelling = new AtomicBoolean(true);
		var components = new FineLandComponents((x, z, result) -> {
			calls.incrementAndGet();
			strip.sample(x, z, result);
		}, () -> cancelling.get() && calls.get() >= 3);
		assertThrows(CancellationException.class, () -> components.discover(16, -64));
		cancelling.set(false);
		var complete = closed(components.discover(16, -64));
		assertEquals(9, complete.nodeCount());
		assertSame(complete, components.discover(16, 64));
		cancelling.set(true);
		assertThrows(CancellationException.class, () -> components.discover(16, 64));
	}

	/** Review B investigation: the bounded owner test classification uses for other regions gives the component's answer. */
	@Test
	void theBoundedOwnerTestGivesTheCompleteComponentsAnswer() {
		for (int count : new int[] {1562, 1563}) {
			int first = -8000, last = first + (count - 1) * 16;
			var terrain = terrain((x, z) -> x == 16 && z >= first && z <= last || x == 1024 && z == 0);
			assertTrue(components(terrain).hasOwner(16, first), count + " detached nodes");
			assertTrue(components(terrain).hasOwner(16, last), count + " detached nodes, other end");
		}
		var detached = terrain((x, z) -> x == 16 && z == 16 || x == 256 && z == 0);
		assertTrue(components(detached).hasOwner(16, 16), "even a single detached LAND sample has an owner");
		var connected = terrain((x, z) -> z == 0 && x >= 0 && x <= 64);
		assertTrue(components(connected).hasOwner(32, 0), "land reaching a coarse-grid node is owned by its region");
		assertFalse(components(connected).hasOwner(32, 16), "sea");
	}

	private static FineLandComponents components(TerrainSurfaceSampler sampler) { return new FineLandComponents(sampler, () -> false); }
	private static ClosedIslet closed(FineLandComponents.Outcome outcome) { return assertInstanceOf(ClosedIslet.class, outcome); }
	private static long pack(int x, int z) { return HydrologyDomainDescriptor.pack(x, z); }
	private static TerrainSurfaceSampler terrain(Land land) {
		return (x, z, sample) -> {
			boolean dry = land.test(x, z);
			sample.set(dry ? 1f : 0f, dry ? .75f : .25f, .25f, .5f, 0, 0);
		};
	}
	@FunctionalInterface private interface Land { boolean test(int x, int z); }
}
