package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Smoothing;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativePublicationSurvey.Page;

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
	void cancelledWorkCannotCertifyThePageOrPoisonTheNextRead() {
		var terrain = CanonicalWorldFixture.context(TestContexts.preset(), 0, (x, z) -> true, new AtomicInteger());
		try {
			var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
			int side = layout.blocks().size();
			var lane = NativePublicationSurvey.nativeLane(terrain, layout);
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
