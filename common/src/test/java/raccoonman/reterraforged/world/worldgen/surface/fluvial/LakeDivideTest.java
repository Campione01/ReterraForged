package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialTile;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

public class LakeDivideTest {
	@Test
	void theEastTileCannotGiveTheWestBankADifferentLake() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		Levels levels = new Levels(preset);
		try (FluvialReader reader = new FluvialReader(shore(levels.waterY))) {
			// Both notches are conditional joins, not original lake cells or certified shore.
			BlockSample sample = new BlockSample();
			for (int z : new int[] { 5, 14 }) {
				reader.sampleForPlacement(0, z, 99.75, sample);
				assertEquals(BlockSample.LAKE, sample.landform, "low at " + z);
				reader.sampleForPlacement(0, z, 100.25, sample);
				assertNotEquals(BlockSample.LAKE, sample.landform, "high at " + z);
			}
			var island = new RealisticFluvialOverlay.Island(reader, -32, -32, 31, 31);
			var lake = new RealisticFluvialOverlay(List.of(island), levels.worldHeight);
			var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 0, TestContexts.TILE_SIZE,
				TestContexts.BATCH_COUNT, false, new Inputs(lake, levels.worldHeight, false));
			try {
				Answer cold = observe(context, false);
				context.cache.provide(0, 0);
				assertEquals(cold, observe(context, true));
				context.cache.drop(0, 0);
				assertEquals(cold, observe(context, false));
			} finally {
				context.close();
			}
		}
	}

	private record Answer(WaterPlan west, WaterPlan frozenEast, FluvialCarverShield shield) {}

	private static Answer observe(GeneratorContext context, boolean cached) {
		Cell cell = new Cell();
		assertEquals(cached, context.lookup.applyCell(cell, 0, 14, false, false));
		assertFalse(FluvialFeatureGuard.wetted(context, cell, 0, 14));
		assertTrue(FluvialFeatureGuard.wetted(context, cell, 0, 5));
		var west = FluvialWaterPlacement.plan(context, -16, 0);
		var east = FluvialWaterPlacement.plan(context, 0, 0, (x, y, z) -> true);
		var shield = FluvialCarverShield.plan(context, -16, 0, (x, z) -> 101, (x, z) -> false, (x, z) -> false);
		assertFalse(east.hasWater(WaterPlan.column(0, 14)));
		assertEquals(FluvialLandform.LAKE, east.landform(WaterPlan.column(0, 5)));
		assertFalse(west.hasSeal(WaterPlan.column(15, 14)));
		assertFalse(shield.test(15, 94, 14));
		assertTrue(shield.test(15, 94, 5));
		if (!cached) assertNull(context.cache.provideIfPresent(0, 0));
		return new Answer(west, east, shield);
	}

	public static StoredForm shore(int sea) {
		ReadParameters read = new ReadParameters().forProducer(StoredForm.WATERFALLS_PRODUCER);
		read.lakeEnds = true;
		read.softWaters = true;
		var header = new StoredForm.Header(StoredForm.VERSION, -32, -32, 1, 64, 64, sea, read);
		int size = StoredForm.EDGE * StoredForm.EDGE;
		short[] ground = new short[size];
		byte[] flags = new byte[size];
		short[] lake = new short[size];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		Arrays.fill(ground, (short) (101 / StoredForm.Z_QUANTUM));
		int nodes = 0;
		for (int z = 1; z <= 22; z++) {
			for (int x = 0; x <= 16; x++) {
				// The shore shear leaves a one-column tip in rows 5 and 14, each between two wet rows.
				if (x == 0 && (z == 4 || z == 5 || z == 13 || z == 14)) continue;
				int p = (z + 32 + StoredForm.APRON_LO) * StoredForm.EDGE + x + 32 + StoredForm.APRON_LO;
				lake[p] = 1;
				flags[p] |= StoredForm.LAKE;
				ground[p] = (short) (99 / StoredForm.Z_QUANTUM);
				nodes++;
			}
		}
		var vectors = ChannelVectors.of(new int[] { 0 }, new float[0], new float[0], new float[0], new float[0], new float[0],
			new int[0], new int[0], new byte[0], new float[] { 100 }, new int[] { nodes }, -32, -32, 2, 2, new int[5], new int[0]);
		var tile = new StoredForm.Tile(0, 0, new short[size], ground, flags, lake);
		return new StoredForm(header, new StoredForm.Tile[] { tile }, vectors);
	}

	// Feed the real marker and composer identical terrain except for a half-block filter
	// movement in opposite directions on the two gaps. Point lookups skip that filter.
	private record Inputs(RealisticFluvialOverlay lake, int units, boolean filtered) implements FluvialTile, FluvialTile.Source {
		private float input(float x, float z, boolean smoothed) {
			if (x == 0 && (z == 14 || z == 5)) return ((z == 14) != smoothed ? 100.25F : 99.75F) / units;
			return 101F / units;
		}

		@Override public Inputs forTile(int side) { return new Inputs(lake.forTile(side), units, true); }
		@Override public Inputs forFill() { return new Inputs(lake.forFill(), units, filtered); }
		@Override public void finish() { lake.finish(); }
		@Override public boolean owns(float x, float z) { return lake.owns(x, z); }
		@Override public Object newScratch() { return lake.newScratch(); }
		@Override public boolean selectForMark(float x, float z, int cx, int cz, int i) { return lake.selectForMark(x, z, cx, cz, i); }
		@Override public boolean selectForPlacement(int x, int z, float wx, float wz) { return lake.selectForPlacement(x, z, wx, wz); }
		@Override public void mark(Cell cell, float x, float z) { mark(cell, x, z, newScratch()); }
		@Override public boolean compose(Cell cell, float x, float z) { return compose(cell, x, z, newScratch()); }

		@Override
		public void mark(Cell cell, float x, float z, Object scratch) {
			cell.height = input(x, z, false);
			lake.mark(cell, x, z, scratch);
		}

		@Override
		public boolean compose(Cell cell, float x, float z, Object scratch) {
			cell.height = input(x, z, filtered);
			return lake.compose(cell, x, z, scratch);
		}
	}
}
