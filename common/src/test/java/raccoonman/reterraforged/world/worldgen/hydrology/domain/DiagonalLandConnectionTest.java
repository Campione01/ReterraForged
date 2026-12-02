package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;

class DiagonalLandConnectionTest {
	private static final int COARSE = CanonicalLandmassResolver.COARSE_SPACING;
	private static final int FINE = CanonicalLandmassResolver.CONNECTION_SPACING;
	private static final IslandDomainFingerprint FINGERPRINT = new IslandDomainFingerprint("1".repeat(64));

	@ParameterizedTest
	@CsvSource({"0,0,1,1", "-1,-1,1,1", "0,-1,-1,-1", "-1,0,1,-1"})
	void diagonalCoarseNeighborsJoinOnlyThroughTheFineStaircase(int gridX, int gridZ, int dx, int dz) {
		var start = new Point(gridX * COARSE, gridZ * COARSE);
		var end = start.move(dx * COARSE, dz * COARSE);
		List<Point> path = staircase(start, dx, dz);
		Set<Point> land = Set.copyOf(path);
		assertEquals(end, path.getLast());
		assertTrue(path.size() >= 20);
		assertFalse(land.contains(start.move(dx * COARSE, 0)));
		assertFalse(land.contains(start.move(0, dz * COARSE)));
		assertFalse(land.contains(start.move(5 * dx * FINE, 5 * dz * FINE)), "the diagonal ray is not a land path");
		for (int i = 1; i < path.size(); i++) {
			Point a = path.get(i - 1), b = path.get(i);
			assertEquals(FINE, Math.abs(a.x() - b.x()) + Math.abs(a.z() - b.z()));
		}

		var terrain = terrain(land);
		var forward = scope(terrain, start);
		var backward = scope(terrain, end);
		var expected = resolve(forward, start);
		var fromOtherCoarse = resolve(backward, end);
		Point middle = path.get(path.size() / 2);
		assertSameDescriptor(expected, resolve(scope(terrain, middle), middle));
		assertSameDescriptor(expected, fromOtherCoarse);
		long[] expectedMask = {start.coarseKey(), end.coarseKey()};
		Arrays.sort(expectedMask);
		assertArrayEquals(expectedMask, expected.coarseLandMask());
		Point first = dx > 0 ? start : end;
		assertEquals(first.x(), expected.canonicalAnchorX());
		assertEquals(first.z(), expected.canonicalAnchorZ());
		assertEquals(LandmassKind.COARSE, expected.canonicalKind().orElseThrow());
		assertEquals(LandmassKind.COARSE.identityVersion(), expected.algorithmVersion());
		for (Point onLand : path) assertSameDescriptor(expected, resolve(forward, onLand));
		for (Point onLand : path.reversed()) assertSameDescriptor(expected, resolve(backward, onLand));
	}

	@Test
	void theStraightDiagonalOfFineLandDoesNotCountAsFourConnected() {
		var start = new Point(0, 0);
		var end = new Point(COARSE, COARSE);
		Set<Point> land = new HashSet<>();
		for (int offset = 0; offset <= COARSE; offset += FINE) land.add(start.move(offset, offset));
		assertFalse(land.contains(start.move(FINE, 0)));
		assertFalse(land.contains(start.move(0, FINE)));
		assertSeparate(terrain(land), start, end);
	}

	@Test
	void aWaterGapBetweenDiagonalCoarseNeighborsIsNotBridged() {
		var start = new Point(-COARSE, -COARSE);
		List<Point> staircase = staircase(start, 1, 1);
		var end = staircase.getLast();
		var land = new HashSet<>(staircase);
		land.removeAll(staircase.subList(12, 21));
		assertSeparate(terrain(land), start, end);
	}

	private static void assertSeparate(TerrainSurfaceSampler terrain, Point a, Point b) {
		var forward = scope(terrain, a);
		var backward = scope(terrain, b);
		var first = resolve(forward, a);
		var second = resolve(backward, b);
		assertNotEquals(first.id(), second.id());
		assertArrayEquals(new long[] {a.coarseKey()}, first.coarseLandMask());
		assertArrayEquals(new long[] {b.coarseKey()}, second.coarseLandMask());
		assertSameDescriptor(first, resolve(backward, a));
		assertSameDescriptor(second, resolve(forward, b));
	}

	private static List<Point> staircase(Point start, int dx, int dz) {
		List<Point> path = new ArrayList<>();
		path.add(start);
		for (int steps = 0; steps < COARSE / FINE;) {
			int run = steps == 4 ? 2 : 1;
			for (int i = 0; i < run; i++) path.add(path.getLast().move(dx * FINE, 0));
			for (int i = 0; i < run; i++) path.add(path.getLast().move(0, dz * FINE));
			steps += run;
		}
		return path;
	}

	private static TerrainSurfaceSampler terrain(Set<Point> land) {
		return (x, z, out) -> {
			boolean dry = land.contains(new Point(x, z));
			out.set(dry ? 1.0F : 0.0F, dry ? 0.75F : 0.25F, 0.25F, 0.5F,
				Math.floorDiv(x, COARSE), Math.floorDiv(z, COARSE));
		};
	}

	private static CanonicalLandmassResolver.Scope scope(TerrainSurfaceSampler terrain, Point first) {
		return new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(42, FINGERPRINT, first.x(), first.z(), terrain));
	}

	private static HydrologyDomainDescriptor resolve(CanonicalLandmassResolver.Scope scope, Point point) {
		return scope.resolveContaining(point.x(), point.z()).orElseThrow();
	}

	private static void assertSameDescriptor(HydrologyDomainDescriptor expected, HydrologyDomainDescriptor actual) {
		assertEquals(expected.id(), actual.id());
		assertEquals(expected.contentHash(), actual.contentHash());
		assertEquals(expected.landBounds(), actual.landBounds());
		assertEquals(expected.samplingBounds(), actual.samplingBounds());
		assertArrayEquals(expected.coarseLandMask(), actual.coarseLandMask());
	}

	private record Point(int x, int z) {
		Point move(int dx, int dz) { return new Point(this.x + dx, this.z + dz); }
		long coarseKey() { return HydrologyDomainDescriptor.pack(this.x / COARSE, this.z / COARSE); }
	}
}
