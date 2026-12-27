package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.Humidity;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class FluvialDriverSamplerTest {
	private static final int STEP = ClimateRunoffControls.STEP;

	@Test
	void tiledDriversAndLiveApronPreserveNativeSamplesControlsAndBothHashes() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		preset.world().properties.oceanDepth = 160;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42,
			TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
		try {
			var map = context.generator.getHeightmap();
			var batch = new FluvialDriverSampler.Batch(map);
			assertThrows(IllegalArgumentException.class,
				() -> batch.grid(0, 0, STEP, 17, 1, 0, 17, new float[17], new float[17], null));
			// Both extents end between control sites. Include negative origins and two clipped tile edges.
			verify(map, batch, new PreparationLattice(-5952, -3072, 12, 866, 731, true));
			batch.reset();
			verify(map, batch, new PreparationLattice(14976, 14016, 16, 643, 543, true));
			batch.reset();
		} finally {
			context.close();
		}
	}

	@Test
	void riversOfManagedBiomesGetTheRainOfTheirBelt() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.BIOME_MANAGEMENT);
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42,
			TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
		try {
			var map = context.generator.getHeightmap();
			// The solver gives a desert 0.035 to 0.065 and a savanna 0.23 to 0.52. Hills change that by 18 percent at most.
			float desert = runoffInside(map, sample -> sample.temperature() == Temperature.LEVEL_4.mid());
			assertTrue(desert < 0.075F, "runoff of the hot and dry belt: " + desert);
			float savanna = runoffInside(map, sample -> sample.temperature() == Temperature.LEVEL_3.mid() && sample.moisture() <= Humidity.LEVEL_2.mid());
			assertTrue(savanna > 0.18F && savanna < 0.45F, "runoff of the open warm belt: " + savanna);
		} finally {
			context.close();
		}
	}

	/** The solver's runoff at the first place around which this climate fills everything its rain is gathered from. */
	private static float runoffInside(Heightmap map, Predicate<FluvialDriverSampler.Sample> climate) {
		var cell = new Cell();
		var sample = new FluvialDriverSampler.Sample();
		int radius = 5 * STEP, side = 100 * STEP;
		for (int z = -side; z <= side; z += 8 * STEP) {
			search:
			for (int x = -side; x <= side; x += 8 * STEP) {
				for (int dz = -radius; dz <= radius; dz += STEP) {
					for (int dx = -radius; dx <= radius; dx += STEP) {
						FluvialDriverSampler.sample(map, cell, x + dx, z + dz, sample);
						if (!climate.test(sample)) continue search;
					}
				}
				return FluvialDriverSampler.climateRunoff(map, new PreparationLattice(x - 2 * STEP, z - 2 * STEP, STEP, 5, 5, true), 42,
					ArtifactFingerprint.hashUtf8("runoff by belt"), SolveControl.NONE).weightAt(x, z);
			}
		}
		throw new AssertionError("No such climate within " + side + " blocks");
	}

	private static void verify(Heightmap map, FluvialDriverSampler.Batch batch, PreparationLattice grid) {
		int width = (grid.maxX() - grid.originX()) / STEP + 1;
		int height = (grid.maxZ() - grid.originZ()) / STEP + 1;
		var staged = LatticeClimateSamples.forLattice(grid, width, height);
		assertNotNull(staged);
		var bounds = ClimateRunoffControls.ControlBounds.enclosing(grid.originX(), grid.originZ(),
			grid.spacing(), grid.width(), grid.height());
		assertTrue(FluvialDriverSampler.Batch.apronSlots(grid, bounds.withApron(), staged) > 0);
		float[] erodibility = new float[width * height], rain = new float[width * height];
		for (int row = 0; row < height; row += 16) {
			for (int col = 0; col < width; col += 16) {
				batch.grid(grid.originX() + col * STEP, grid.originZ() + row * STEP, STEP,
					Math.min(16, width - col), Math.min(16, height - row), row * width + col, width,
					erodibility, rain, staged);
			}
		}
		var sample = new FluvialDriverSampler.Sample();
		var cell = new Cell();
		for (int k = 0; k < width * height; k++) {
			int x = grid.originX() + k % width * STEP, z = grid.originZ() + k / width * STEP;
			FluvialDriverSampler.sample(map, cell, x, z, sample);
			sameBits(Drivers.erodibility(sample.terrainClass()), erodibility[k]);
			sameBits(Drivers.rain(sample.moisture(), Drivers.MOISTURE_LOW, Drivers.MOISTURE_HIGH), rain[k]);
			sameBits(sample.temperature(), staged.erodibility[k * 4]);
			sameBits(sample.moisture(), staged.erodibility[k * 4 + 1]);
			sameBits(sample.terrainHeight() * map.levels().worldHeight - map.levels().waterY, staged.erodibility[k * 4 + 2]);
			sameBits(ClimateRunoffControls.Biome.valueOf(cell.biome.name()).ordinal(), staged.erodibility[k * 4 + 3]);
		}
		var key = ArtifactFingerprint.hashUtf8("native batch runoff parity");
		var reference = FluvialDriverSampler.climateRunoff(map, grid, 42, key, SolveControl.NONE);
		var probe = new Probe();
		var actual = FluvialDriverSampler.climateRunoff(map, grid, 42, key, probe, staged);
		assertTrue(probe.leaves.get() > 0, "Live runoff must dispatch to shared workers");
		for (int row = 0; row < bounds.height(); row++) {
			for (int col = 0; col < bounds.width(); col++) {
				int x = bounds.originX() + col * STEP, z = bounds.originZ() + row * STEP;
				sameBits(reference.weightAt(x, z), actual.weightAt(x, z));
			}
		}
		var expected = reference.sample(grid.originX(), grid.originZ(), grid.spacing(), grid.width(), grid.height(), SolveControl.NONE);
		var sampled = actual.sample(grid.originX(), grid.originZ(), grid.spacing(), grid.width(), grid.height(), SolveControl.NONE);
		assertEquals(expected.receipt(), sampled.receipt());
		for (int i = 0; i < grid.nodes(); i++) sameBits(expected.weight(i), sampled.weight(i));

		// A recomputation of every point would also match the oracle. Prove a staged point reached the hash.
		int at = (width + 1) * 4;
		float before = staged.erodibility[at];
		try {
			staged.erodibility[at] = Math.nextUp(before);
			var changed = FluvialDriverSampler.climateRunoff(map, grid, 42, key, probe, staged);
			var receipt = changed.sample(grid.originX(), grid.originZ(), grid.spacing(), 1, 1, SolveControl.NONE).receipt();
			assertNotEquals(expected.receipt().controlSha256(), receipt.controlSha256());
		} finally {
			staged.erodibility[at] = before;
		}
	}

	private static void sameBits(float expected, float actual) {
		assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(actual));
	}

	private static final class Probe implements LiveSolveControl {
		private final Thread coordinator = Thread.currentThread();
		private final AtomicInteger leaves = new AtomicInteger();

		@Override public int checkpoint(boolean await) {
			if (await) assertSame(this.coordinator, Thread.currentThread());
			if (HydrologyWorkers.isWorker()) this.leaves.incrementAndGet();
			return 4;
		}

		@Override public int threadPriority() { return this.coordinator.getPriority(); }
		@Override public boolean cancelled() { return false; }
		@Override public void progress(String stage, double fraction) { assertSame(this.coordinator, Thread.currentThread()); }
	}
}
