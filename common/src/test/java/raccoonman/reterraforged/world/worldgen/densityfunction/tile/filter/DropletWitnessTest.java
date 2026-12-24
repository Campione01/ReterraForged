package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import static java.lang.Float.floatToRawIntBits;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import static raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileFilterWitness.field;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;

class DropletWitnessTest {
	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	private static GeneratorContext terrain() {
		var preset = TestContexts.preset();
		preset.filters().erosion = new FilterSettings.Erosion(31, 23, 0.73F, 1.07F, 0.34F, 0.0F);
		return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 1, 0, 1, null);
	}

	private static DropletWitness.Copy ripple(boolean masked) {
		var grid = new DropletWitness.Copy(Size.blocks(1, 0));
		for (int z = 0; z < 32; z++) {
			for (int x = 0; x < 32; x++) {
				Cell cell = grid.getCellRaw(x, z);
				cell.height = 0.5F + (17 * x + 29 * z + 3 * x * z) % 71 / 512.0F;
				cell.terrain = TerrainType.FLATS;
				cell.erosionMask = masked;
			}
		}
		return grid;
	}

	@Test
	void zeroRateStillDepositsUphillAndMaskedBrushesStillCarrySediment() {
		var context = terrain();
		try {
			var packed = PackedErosion.factory(context, null).apply(32);
			for (boolean masked : new boolean[]{false, true}) {
				var original = ripple(masked);
				var expected = ripple(masked);
				var actual = ripple(masked);
				var trace = new DropletWitness.Trace(original.getBlockSize(), 31, 23);
				trace.start(expected, false);
				Erosion.factory(context).apply(32).apply(expected, 31, trace);
				trace.start(actual, true);
				packed.apply(actual, 31, trace);
				trace.finish();
				// With every write masked, removing even the transport would leave
				// the same final grid. Only the in-flight sediment witnesses the error.
				assertTrue(trace.uphill() > 0, "drops must surrender a positive load going uphill");
				boolean deposited = false;
				for (int i = 0; i < actual.getBacking().length; i++) {
					var a = (masked ? original : expected).getBacking()[i];
					var b = actual.getBacking()[i];
					assertEquals(floatToRawIntBits(a.height), floatToRawIntBits(b.height));
					assertEquals(floatToRawIntBits(a.heightErosion), floatToRawIntBits(b.heightErosion));
					assertEquals(floatToRawIntBits(a.sediment), floatToRawIntBits(b.sediment));
					deposited |= b.sediment > 0;
				}
				assertEquals(!masked, deposited);
			}
		} finally {
			context.close();
		}
	}

	@Test
	void smoothingSeesThePreviousWriteWithinTheSameRow() {
		var grid = new DropletWitness.Copy(Size.blocks(1, 0));
		grid.getCellRaw(4, 4).height = 1;
		var smoothing = new Smoothing(1.5F, 0.5F, height -> 1.0F);
		smoothing.apply(grid, 0, 0, 1);
		// No direct support at x=6. With double buffering the first pass leaves zero.
		float reached = grid.getCellRaw(6, 4).height;
		assertTrue(reached > 0);
		smoothing.apply(grid, 0, 0, 1);
		assertTrue(grid.getCellRaw(6, 4).height > reached);
	}

	@Test
	void reversingOnlyBrushTraversalBreaksTheOrderedTrace() throws ReflectiveOperationException {
		var context = terrain();
		try {
			var expected = ripple(false);
			var actual = ripple(false);
			var trace = new DropletWitness.Trace(expected.getBlockSize(), 31, 23);
			trace.start(expected, false);
			Erosion.factory(context).apply(32).apply(expected, 31, trace);
			var packed = PackedErosion.factory(context, null).apply(32);
			packed.apply(actual, 0, 0, 0);
			// Mutate this private instance only. Each weight stays paired with its offset.
			Object scratch = ((AtomicReference<?>) field(packed, "spare")).get();
			for (Object brush : (Object[]) field(scratch, "brushes")) {
				int[] offsets = (int[]) field(brush, "offsets");
				float[] weights = (float[]) field(brush, "weights");
				for (int i = 0, j = offsets.length - 1; i < j; i++, j--) {
					int offset = offsets[i];
					offsets[i] = offsets[j];
					offsets[j] = offset;
					float weight = weights[i];
					weights[i] = weights[j];
					weights[j] = weight;
				}
			}
			trace.start(actual, true);
			var difference = assertThrows(AssertionError.class, () -> packed.apply(actual, 31, trace));
			assertTrue(difference.getMessage().contains("sediment"), difference::getMessage);
			System.out.println("REVERSE_BRUSH " + difference.getMessage());
		} finally {
			context.close();
		}
	}
}
