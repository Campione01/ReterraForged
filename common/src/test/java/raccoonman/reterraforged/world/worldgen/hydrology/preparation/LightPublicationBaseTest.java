package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.continent.ContinentLerper2;
import raccoonman.reterraforged.world.worldgen.cell.continent.ContinentLerper3;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.OceanPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Smoothing;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativePublicationSurvey.Page;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

class LightPublicationBaseTest {
	private static final Runnable CHECK = () -> {};

	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	private static Page page(int side, int tileX, int tileZ, int... selected) {
		long key = ((long) tileX << 32) | Integer.toUnsignedLong(tileZ);
		var page = new Page(tileX, tileZ, key, Math.ceilDiv(side * side, Long.SIZE));
		if (selected.length == 0) Arrays.fill(page.bits, -1L);
		for (int i : selected) page.bits[i >>> 6] |= 1L << i;
		page.columns = page.count();
		page.values = new float[page.columns];
		page.lightBits = new long[page.bits.length];
		Arrays.fill(page.lightBits, -1L);
		return page;
	}

	private static class Marks implements FluvialOverlay {
		@Override public boolean owns(float x, float z) { return true; }
		@Override public void mark(Cell cell, float x, float z) {
			if (x == -1 && z == 1) FluvialMarks.channel(cell, FluvialMarks.RIVER_BIOME_MIN_WIDTH);
		}
		@Override public boolean compose(Cell cell, float x, float z) { return fail("pre-compose only"); }
	}

