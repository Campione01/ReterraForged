package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;

/**
 * What a preview frame adds on top of the generated tile when a REALISTIC result is drawn: water, as the share of the water colour
 * each pixel gets (PreviewWaterShade: narrow channels fade as one pixel covers more blocks, wide ones stay and draw wider), and the
 * outline of the computed islands. Computed with the frame, off the client thread, in column strips read in parallel.
 */
record RealisticMarks(int size, float[] water, boolean[] owned) {
	// At maximum Fit span, a 256-block pixel can visit at most 2*37^2 lattice nodes and 10^2 index cells
	// per island at spacing 8. Allow that for five islands over the whole frame, plus segment references.
	private static final long FRAME_WORK = 1L << 30;
	// Column strips of one frame. Walking the rows together, they decode the raster tiles of one row of tiles side by side, instead
	// of one after another, and keep no more of them in use than one pass does.
	private static final int STRIPS = ReadyPreviewRefiner.PARALLELISM;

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
		FluvialOverlay overlay = overlay(result, step, size, current);
		if (overlay == null) {
			return null;
		}
		float[] water = new float[size * size];
		boolean[] owned = new boolean[size * size];
		strip(result, overlay, view(originX, originZ, step, size), 0, size, current, new Work(budget), water, owned);
		checkCurrent(current);
		return new RealisticMarks(size, water, owned);
	}

	/**
	 * The marks {@link #of} gives, computed in column strips on {@code workers}. Each strip reads through its own water query; the
	 * strips share one work budget, so a frame fails over the same total work as in one pass.
	 */
	static CompletableFuture<RealisticMarks> async(@Nullable FluvialResult result, ReadyPreviewBase.Viewport view, BooleanSupplier current, Executor workers) {
		return async(result, view, current, workers, STRIPS, FRAME_WORK);
	}

	static CompletableFuture<RealisticMarks> async(@Nullable FluvialResult result, float originX, float originZ, float step, int size,
		BooleanSupplier current, Executor workers, int strips, long budget) {
		return async(result, view(originX, originZ, step, size), current, workers, strips, budget);
	}

	private static CompletableFuture<RealisticMarks> async(@Nullable FluvialResult result, ReadyPreviewBase.Viewport view, BooleanSupplier current, Executor workers,
		int strips, long budget) {
		float step = view.step();
		int size = view.columns();
		FluvialOverlay overlay;
		try {
			overlay = overlay(result, step, size, current);
		} catch (RuntimeException failure) {
			return CompletableFuture.failedFuture(failure);
		}
		if (overlay == null) {
			return CompletableFuture.completedFuture(null);
		}
		float[] water = new float[size * size];
		boolean[] owned = new boolean[size * size];
		Work work = new Work(budget);
		int count = Math.max(1, Math.min(strips, size));
		CompletableFuture<?>[] parts = new CompletableFuture<?>[count];
		for (int part = 0; part < count; part++) {
			int from = part * size / count, to = (part + 1) * size / count;
			parts[part] = CompletableFuture.runAsync(() -> strip(result, overlay, view, from, to, current, work, water, owned), workers);
		}
		return CompletableFuture.allOf(parts).thenApply(done -> {
			checkCurrent(current);
			return new RealisticMarks(size, water, owned);
		});
	}

	// A frame by the corner of its first pixel, whose sample is the pixel's middle.
	private static ReadyPreviewBase.Viewport view(float originX, float originZ, float step, int size) {
		return new ReadyPreviewBase.Viewport(originX + step * 0.5F, originZ + step * 0.5F, step, size, size);
	}

	// The result's overlay, or null when it has none; checks the frame is still wanted and its geometry first.
	@Nullable
	private static FluvialOverlay overlay(@Nullable FluvialResult result, float step, int size, BooleanSupplier current) {
		checkCurrent(current);
		FluvialOverlay overlay = result == null ? null : result.overlay();
		if (overlay == null) {
			return null;
		}
		if (size < 1 || size > PreviewScale.MAP_SAMPLE_RESOLUTION || !(step > 0) || !Float.isFinite(step)) {
			throw new IllegalArgumentException("Invalid REALISTIC preview frame geometry");
		}
		return overlay;
	}

	// Columns [fromColumn, toColumn) of the frame, row by row, through a water query of their own.
	private static void strip(FluvialResult result, FluvialOverlay overlay, ReadyPreviewBase.Viewport view, int fromColumn, int toColumn, BooleanSupplier current,
		Work work, float[] water, boolean[] owned) {
		Runnable checkCurrent = () -> checkCurrent(current);
		FluvialResult.PreviewWater query = result.previewWater(checkCurrent, work::spend);
		float step = view.step();
		int size = view.columns();
		for (int z = 0; z < size; z++) {
			float sampleZ = view.sampleZ(z);
			double z0 = sampleZ - step * 0.5D;
			for (int x = fromColumn; x < toColumn; x++) {
				checkCurrent.run();
				work.spend(1);
				float sampleX = view.sampleX(x);
				double x0 = sampleX - step * 0.5D;
				int index = z * size + x;
				owned[index] = overlay.owns(sampleX, sampleZ);
				int minX = (int) Math.floor(x0), minZ = (int) Math.floor(z0);
				int maxX = Math.max(minX, (int) Math.ceil(x0 + step) - 1), maxZ = Math.max(minZ, (int) Math.ceil(z0 + step) - 1);
				water[index] = query.shade(step, minX, minZ, maxX, maxZ);
			}
		}
	}

	private static void checkCurrent(BooleanSupplier current) {
		if (!current.getAsBoolean()) throw new CancellationException("Preview generation superseded");
	}

	// The frame's work budget, which the strips of one frame spend together.
	private static final class Work {
		private final AtomicLong remaining;

		private Work(long remaining) {
			this.remaining = new AtomicLong(remaining);
		}

		private void spend(long cost) {
			if (this.remaining.addAndGet(-cost) < 0) throw new IllegalStateException("REALISTIC preview water exceeded its frame work budget");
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
