package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.IntConsumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptiveTerrain.Census;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class NativeCensusProofTest {
	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	@Test
	void proofIsTheDefaultAndExplicitModesStayDistinct() {
		assertEquals(CensusMode.PROOF, CensusMode.ACTIVE);
		assertEquals(CensusMode.PROOF, CensusMode.parse("proof"));
		assertEquals(CensusMode.CONTOUR, CensusMode.parse("proof-contour"));
		for (String value : new String[] {null, "", "off", "true", "PROOF", " proof", "proof-contour ", "contour"}) {
			assertEquals(CensusMode.OFF, CensusMode.parse(value), value);
		}
	}

	@Test
	void promotionDuringProofKeepsTheAdmittedWorkspaces() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var batches = new PromotedBatches();
		var world = CanonicalWorldFixture.context(preset, 42, (x, z) -> {
			batches.onTerrainRead();
			return Math.abs(x) <= 32 && Math.abs(z) <= 32;
		}, new AtomicInteger());
		try {
			var map = world.generator.getHeightmap();
			var scope = new CanonicalLandmassResolver().scope(new IslandDomainResolver.Request(
				42, IslandDomainFingerprint.from(preset), 0, 0, TerrainSurfaceSampler.heightmap(map),
				() -> false, ignored -> {}));
			var owner = assertInstanceOf(CanonicalLandmassResolver.Owned.class, scope.resolveDetailed(0, 0));
			// More tiles than one batch, including a clipped final column.
			var bounds = new Bounds(-64, -64, 65, 64);
			try (var terrain = new NativeAdaptiveTerrain(map, owner.descriptor(), scope, SolveControl.NONE,
					2, batches, null, CensusMode.PROOF)) {
				var census = terrain.census(bounds);
				census.sampleBand(bounds.z0(), bounds.z1(), true);
				assertEquals(16, batches.allowance);
				assertEquals(2, batches.peakReads);
				assertEquals(bounds.area(), census.metrics.exactColumns);
				assertEquals(Kind.OWNED, census.kindAt(0, 0));
				assertEquals(Kind.SEA, census.kindAt(64, 63));
			}
		} finally {
			world.close();
		}
	}

	// Deterministically interleave terrain tasks at their first point read. Both slots
	// are still in use when a promotion admits any queued third task. No timing race.
	private static final class PromotedBatches implements RowParallel.BatchFactory, RowParallel.BatchExecutor {
		private int allowance, active, peakReads, next, count;
		private IntConsumer task;

		@Override public RowParallel.BatchExecutor batches(int threads, SolveControl control) {
			this.allowance = threads;
			return this;
		}

		@Override public void forRows(int rows, RowParallel.RowTask work) { work.run(0, rows); }

		@Override public void forTasks(int count, IntConsumer task) {
			this.task = task;
			this.count = count;
			this.next = 0;
			while (this.next < count) this.dispatch();
			this.task = null;
		}

		@Override public void forLanes(int lanes, int count, RowParallel.LaneTask task) { throw new AssertionError("the census has no lanes"); }

		private void dispatch() {
			this.active++;
			this.task.accept(this.next++);
			this.active--;
		}

		void onTerrainRead() {
			if (this.task == null) return;
			this.peakReads = Math.max(this.peakReads, this.active);
			if (this.active == 2) this.allowance = 16;
			if (this.next < this.count && this.active < this.allowance) this.dispatch();
		}

		@Override public Thread newThread(Runnable task) { throw new AssertionError(); }
		@Override public void close() {}
	}

	@Test
	void nativeShoreProofsAndExactBatchesMatchScalarA8AcrossWorkers() {
		int seed = 1189627736;
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		preset.fluvialErosion().fastMode = false;
		preset.fluvialErosion().maximumComputedIslands = 1;
		var world = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed, 3, 0, 2, null);
		try {
			// The 16-wide square containing the tip also contains its nearest fine sample.
			// An unbroken dry square would give the tip a short path to that sample.
			var bounds = new Bounds(-2632, 2448, -2501, 2579);
			compare(world, seed, -2592, 2480, bounds, (mode, census) -> {
				assertEquals(Kind.OWNED, census.kindAt(-2566, 2518));
				assertFalse(census.unattachedAt(-2566, 2518));
				assertEquals(Kind.OWNED, census.kindAt(-2565, 2518));
				assertTrue(census.unattachedAt(-2565, 2518));
				var m = census.metrics;
				if (mode == CensusMode.OFF) return;
				long affine = m.affineSeaColumns + m.affineLandColumns;
				assertTrue(affine > 0, "expected affine proofs on the native coast");
				assertTrue(m.exactColumns > 0, "mixed shoreline must still reach the exact sampler");
				assertEquals(bounds.area(), m.seaColumns + m.dryOwnedColumns + m.dryForeignColumns + affine + m.exactColumns);
				if (mode == CensusMode.CONTOUR) assertTrue(m.contourReads > 0);
			});
		} finally {
			world.close();
		}
	}

	@Test
	void unsupportedTerrainKeepsOneWetColumnAnIsolatedSpeckAndTheAttachmentLimit() {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		CanonicalWorldFixture.Land land = (x, z) -> {
			int radius = Math.max(Math.abs(x - 7), Math.abs(z - 7));
			return Math.abs(x) <= 32 && Math.abs(z) <= 32 && radius != 1 && (x != -9 || z != 11)
				|| z == 1 && x > 32 && x <= 102;
		};
		var world = CanonicalWorldFixture.context(preset, 42, land, new AtomicInteger());
		try {
			var bounds = new Bounds(-40, -48, 108, 49);
			compare(world, 42, 0, 0, bounds, (mode, census) -> {
				assertEquals(Kind.SEA, census.kindAt(-9, 11));
				assertEquals(Kind.OWNED, census.kindAt(-8, 11));
				assertEquals(Kind.FOREIGN, census.kindAt(7, 7));
				assertEquals(Kind.SEA, census.kindAt(7, 8));
				assertEquals(Kind.OWNED, census.kindAt(7, 9));
				// The last aligned donor is (32, 0), one step off the narrow arm.
				assertEquals(Kind.OWNED, census.kindAt(95, 1));
				assertFalse(census.unattachedAt(95, 1));
				assertEquals(Kind.OWNED, census.kindAt(96, 1));
				assertTrue(census.unattachedAt(96, 1));
				var m = census.metrics;
				assertEquals(bounds.area(), m.heightReads);
				assertEquals(0, m.affineLandColumns + m.affineSeaColumns);
				assertEquals(0, m.contourReads);
				assertEquals(0, m.contourEdges);
			});
		} finally {
			world.close();
		}
	}

	private record Column(Kind kind, boolean unattached, long baseBits) {}

	private static void compare(GeneratorContext world, int seed, int anchorX, int anchorZ, Bounds bounds,
		BiConsumer<CensusMode, Census> check) {
		var map = world.generator.getHeightmap();
		var scope = new CanonicalLandmassResolver().scope(new IslandDomainResolver.Request(
			seed, IslandDomainFingerprint.from(world.preset), anchorX, anchorZ, TerrainSurfaceSampler.heightmap(map),
			() -> false, ignored -> {}));
		var owner = assertInstanceOf(CanonicalLandmassResolver.Owned.class, scope.resolveDetailed(anchorX, anchorZ));
		var scalar = new Column[Math.toIntExact(bounds.area())];
		for (var mode : List.of(CensusMode.OFF, CensusMode.PROOF, CensusMode.CONTOUR)) {
			for (int workers : mode == CensusMode.OFF ? new int[] {1} : new int[] {1, 4, 16}) {
				try (var terrain = new NativeAdaptiveTerrain(map, owner.descriptor(), scope, SolveControl.NONE, workers, null, null, mode)) {
					var census = terrain.census(bounds);
					census.sampleBand(bounds.z0(), bounds.z1(), true);
					// Inspect sampling work before baseAt can force a lazy height read.
					check.accept(mode, census);
					if (mode == CensusMode.OFF) assertEquals(0, census.metrics.affineSeaColumns + census.metrics.affineLandColumns);
					if (mode != CensusMode.CONTOUR) {
						assertEquals(0, census.metrics.contourReads);
						assertEquals(0, census.metrics.contourEdges);
					}
					compareColumns(bounds, scalar, census, mode, workers);
				}
			}
		}
	}

	private static void compareColumns(Bounds bounds, Column[] scalar, Census census, CensusMode mode, int workers) {
		int index = 0;
		for (int z = bounds.z0(); z < bounds.z1(); z++) {
			for (int x = bounds.x0(); x < bounds.x1(); x++, index++) {
				var column = new Column(census.kindAt(x, z), census.unattachedAt(x, z),
					Double.doubleToRawLongBits(census.baseAt(x, z)));
				if (mode == CensusMode.OFF) scalar[index] = column;
				else assertEquals(scalar[index], column, mode + " workers=" + workers + " at " + x + "," + z);
			}
		}
	}
}
