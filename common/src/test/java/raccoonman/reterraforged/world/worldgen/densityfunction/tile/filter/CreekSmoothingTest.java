package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

class CreekSmoothingTest {
	private static final int SIDE = 9, MID = SIDE / 2, CENTRE = MID * SIDE + MID;

	@Test
	void aPreparedCreekKeepsBothDryBanksThroughTwoPasses() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		preset.world().properties.worldHeight = 256;
		preset.world().properties.seaLevel = 63;
		preset.filters().erosion.phacelle = new FilterSettings.Phacelle();
		var levels = new Levels(preset);
		var map = new Heightmap(null, null, null, null, levels, null, 1.0F, null, null);
		var island = plain(levels);
		var columns = new ArrayList<RillPlan.Column>();
		for (int z = 0; z < SIDE; z++) columns.add(new RillPlan.Column(MID, z, 99, 100));
		var preparation = new RealisticFluvialOverlay(List.of(island), levels.worldHeight);
		var loaded = new RealisticFluvialOverlay(List.of(island.withRills(RillPlan.of(columns))), levels.worldHeight);
		Object locks = preparation.newScratch(), marks = loaded.newScratch();
		float[] heights = new float[SIDE * SIDE], strength = new float[heights.length];
		boolean[] masked = new boolean[heights.length];
		Cell[] cells = new Cell[heights.length];
		Arrays.fill(strength, 1.0F);
		for (int i = 0; i < cells.length; i++) {
			int x = i % SIDE, z = i / SIDE;
			var ground = new Cell();
			ground.terrain = TerrainType.FLATS;
			ground.height = (x == MID ? 100.45F : 102.45F) / levels.worldHeight;
			cells[i] = new Cell();
			cells[i].copyFrom(ground);
			FluvialMarks.lock(preparation, map, ground, x, z, locks);
			heights[i] = ground.height;
			masked[i] = ground.erosionMask;
			FluvialMarks.mark(loaded, map, cells[i], x, z, marks);
		}

		var settings = new FilterSettings.Smoothing(2, 1.5F, 1.0F);
		var smooth = Smoothing.make(settings, levels);
		float[] source = new float[heights.length], target = new float[heights.length];
		smooth.frozen(null, heights, strength, masked, SIDE, settings.iterations, source, target, null);
		smooth.frozen(cells, null, null, null, SIDE, settings.iterations, source, target, null);
		for (int i : new int[] { CENTRE - 1, CENTRE + 1 }) {
			assertEquals(102.04F, heights[i] * levels.worldHeight, 0.005F);
			assertEquals(Float.floatToRawIntBits(heights[i]), Float.floatToRawIntBits(cells[i].height));
			loaded.compose(cells[i], i % SIDE, MID, marks);
			assertEquals(102, WaterSurfaceResolver.floorY(cells[i], levels));
			assertEquals(WaterSurfaceResolver.NO_WATER, WaterSurfaceResolver.surfaceY(cells[i], levels));
		}
		Cell creek = cells[CENTRE];
		assertFalse(creek.erosionMask);
		assertEquals(FluvialLandform.NONE, creek.fluvialLandform);
		assertNull(creek.fluvialRill);
		assertEquals(0.0F, creek.fluvialWaterLevel);
		assertEquals(heights[CENTRE], creek.height);
		loaded.compose(creek, MID, MID, marks);
		assertEquals(heights[CENTRE], creek.height);
		assertEquals(FluvialLandform.CREEK, creek.fluvialLandform);
		assertEquals(99, WaterSurfaceResolver.floorY(creek, levels));
		assertEquals(100, WaterSurfaceResolver.surfaceY(creek, levels));

		// A heightless footprint sees the creek even where its input alone would mark protected sea.
		var probe = new Cell();
		loaded.mark(probe, MID, MID, marks);
		assertEquals(FluvialLandform.CREEK, probe.fluvialLandform);
		FluvialMarks.mark(loaded, map, probe.reset(), MID, MID, marks);
		assertEquals(FluvialLandform.SEA, probe.fluvialLandform);
		assertTrue(probe.erosionMask);
	}

	private static RealisticFluvialOverlay.Island plain(Levels levels) {
		var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 1, SIDE, SIDE, levels.waterY, new ReadParameters());
		byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
		var vectors = ChannelVectors.of(new int[] { 0 }, new float[0], new float[0], new float[0], new float[0], new float[0],
			new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
		var reader = new FluvialReader(new StoredForm(header, new StoredForm.Tile[] { tile }, vectors));
		return new RealisticFluvialOverlay.Island(reader, 0, 0, SIDE - 1, SIDE - 1);
	}
}