	@Test
	void sparseRankFullTileAndReverseScalarAgreeAcrossTheSeam() {
		int side = 32;
		var reads = new AtomicInteger();
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 0, (x, z) -> {
			reads.incrementAndGet();
			return true;
		}, new AtomicInteger());
		try {
			var base = new LightPublicationBase(terrain, new Marks(), side);
			var full = page(side, -1, 0);
			base.generate(full, CHECK);
			assertTrue(full.allFinite);
			assertEquals((side + 4) * (side + 4), reads.get());
			int[] selected = {side * side - 1, 127, 64, 63, 62, 31, 0};
			var sparse = page(side, -1, 0, selected);
			sparse.allFinite = true;
			reads.set(0);
			base.generate(sparse, CHECK);
			assertFalse(sparse.allFinite);
			assertTrue(reads.get() < 25 * selected.length, "overlapping halos must share samples");
			assertEquals(selected.length - 1, Arrays.stream(sparse.lightBits).map(Long::bitCount).sum());
			var smoothing = Smoothing.make(terrain.preset.filters().smoothing, terrain.levels);
			for (int i : selected) {
				int x = i % side - side, z = i / side;
				float value = sparse.values[sparse.find(i)];
				assertEquals(full.values[i], value);
				assertEquals(reference(smoothing, terrain.levels.water, x, z, 2), value);
				reads.set(0);
				assertEquals(value, base.sample(x, z, CHECK));
				assertEquals(25, reads.get());
				assertEquals(i != 63, base.lastLight());
				assertEquals(base.lastLight(), (sparse.lightBits[i >>> 6] & (1L << i)) != 0);
			}
			var east = page(side, 0, 0, 0, side);
			base.generate(east, CHECK);
			assertEquals(reference(smoothing, terrain.levels.water, 0, 1, 2), east.values[1]);
			base.generate(sparse, CHECK);
			for (int i : selected) assertEquals(full.values[i], sparse.values[sparse.find(i)]);
		} finally {
			terrain.close();
		}
	}

	// Expand one stencil recursively over CanonicalWorldFixture.flat, independent of page masks
	// and work buffers. The protected column also participates in adjacent unlocked stencils.
	private static float reference(Smoothing smoothing, float water, int x, int z, int passes) {
		if (passes == 0 || x == -1 && z == 1) {
			return water + (0.05F + Math.floorMod(x + z, 7) / 4096F);
		}
		float sum = 0, weights = 0, center = 0;
		float radius = smoothing.smoothingRadius();
		for (int j = -1; j <= 1; j++) {
			for (int i = -1; i <= 1; i++) {
				float value = reference(smoothing, water, x + i, z + j, passes - 1);
				if (i == 0 && j == 0) center = value;
				float w = 1.0F - (i * i + j * j) / (radius * radius);
				sum += w * value;
				weights += w;
			}
		}
		return center - smoothing.modifier().getValueModifier(center) * ((center - sum / weights) * smoothing.smoothingRate());
	}

	@Test
	void shoreMarksSeeTheRevealedFloorWhileFilteringUsesTheOriginalInput() {
		var preset = TestContexts.preset();
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 0, 1, 1, 1, null);
		var original = terrain.generator;
		var filters = new WorldFilters(terrain);
		try {
			var template = original.getHeightmap();
			float seabed = -0.125F;
			var shore = new Heightmap((cell, x, z) -> {
				cell.height = x == 7 && z == 7 ? Float.NaN : 0.0F;
				cell.seabedHeight = seabed;
				cell.continentEdge = 0.0F;
				cell.terrain = TerrainType.DEEP_OCEAN;
			}, (cell, x, z) -> {}, template.continent(), template.climate(), template.levels(),
				template.controlPoints(), 1.0F, template.beachNoise(), template.fakeWaterBiomeResolver(),
				false, 0.0F, true, null);
			terrain.generator = new TileGenerator(shore, filters, 1, 1, 1);
			var marks = new Marks() {
				@Override public void mark(Cell cell, float x, float z) {
					if (x == 0 && z == 0) {
						assertEquals(seabed, cell.height);
						FluvialMarks.channel(cell, FluvialMarks.RIVER_BIOME_MIN_WIDTH);
					}
				}
			};
			var base = new LightPublicationBase(terrain, marks, 8);
			var full = page(8, 0, 0);
			base.generate(full, CHECK);
			assertFalse(full.allFinite);
			assertTrue(Float.isNaN(full.values[63]));
			assertEquals(0.0F, full.values[0], "marked river keeps the pre-filter bed");
			assertEquals(seabed, full.values[1], "unmarked ocean reveals its bed after both passes");
			assertEquals(full.values[0], base.sample(0, 0, CHECK));
			assertFalse(base.lastLight());
			assertEquals(full.values[1], base.sample(1, 0, CHECK));
			assertTrue(base.lastLight());
		} finally {
			terrain.generator = original;
			filters.close();
			terrain.close();
		}
	}

	@Test
	void wetApronAndFinalBatchesMatchPointFiltersThroughTheShortTail() {
		var preset = TestContexts.preset();
		preset.island().enableArchipelago = false;
		preset.terrain().general.crossFadeRegionBorders = false;
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 1, 1, 1, null);
		var original = terrain.generator;
		var filters = new WorldFilters(terrain);
		try {
			// Keep a native batchable recipe with a varying negative floor. Every filter input
			// is exactly zero, so both smoothing passes are identities even at the apron.
			var map = original.getHeightmap();
			var points = map.controlPoints();
			var floor = Noises.add(Noises.mul(Noises.perlin2(14, 32, 2), 0.0625F), -0.125F);
			var deep = new OceanPopulator(TerrainType.DEEP_OCEAN, floor, -0.25F);
			var sea = new ContinentLerper3(deep, deep, deep, points.deepOcean, points.shallowOcean, points.coast);
			var land = ((ContinentLerper2) map.terrain()).censusUpper();
			var surface = new ContinentLerper2(sea, land, points.shallowOcean, points.inland);
			var shore = new Heightmap(surface, (cell, x, z) -> cell.continentEdge = 0, map.continent(), map.climate(),
				map.levels(), points, 1.0F, map.beachNoise(), map.fakeWaterBiomeResolver(), false, 0, true, null);
			terrain.generator = new TileGenerator(shore, filters, 1, 1, 1);
			int side = 24;
			var marks = new Marks();
			var base = new LightPublicationBase(terrain, marks, side);
			var full = page(side, -1, 0);
			base.generate(full, CHECK);
			assertTrue(full.allFinite);
			var sparse = page(side, -1, 0, 0, 47, 255, 256, 511, 512, 575);
			base.generate(sparse, CHECK);
			assertFalse(sparse.allFinite);
			for (int i = 0; i < full.columns; i++) {
				int x = i % side - side, z = i / side;
				int expected = scalarWet(shore, marks, x, z, false);
				assertEquals(expected, Float.floatToRawIntBits(full.values[i]), "full at " + x + "," + z);
				if ((sparse.bits[i >>> 6] & (1L << i)) == 0) continue;
				assertEquals(expected, Float.floatToRawIntBits(sparse.values[sparse.find(i)]), "sparse at " + i);
				assertEquals(expected, Float.floatToRawIntBits(base.sample(x, z, CHECK)), "sample at " + i);
				assertEquals(i != 47, base.lastLight());
			}
			// Revealing the floor before filtering changes the protected channel's retained input.
			assertNotEquals(scalarWet(shore, marks, -1, 1, true), Float.floatToRawIntBits(full.values[47]));
		} finally {
			terrain.generator = original;
			filters.close();
			terrain.close();
		}
	}

	private static int scalarWet(Heightmap map, Marks marks, int x, int z, boolean revealEarly) {
		Cell input = new Cell();
		map.applyTerrainForFilters(input, x, z);
		assertEquals(0.0F, input.height);
		if (revealEarly) map.finishTerrain(input, x, z);
		Cell marked = new Cell();
		map.applyTerrainForFilters(marked, x, z);
		FluvialMarks.mark(marks, map, marked, x, z, null);
		VolcanoPopulator.modifyVolcanoType(marked, map.levels());
		map.applyClimate(marked, x, z, true);
		FluvialMarks.afterClimate(marked, map, marks.landTemperature());
		marked.height = input.height;
		map.finishTerrain(marked, x, z);
		return Float.floatToRawIntBits(marked.height);
	}

	@Test
	void cancelledWorkCannotCertifyThePageOrPoisonTheNextRead() {
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 0, (x, z) -> true, new AtomicInteger());
		try {
			var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
			int side = layout.blocks().size();
			var lane = NativePublicationSurvey.nativeLane(terrain, layout);
			assertEquals(4096L + 9L * (side + 4) * (side + 4) + 171_136L, LightPublicationBase.workspaceBytes(side));
			assertTrue(LightPublicationBase.workspaceBytes(side) <= lane.totalBytes() - lane.cacheBytes());
			var base = new LightPublicationBase(terrain, new Marks(), side);
			var page = page(side, -1, 0);
			page.allFinite = true;
			var checks = new AtomicInteger();
			assertThrows(CancellationException.class, () -> base.generate(page, () -> {
				if (checks.incrementAndGet() == 3) throw new CancellationException();
			}));
			assertFalse(page.allFinite);
			page.lightBits = null;
			base.generate(page, CHECK);
			assertTrue(page.allFinite);
			assertEquals(page.values[63], base.sample(-1, 1, CHECK));
			assertFalse(base.lastLight());
		} finally {
			terrain.close();
		}
	}
}
