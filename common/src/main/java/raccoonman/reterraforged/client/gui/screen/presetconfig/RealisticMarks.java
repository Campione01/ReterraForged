package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

/**
 * What a preview frame adds on top of the generated tile when a REALISTIC result is drawn: water, as the share of the water colour
 * each pixel gets (PreviewWaterShade: narrow channels fade as one pixel covers more blocks, wide ones stay and draw wider), and the
 * outline of the computed islands. Computed with the frame, off the client thread.
 */
record RealisticMarks(int size, float[] water, boolean[] owned) {
	// At maximum Fit span, a 256-block pixel can visit at most 2*37^2 lattice nodes and 10^2 index cells
	// per island at spacing 8. Allow that for five islands over the whole frame, plus segment references.
	private static final long FRAME_WORK = 1L << 30;

	// A pixel (x, z) of the frame covers the world square [originX + x * step, originX + (x + 1) * step) and the same along z.
	@Nullable
	static RealisticMarks of(@Nullable FluvialResult result, float originX, float originZ, float step, int size) {
		return of(result, originX, originZ, step, size, () -> true);
	}

	@Nullable
	static RealisticMarks of(@Nullable FluvialResult result, float originX, float originZ, float step, int size, BooleanSupplier current) {
		return of(result, originX, originZ, step, size, current, FRAME_WORK);
	}

	@Nullable
	static RealisticMarks of(@Nullable FluvialResult result, float originX, float originZ, float step, int size, BooleanSupplier current, long budget) {
		Runnable checkCurrent = () -> {
			if (!current.getAsBoolean()) throw new CancellationException("Preview generation superseded");
		};
		checkCurrent.run();
		FluvialOverlay overlay = result == null ? null : result.overlay();
		if (overlay == null) {
			return null;
		}
		if (size < 1 || size > PreviewScale.MAP_SAMPLE_RESOLUTION || !(step > 0) || !Float.isFinite(step)) {
			throw new IllegalArgumentException("Invalid REALISTIC preview frame geometry");
		}
		Work work = new Work(budget);
		FluvialResult.PreviewWater query = result.previewWater(checkCurrent, work::spend);
		float[] water = new float[size * size];
		boolean[] owned = new boolean[size * size];
		for (int z = 0; z < size; z++) {
			float z0 = originZ + z * step;
			for (int x = 0; x < size; x++) {
				checkCurrent.run();
				work.spend(1);
				float x0 = originX + x * step;
				int index = z * size + x;
				owned[index] = overlay.owns(x0 + step * 0.5F, z0 + step * 0.5F);
				int minX = (int) Math.floor(x0), minZ = (int) Math.floor(z0);
				int maxX = Math.max(minX, (int) Math.ceil(x0 + step) - 1), maxZ = Math.max(minZ, (int) Math.ceil(z0 + step) - 1);
				water[index] = query.shade(step, minX, minZ, maxX, maxZ);
			}
		}
		checkCurrent.run();
		return new RealisticMarks(size, water, owned);
	}

	private static final class Work {
		private long remaining;

		private Work(long remaining) {
			this.remaining = remaining;
		}

		private void spend(long cost) {
			if (cost > this.remaining) throw new IllegalStateException("REALISTIC preview water exceeded its frame work budget");
			this.remaining -= cost;
		}
	}

	boolean water(int x, int z) {
		return this.water[z * this.size + x] > 0.0F;
	}

	/** The share of the water colour the pixel gets, from 0 to 1. */
	float waterShade(int x, int z) {
		return this.water[z * this.size + x];
	}

	/** {@code color} with {@code shade} of the water colour mixed in, both as the preview textures store them (ABGR). */
	static int blendWater(int color, float shade) {
		if (!(shade > 0.0F)) return color;
		int water = RenderMode.waterColor();
		if (shade >= 1.0F) return water;
		int out = color & 0xFF000000;
		for (int shift = 0; shift < 24; shift += 8) {
			int a = (color >>> shift) & 0xFF, b = (water >>> shift) & 0xFF;
			out |= Math.round(a + (b - a) * shade) << shift;
		}
		return out;
	}

	/** Whether a computed island owns the pixel; elsewhere RTF's own terrain shows and the previews mark it uncomputed. */
	boolean owned(int x, int z) {
		return this.owned[z * this.size + x];
	}

	boolean anyUncomputed() {
		for (boolean owned : this.owned) {
			if (!owned) return true;
		}
		return false;
	}

	/** Whether the pixel lies on the edge of a computed island: owned, with an unowned neighbour. */
	boolean outline(int x, int z) {
		if (!this.owned[z * this.size + x]) {
			return false;
		}
		return (x > 0 && !this.owned[z * this.size + x - 1])
			|| (x + 1 < this.size && !this.owned[z * this.size + x + 1])
			|| (z > 0 && !this.owned[(z - 1) * this.size + x])
			|| (z + 1 < this.size && !this.owned[(z + 1) * this.size + x]);
	}
}
