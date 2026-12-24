package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptivePlacementBase.Layout;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreRefinement.WetColumn;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

class PublicationHeightCacheTest {
	private static SurfaceView.Key key(ChangeSet.Lease epoch, Layout layout, SurfaceView.Stage stage, String overlay) {
		var context = new SurfaceView.Context(stage, "shore", overlay, "filters", layout.toString(),
			layout.blocks().border(), "hybrid", 1, 0, 0);
		return new SurfaceView.Key(epoch.revision(), SurfaceView.Layer.FILTERED,
			SurfaceView.Unit.NORMALIZED_FLOAT, context, 1);
	}

	private static FluvialOverlay mark(boolean masked) {
		return new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return true; }
			@Override public void mark(Cell cell, float x, float z) {
				cell.erosionMask = masked;
			}
			@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError(); }
		};
	}

	@Test void retainOnlyCompletedOwnedCoresAndRetireOnLakeChange() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		var terrain = CanonicalWorldFixture.context(preset, 42, (x, z) -> true, new AtomicInteger());
		var layout = new Layout(1, 1, 1);
		int units = terrain.levels.worldHeight;
		var initial = RawHeightPagesTest.revision(0, units);
		var work = new WorkspacePlan.WorkKey("shore", 1, initial.identity(), "shore", 1, false);
		var pool = new RawHeightPages(work, 1, new RawHeightPages.Capacity(8, 4, 0, 0, 0), null, false, null);
		var first = mark(false);
		try (var epoch = new ChangeSet.Lease(initial)) {
			var raw = pool.bind(epoch, RawHeightPagesTest.key(epoch, SurfaceView.Layer.RAW, SurfaceView.Unit.NORMALIZED_FLOAT));
			// The same coordinate has a real, but unfiltered, lattice height in the same pool.
			float ground = raw.raw(-1, 0, true, (x, z) -> {
				var cells = new Cell[]{new Cell()};
				terrain.generator.getHeightmap().terrainBatch(1).lattice(cells, new float[]{x}, new float[]{z}, 1);
				return cells[0].height;
			});
			double west, east;
			try (var point = new NativeAdaptivePlacementBase(terrain, first, layout, SolveControl.NONE)) {
				west = point.height(-1, 0);
				east = point.height(0, 0);
			}
			assertNotEquals(ground * (double) units, west, "a raw lookup must not be interchangeable");
			var shore = key(epoch, layout, SurfaceView.Stage.SHORE, "lake");
			var plan = new HeightRetentionPlan(2);
			assertTrue(plan.requireFiltered(shore, -1, 0));
			assertTrue(plan.requireFiltered(shore, 0, 0));
			plan.freeze();
			assertThrows(IllegalArgumentException.class, () -> new PublicationHeightCache(raw, plan, first, layout));
			var other = pool.bind(epoch, key(epoch, layout, SurfaceView.Stage.Q4_FINAL, "lake"));
			assertThrows(IllegalArgumentException.class, () -> new PublicationHeightCache(other, plan, first, layout));
			var pages = new PublicationHeightCache(pool.bind(epoch, shore), plan, first, layout);
			assertTrue(Float.isNaN(pages.lookup(-1, 0)));
			try (var a = NativeAdaptivePlacementBase.shore(terrain, first, layout, SolveControl.NONE, box -> true, pages)) {
				assertEquals(west, a.height(-1, 0));
				assertEquals(1, a.tileGenerations());
				assertEquals(west, pages.lookup(-1, 0) * (double) units);
				assertTrue(Float.isNaN(pages.lookup(-2, 0)), "not requested");
				assertTrue(Float.isNaN(pages.lookup(0, 0)), "apron of the western tile is not its core");
			}
			assertEquals(ground, raw.raw(-1, 0, true, (x, z) -> { throw new AssertionError(); }));
			try (var b = NativeAdaptivePlacementBase.shore(terrain, first, layout, SolveControl.NONE, box -> true, pages);
			     var denied = NativeAdaptivePlacementBase.shore(terrain, first, layout, SolveControl.NONE, box -> false, pages)) {
				assertEquals(west, b.height(-1, 0));
				assertEquals(0, b.tileGenerations());
				assertTrue(Double.isNaN(denied.height(-1, 0)));
				assertEquals(east, b.height(0, 0));
				assertEquals(1, b.tileGenerations());

				var lower = mark(true);
				assertThrows(IllegalArgumentException.class, () ->
					NativeAdaptivePlacementBase.shore(terrain, lower, layout, SolveControl.NONE, box -> true, pages));
				// Mutant: rebind the old key to the changed overlay instead of advancing
				// the lake generation. The old filtered hit must fail the new wetline oracle.
				var stale = new PublicationHeightCache(pool.bind(epoch, shore), plan, lower, layout);
				try (var mutant = NativeAdaptivePlacementBase.shore(terrain, lower, layout, SolveControl.NONE, box -> true, stale)) {
					double reused = mutant.height(-1, 0);
					assertEquals(0, mutant.tileGenerations());
					var mismatch = assertThrows(AssertionError.class, () -> assertEquals(ground * (double) units, reused));
					System.out.println("STALE_SHORE_KEY " + mismatch.getMessage());
				}
				var next = new ChangeSet.Revision(initial.identity(), initial.key(), 1, initial.layout(), initial.surface(),
					initial.material(), initial.route(), initial.lakes() + 1, initial.rights());
				var change = new ChangeSet(initial, next, ChangeSet.Cause.LAKE_REORDER, List.of());
				try (var after = epoch.advance(change)) {
					pool.handoff("SHORE", next);
					assertThrows(IllegalStateException.class, () -> b.height(0, 0));
					var fresh = key(after, layout, SurfaceView.Stage.SHORE, "lake");
					var later = new HeightRetentionPlan(1);
					assertTrue(later.requireFiltered(fresh, -1, 0));
					var updated = new PublicationHeightCache(pool.bind(after, fresh), later.freeze(), lower, layout);
					try (var c = NativeAdaptivePlacementBase.shore(terrain, lower, layout, SolveControl.NONE, box -> true, updated)) {
						assertEquals(ground * (double) units, c.height(-1, 0));
						assertEquals(1, c.tileGenerations());
					}
				}
			}
		} finally {
			pool.release(new WorkspacePlan.WorkState(work, 0, 5, false, true));
			terrain.close();
		}
	}

	@Test void retreatRebuildsTheExactTileSetEvenWhenTheEnclosingGridIsUnchanged() {
		var left = new WetColumn(-32, -32, 77, 77, 80, 19);
		var right = new WetColumn(63, 63, 77, 77, 80, 39);
		var old = List.of(left, new WetColumn(0, 15, 79, 79, 80, 19), right);
		var current = List.of(left, right);
		var grid = HybridPublication.ShoreGrid.enclosing(old, 2, 32, SolveControl.NONE);
		var next = HybridPublication.ShoreGrid.enclosing(current, 2, 32, SolveControl.NONE);
		assertEquals(grid, next);
		var a = new long[grid.words()];
		var b = new long[next.words()];
		grid.index(old, 2, 32, a, SolveControl.NONE);
		next.index(current, 2, 32, b, SolveControl.NONE);
		assertTrue(grid.contains(a, -1, 0));
		assertFalse(next.contains(b, -1, 0));
		assertTrue(grid.contains(a, 0, 0));
		assertFalse(next.contains(b, 0, 0));
	}
}
