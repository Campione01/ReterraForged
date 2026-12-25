package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Erosion;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.FilteredTerrainSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class TerrainBlockSourceTest {
	@Test
	void frameIsExactRowMajorWithinTheNearestNodeOwnershipMask() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		try {
			var original = context.generator.getHeightmap();
			var columns = new AtomicInteger();
			var heightmap = new Heightmap((cell, x, z) -> {
				columns.incrementAndGet();
				cell.height = terrainHeight((int) x, (int) z);
			}, (cell, x, z) -> {}, original.continent(), original.climate(), original.levels(), original.controlPoints(),
				1.0F, original.beachNoise(), original.fakeWaterBiomeResolver());
			var lattice = new PreparationLattice(-13, 7, 4, 3, 3, true);
			byte land = HydrologyInput.LAND, ocean = HydrologyInput.OCEAN, outside = HydrologyInput.OUTSIDE;
			byte[] kinds = {land, outside, land, ocean, land, ocean, outside, land, land};
			byte[] owned = {1, 1, 0, 1, 1, 0, 1, 0, 1};
			var sampled = new LatticeSampler.Sampled(new float[9], kinds, owned, new float[9], new float[9], new long[0], 5, 62.0F, 96);
			boolean[][] available = {{true, false, false}, {true, true, false}, {false, false, true}};
			// Start one block before each lattice origin. Halfway ties advance to the next node.
			int[] nearest = {-1, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, -1, -1, -1, -1, -1, -1};
			int edge = nearest.length, x0 = -14, z0 = 6;
			float[] frame = new float[edge * edge + 2];
			Arrays.fill(frame, -1.0F);
			List<Thread> workers = new ArrayList<>();
			var cancelled = new AtomicBoolean();
			var control = new SolveControl() {
				@Override public boolean cancelled() { return cancelled.get(); }
				@Override public void progress(String stage, double fraction) {}
			};
			try (var source = new TerrainBlockSource(heightmap, lattice, sampled, 4, control, task -> {
				var thread = new Thread(task, "terrain-block-source-test");
				thread.setDaemon(true);
				workers.add(thread);
				return thread;
			})) {
				assertEquals(0, columns.get(), "construction leaves all columns unsampled");
				assertThrows(IllegalArgumentException.class, () -> source.loadFrame(x0, z0, edge, new float[edge * edge - 1]));
				source.loadFrame(x0, z0, edge, frame);
				int frameColumns = columns.get();
				int finite = 0;
				for (int z = 0; z < edge; z++) {
					for (int x = 0; x < edge; x++) {
						int i = nearest[x], j = nearest[z];
						boolean present = i >= 0 && j >= 0 && available[j][i];
						if (present) finite++;
						float raw = present ? terrainHeight(x0 + x, z0 + z) * 96 : Float.NaN;
						int expected = Float.floatToRawIntBits(raw);
						assertEquals(expected, Float.floatToRawIntBits(frame[z * edge + x]), "frame at " + x + "," + z);
						assertEquals(expected, Float.floatToRawIntBits(source.height(x0 + x, z0 + z)), "point at " + x + "," + z);
					}
				}
				assertEquals(finite, frameColumns, "the frame samples only in-mask columns");
				assertEquals(-1.0F, frame[edge * edge]);
				assertEquals(-1.0F, frame[edge * edge + 1]);

				float[] first = frame.clone();
				int beforeRepeat = columns.get();
				Arrays.fill(frame, 123.0F);
				cancelled.set(true);
				assertThrows(CancellationException.class, () -> source.loadFrame(x0, z0, edge, frame));
				cancelled.set(false);
				source.loadFrame(x0, z0, edge, frame);
				assertEquals(beforeRepeat, columns.get(), "same frame needs no new terrain evaluations");
				for (int i = 0; i < edge * edge; i++) {
					assertEquals(Float.floatToRawIntBits(first[i]), Float.floatToRawIntBits(frame[i]));
				}
				assertEquals(123.0F, frame[edge * edge]);
				assertEquals(123.0F, frame[edge * edge + 1]);

				source.loadFrame(x0, z0, edge - 1, frame);
				assertTrue(columns.get() > beforeRepeat, "a different edge describes a different frame");
				int beforeSmallHit = columns.get();
				Arrays.fill(frame, 123.0F);
				source.loadFrame(x0, z0, edge - 1, frame);
				assertEquals(beforeSmallHit, columns.get(), "the smaller frame is also cached");
				assertEquals(123.0F, frame[(edge - 1) * (edge - 1)]);
				for (int z = 0; z < edge - 1; z++) {
					for (int x = 0; x < edge - 1; x++) {
						assertEquals(Float.floatToRawIntBits(first[z * edge + x]),
							Float.floatToRawIntBits(frame[z * (edge - 1) + x]));
					}
				}

				source.loadFrame(x0, z0, edge, frame);
				assertEquals(beforeSmallHit, columns.get(), "the smaller frame did not replace the larger one");
				for (int i = 0; i < edge * edge; i++) {
					assertEquals(Float.floatToRawIntBits(first[i]), Float.floatToRawIntBits(frame[i]));
				}
			}
			assertFalse(workers.isEmpty(), "multiple row bands use solve workers");
			assertFalse(workers.stream().anyMatch(Thread::isAlive), "closing drains all frame workers");
			int beforeNewSource = columns.get();
			try (var source = new TerrainBlockSource(heightmap, lattice, sampled, 1, SolveControl.NONE, Thread::new)) {
				source.loadFrame(x0, z0, edge, frame);
				assertTrue(columns.get() > beforeNewSource, "a new solve has a fresh frame cache");
			}
		} finally {
			context.close();
		}
	}

	@Test
	void filteredFrameReusesDensePhacelleTilesInsteadOfRecomputingEverySparseHalo() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42L, 3, 0, 2, null);
		try {
			Heightmap original = context.generator.getHeightmap();
			var rawSamples = new AtomicInteger();
			var filtered = new FilteredTerrainSampler(preset.filters(), original.levels(), 42L, (cell, x, z) -> {
				rawSamples.incrementAndGet();
				original.applyRawTerrainForFilters(cell, x, z);
			});
			var heightmap = new Heightmap(original.terrain(), original.region(), original.continent(), original.climate(),
				original.levels(), original.controlPoints(), original.terrainFrequency(), original.beachNoise(),
				original.fakeWaterBiomeResolver(), original.skipsIslandRivers(), original.shoreDepth(), original.unclampedSeabed(),
				original.coastalProfile(), filtered);
			int edge = 10, units = original.levels().worldHeight;
			var lattice = new PreparationLattice(0, 0, 4, 3, 3, true);
			byte[] kinds = new byte[9], owned = new byte[9];
			Arrays.fill(kinds, HydrologyInput.LAND);
			Arrays.fill(owned, (byte) 1);
			var sampled = new LatticeSampler.Sampled(new float[9], kinds, owned, new float[9], new float[9],
				new long[0], 9, original.levels().water * units, units);
			float[] frame = new float[edge * edge];
			try (var source = new TerrainBlockSource(heightmap, lattice, sampled, 4, SolveControl.NONE, Thread::new)) {
				source.loadFrame(0, 0, edge, frame);
			}
			int padded = 32 + 2 * Erosion.requiredRadius(preset.filters());
			assertTrue(rawSamples.get() <= 2 * padded * padded,
				"one block frame reuses one cached dense tile; raw terrain samples=" + rawSamples.get());
			for (float value : frame) assertTrue(Float.isFinite(value), "the frame contains finite filtered land heights");
		} finally {
			context.close();
		}
	}

	@Test
	void coastalPointAndFrameMatchFullTerrainHeights() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		preset.island().generationMode = IslandGenerationMode.ENHANCED;
		preset.world().properties.shoreProfile = ShoreProfileMode.COASTAL;
		preset.world().properties.seabedMode = SeabedMode.UNCLAMPED;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), -39796458, 3, 1, 2, null);
		try {
			var map = context.generator.getHeightmap();
			assertNotNull(map.coastalProfile());
			int x0 = 52796, z0 = -42692, edge = 11, units = map.levels().worldHeight;
			var lattice = new PreparationLattice(x0, z0, 4, 3, 3, true);
			byte[] kinds = new byte[9], owned = new byte[9];
			Arrays.fill(kinds, HydrologyInput.OCEAN);
			Arrays.fill(owned, (byte) 1);
			var sampled = new LatticeSampler.Sampled(new float[9], kinds, owned, new float[9], new float[9],
				new long[0], 9, map.levels().water * units, units);
			float[] frame = new float[edge * edge];
			Cell full = new Cell();
			try (var source = new TerrainBlockSource(map, lattice, sampled, 4, SolveControl.NONE, Thread::new)) {
				source.loadFrame(x0, z0, edge, frame);
				for (int z = 0; z < edge; z++) {
					for (int x = 0; x < edge; x++) {
						float raw = Float.NaN;
						if (x < 10 && z < 10) {
							map.applyTerrain(full.reset(), x0 + x, z0 + z);
							raw = full.height * units;
						}
						int expected = Float.floatToRawIntBits(raw);
						assertEquals(expected, Float.floatToRawIntBits(frame[z * edge + x]));
						assertEquals(expected, Float.floatToRawIntBits(source.height(x0 + x, z0 + z)));
					}
				}
			}
		} finally {
			context.close();
		}
	}

	private static float terrainHeight(int x, int z) {
		return (120 + 3 * x - 5 * z) / 1024.0F;
	}
}
