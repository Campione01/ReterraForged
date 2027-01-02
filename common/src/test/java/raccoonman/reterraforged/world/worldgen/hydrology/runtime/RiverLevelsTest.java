package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SyntheticLandmasses.Land;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** Two chunks ask the lines at different times and through different overlays, and have to hear the same. */
@ExtendWith(TestDeadlines.class)
class RiverLevelsTest {
	private static final double NONE = Double.NEGATIVE_INFINITY, UNKNOWN = Double.POSITIVE_INFINITY;
	/** Blocks of the river of each landmass: straight along x at this z, 40 wide. */
	private static final int RIVER_Z = 100;
	private static final double LOW = 80, HIGH = 120;
	/** Lies across the border of both landmasses and over both rivers, and a place on each of them. */
	private static final int[] BOTH = { -100, -100, 1500, 300 }, ON_A = { 100, 100 }, ON_B = { 1200, 100 };

	/** The synthetic landmasses of {@link LazyFluvialOverlayTest}, with a river in each. That of B stands higher. */
	private static final class World implements LandmassSource {
		final SyntheticLandmasses land = new SyntheticLandmasses();
		final Land a = this.land.add(LazyFluvialOverlayTest.a()), b = this.land.add(LazyFluvialOverlayTest.b());
		final LazyFluvialOverlay overlay = new LazyFluvialOverlay(this.land.bitmap(), this, LazyFluvialOverlayTest.RULES, SyntheticLandmasses.UNITS, 2);

		@Override
		public List<Plan> locate(int gridX, int gridZ) {
			return this.land.locate(gridX, gridZ);
		}

		@Override
		public Outcome compute(Plan plan, Work work) {
			var computed = (Computed) this.land.compute(plan, work);
			return new Computed(river(computed.stored(), plan.start() == this.b.start ? HIGH : LOW), computed.storedFormHash(), computed.inputContentHash(),
				computed.enclosed(), computed.riverContinents(), computed.timing());
		}
	}

	private static StoredForm river(StoredForm land, double level) {
		StoredForm.Header h = land.header;
		ReadParameters read = h.read.copy();
		read.softWaters = read.riverSurface = true;
		float from = (float) h.originX + 96, to = (float) (h.originX + (h.width - 1) * h.spacing) - 96, water = (float) level;
		int cells = land.vectors.cellsX * land.vectors.cellsZ;
		int[] cellStart = new int[cells + 1];
		for (int i = 0; i <= cells; i++) cellStart[i] = i;
		var line = ChannelVectors.of(new int[] { 0, 2 }, new float[] { from, to }, new float[] { RIVER_Z, RIVER_Z }, new float[] { water, water },
			new float[] { 3, 3 }, new float[] { 40, 40 }, new int[] { 1 }, new int[] { -1 }, new byte[] { ChannelVectors.END_OCEAN }, new float[0], new int[0],
			h.originX, h.originZ, land.vectors.cellsX, land.vectors.cellsZ, cellStart, new int[cells]);
		return new StoredForm(new StoredForm.Header(StoredForm.VERSION, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read), land.tiles, line);
	}

	private static double highest(FluvialOverlay overlay, int[] at, int[] box, boolean broad) {
		return RiverLevels.highest(overlay, at[0], at[1], box, broad);
	}

	@Test
	void theLandNextDoorChangesNothingAndIsNotWaitedFor() {
		var world = new World();
		try {
			world.b.gate = new CountDownLatch(1);
			assertTrue(world.overlay.owns(ON_A[0], ON_A[1]));
			for (boolean broad : new boolean[] { false, true }) assertEquals(LOW, highest(world.overlay, ON_A, BOTH, broad), "B is not there yet, broad " + broad);
			assertEquals(0, world.b.computes.get(), "the question began B");

			world.b.gate.countDown();
			assertTrue(world.overlay.owns(ON_B[0], ON_B[1]));
			for (boolean broad : new boolean[] { false, true }) {
				assertEquals(LOW, highest(world.overlay, ON_A, BOTH, broad), "B is there, broad " + broad);
				assertEquals(HIGH, highest(world.overlay, ON_B, BOTH, broad), "asked from B, broad " + broad);
			}
			assertEquals(NONE, highest(world.overlay, ON_A, new int[] { -100, 200, 600, 300 }, false), "beside the river");
		} finally {
			world.b.gate.countDown();
			world.overlay.close();
		}
	}

	/** Passes on what an overlay had to answer before the lines were asked. */
	private static class Wrapper implements FluvialOverlay {
		final FluvialOverlay inner;

		Wrapper(FluvialOverlay inner) {
			this.inner = inner;
		}

		@Override
		public boolean owns(float x, float z) {
			return this.inner.owns(x, z);
		}

		@Override
		public void mark(Cell cell, float x, float z) {
			this.inner.mark(cell, x, z);
		}

		@Override
		public boolean compose(Cell cell, float x, float z) {
			return this.inner.compose(cell, x, z);
		}
	}

	@Test
	void everyViewOfTheOverlayFindsTheLinesAndAForeignWrapperNeverHidesARiver() {
		TestContexts.bootstrapMinecraft();
		var world = new World();
		try {
			assertTrue(world.overlay.owns(ON_A[0], ON_A[1]));
			var registry = new FluvialOverlayRegistry(message -> { });
			var mirror = registry.register(world.overlay, 42L, FluvialOverlayRegistry.OVERWORLD, TestContexts.preset(), new Object()).mirror("water13:mirror");
			assertNotNull(mirror);
			assertEquals(LOW, highest(mirror, ON_A, BOTH, true), "second dimension");
			assertEquals(LOW, highest(world.overlay.forTile(8), ON_A, BOTH, true), "view of a tile");

			assertEquals(UNKNOWN, highest(new Wrapper(world.overlay), ON_A, BOTH, true), "a wrapper that passes on the least");
			assertEquals(LOW, highest(new Wrapper(world.overlay) {
				@Override
				public FluvialOverlay searchOwner() {
					return this.inner.searchOwner();
				}
			}, ON_A, BOTH, true), "a wrapper that names its source");
			assertEquals(NONE, highest(new Wrapper(world.overlay) {
				@Override
				public boolean mayWetRiver(int minX, int minZ, int maxX, int maxZ) {
					return false;
				}
			}, ON_A, BOTH, false), "a wrapper that knows of no river there");
		} finally {
			world.overlay.close();
		}
	}
}
