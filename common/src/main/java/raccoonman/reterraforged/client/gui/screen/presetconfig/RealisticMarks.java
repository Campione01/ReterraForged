package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

/**
 * What a preview frame adds on top of the generated tile when a REALISTIC result is drawn: water wherever the read layer finds a
 * channel or lake in a pixel's footprint (one pixel covers many blocks at most zooms, and a sample at one point misses narrow
 * rivers), and the outline of the computed islands. Computed with the frame, off the client thread.
 */
record RealisticMarks(int size, boolean[] water, boolean[] owned) {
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
		boolean[] water = new boolean[size * size];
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
				water[index] = query.water(step, minX, minZ, maxX, maxZ);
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
		return this.water[z * this.size + x];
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
