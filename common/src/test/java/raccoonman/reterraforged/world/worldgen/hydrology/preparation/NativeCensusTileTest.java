package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class NativeCensusTileTest {
	@Test
	void dryRunsIncludeTheOffTileAnchorAndAllCardinalLegs() {
		var owners = new Object[9];
		var primary = new Object();
		Arrays.fill(owners, primary);
		assertSame(primary, NativeCensusTile.sameOwner(8, -24, 27, -5, 0, -32, 3, owners));
		owners[0] = new Object();
		assertNull(NativeCensusTile.sameOwner(8, -24, 27, -5, 0, -32, 3, owners));
		int[] box = new int[4];
		assertFalse(NativeCensusTile.dryPaths((x0, z0, x1, z1) -> {
			box[0] = x0; box[1] = z0; box[2] = x1; box[3] = z1;
			return !(x0 <= 4 && z0 <= -27 && 4 < x1 && -27 < z1);
		}, 8, -24, 27, -5));
		assertArrayEquals(new int[] {0, -32, 33, 1}, box);
	}

	@Test
	void cardinalLayersHonorTheSignedDonorTieAndExact64Limit() {
		var line = new NativeCensusTile.Field() {
			public boolean land(int x, int z) { return z == 0 || x == 0 && z == 1; }
			public byte donor(int x, int z) {
				if (z == 0 && x == -64) return 2;
				if (z == 0 && x == 64) return 1;
				return 0;
			}
		};
		var search = new NativeCensusTile.Attachment();
		search.build(new Bounds(-128, -128, 129, 129), -2, -2, 4, 4, line);
		assertEquals(2, search.result(0, 0));
		assertEquals(1, search.result(1, 0));
		assertEquals(0, search.result(0, 1), "the nearest donor needs 65 cardinal steps");
	}

	@Test
	void anUnobservedHaloCanContainABetterDonor() {
		var field = new NativeCensusTile.Field() {
			public boolean land(int x, int z) { return true; }
			public byte donor(int x, int z) { return x == 16 && z == 0 ? (byte) 1 : 0; }
		};
		var search = new NativeCensusTile.Attachment();
		search.build(new Bounds(-15, -100, 100, 100), 0, -2, 4, 4, field);
		assertEquals(0, search.result(0, 0), "a tied donor at (-16,0) would win");
		assertEquals(1, search.result(1, 0), "all points reachable in 15 steps are observed");
	}

	@Test
	void fragmentedRowsMergeAcrossTilesInSignedOrderAtEveryWorkerCount() {
		var bounds = new Bounds(-55, -19, 89, 27);
		NativeAdaptiveCoverage.ColumnKind scalar = (x, z) -> {
			if (x < -16 || x >= 72) return Kind.SEA;
			if ((z & 7) == 0 && x > 30 && x < 49) return Kind.GUARD;
			return x < z ? Kind.OWNED : Kind.FOREIGN;
		};
		var oracle = new NativeAdaptiveCoverage(bounds, SolveControl.NONE, scalar);
		for (int workers : new int[] {1, 4}) {
			var metrics = new NativeCensusMetrics();
			int[] expected = {bounds.x0(), bounds.z0()};
			try (var parallel = new RowParallel(workers, null, SolveControl.NONE)) {
				var encoded = new NativeAdaptiveCoverage(bounds, SolveControl.NONE, 13, parallel, metrics,
					(from, to) -> new NativeAdaptiveCoverage.EncodedBand() {
						public void encode(int z, NativeAdaptiveCoverage.RowRuns row) {
							for (int x = bounds.x0(); x < bounds.x1(); x++) row.add(x + 1 - bounds.x0(), scalar.at(x, z));
						}
						public void accept(int z, int x0, int x1, Kind kind) {
							assertEquals(expected[1], z);
							assertEquals(expected[0], x0);
							assertEquals(scalar.at(x0, z), kind);
							expected[0] = x1;
							if (x1 == bounds.x1()) { expected[0] = bounds.x0(); expected[1]++; }
						}
						public void finish() {}
					});
				assertEquals(oracle.fingerprint(), encoded.fingerprint());
				assertEquals(oracle.coverage(bounds), encoded.coverage(bounds));
				assertEquals(bounds.z1() - bounds.z0(), metrics.encodedRows);
				assertEquals(oracle.runAt(bounds.x1() - 1, bounds.z1() - 1) + 1, metrics.rowRuns);
			}
		}
	}

	@Test
	void unattachedRunsKeepTheirIdentityAndProjectToOwnedForDrainage() {
		var bounds = new Bounds(-8, -3, 8, -2);
		try (var parallel = new RowParallel(1, null, SolveControl.NONE)) {
			var marked = new NativeAdaptiveCoverage(bounds, SolveControl.NONE, 1, parallel, new NativeCensusMetrics(),
				(from, to) -> new NativeAdaptiveCoverage.EncodedBand() {
					public void encode(int z, NativeAdaptiveCoverage.RowRuns row) {
						row.add(2, Kind.SEA);
						row.addUnattached(3);
						row.addUnattached(5);
						row.add(7, Kind.OWNED);
						row.addUnattached(9);
						row.add(11, Kind.FOREIGN);
						row.add(13, Kind.GUARD);
						row.add(16, Kind.SEA);
					}
					public void accept(int z, int x0, int x1, Kind kind) {
						if (x0 >= -6 && x0 < 1) assertEquals(Kind.OWNED, kind);
					}
					public void finish() {}
				});
			assertArrayEquals(new int[] {9, Integer.MIN_VALUE | 20, 28, Integer.MIN_VALUE | 36, 46, 55, 65},
				marked.encodedRow(-8, 8, -3));
			assertArrayEquals(new int[] {Integer.MIN_VALUE | 8, 16, Integer.MIN_VALUE | 24, 34, 43, 45},
				marked.encodedRow(-5, 6, -3));
			var exported = marked.withUnattachedRuns(BlockFacts.EMPTY);
			for (int x = -8; x < 8; x++) {
				assertEquals((x >= -6 && x < -3) || (x >= -1 && x < 1), marked.unattachedAt(x, -3));
				assertEquals(marked.unattachedAt(x, -3), exported.unattachedAt(x, -3));
			}
			assertEquals(new Coverage(7, 5, 2, 2), marked.coverage(bounds));
			assertEquals(new Coverage(6, 1, 2, 2), marked.coverage(new Bounds(-5, -3, 6, -2)));
			assertTrue(marked.touchesOwned(-7, -3));
			assertFalse(marked.touchesOwned(4, -3));
			int[] sea = new int[3];
			marked.fillSeaRow(-7, -4, -3, sea, 0);
			assertArrayEquals(new int[] {0, -1, -1}, sea);

			var legacy = new NativeAdaptiveCoverage(bounds, SolveControl.NONE, marked::kindAt);
			assertSame(BlockFacts.EMPTY, legacy.withUnattachedRuns(BlockFacts.EMPTY));
			assertEquals("16986b1ea631664714913b89cabbc1baee0bf578ab18db8a2af8d79e6ef89d29", legacy.fingerprint());
			assertNotEquals(legacy.fingerprint(), marked.fingerprint());
		}
	}
}
