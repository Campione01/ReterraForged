package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** A physical-pixel overlay for the visible biome in either preview. All colours in the buffers are ABGR. */
final class AtlasGold {
	private static final int GOLD = ink(0xF4CF5B), DIM = ink(0xE4BA44), BRIGHT = ink(0xFFE484);
	private static final int IVORY = ink(0xFFF9E6), ICE = ink(0xA8DCF5);
	private static final int RIBBON = ink(0xFFF3B8), SNOW = ink(0xB4E4FF);
	private static final int SHADOW = ink(0x140E06);
	private static final double OPACITY = 0xB8 / 255.0D;
	private static final long PERIOD = 2400L;

	private AtlasGold() {
	}

	@FunctionalInterface
	interface PixelSource {
		/** Zero protects a pixel. Alpha 255 selects it, alpha 1 allows only the outer shadow. */
		int pixel(int x, int y);
	}

	static int[] overlay(int width, int height, int guiScale, PixelSource pixels, long millis, BooleanSupplier current) {
		return overlay(new int[area(width, height)], width, height, guiScale, pixels, millis, current);
	}

	/** The worker owns the target until the entire pass succeeds. A superseded pass never reaches the texture. */
	static int[] overlay(int[] output, int width, int height, int guiScale, PixelSource pixels, long millis, BooleanSupplier current) {
		int area = area(width, height);
		if (output.length < area) throw new IllegalArgumentException("Atlas overlay buffer too small");
		check(current);
		Arrays.fill(output, area, output.length, 0);
		if (area == 0) return output;
		int goldPx = Math.max(1, Math.round(guiScale * 0.5F));
		long wide = 2L * goldPx + 2;
		int[] top = new int[width], bottom = new int[width];
		int[] gold = new int[width + height - 1];
		double[] sheen = new double[gold.length];
		wave(gold, sheen, Math.max(1, guiScale), millis);

		// Only the first 'wide' rows of a run can affect its classification. Read each source pixel once.
		int loaded = 0;
		for (int y = 0; y < height; y++) {
			while (loaded < height && loaded - y < wide) {
				check(current);
				int row = loaded * width;
				for (int x = 0; x < width; x++) output[row + x] = pixels.pixel(x, loaded);
				loaded++;
			}
			check(current);
			int row = y * width;
			for (int x = 0; x < width;) {
				if (!selected(output[row + x])) {
					x++;
					continue;
				}
				int left = x, right = x + 1;
				while (right < width && selected(output[row + right])) right++;
				for (; x < right; x++) {
					if (bottom[x] <= y) {
						top[x] = y;
						bottom[x] = y + 1;
					}
					while (bottom[x] < loaded && selected(output[bottom[x] * width + x])) bottom[x]++;
					int span = Math.min(right - left, bottom[x] - top[x]);
					int at = row + x, base = output[at];
					double glint = sheen[x + y];
					if (span < 3) {
						output[at] = mix(base, snow(base) ? SNOW : RIBBON, 0.14D + 0.10D * glint);
						continue;
					}
					boolean full = span >= wide;
					boolean edge = full ? x - left < goldPx || right - x <= goldPx || y - top[x] < goldPx || bottom[x] - y <= goldPx
						: x == left || y == top[x];
					double light = full ? 0.06D + 0.12D * glint : 0.08D + 0.10D * glint;
					output[at] = edge ? gold[x + y] : mix(base, snow(base) ? ICE : IVORY, light);
					if (x == left && x > 0) shadow(output, at - 1);
					if (y == top[x] && y > 0) shadow(output, at - width);
					if (full && x + 1 == right && right < width) shadow(output, at + 1);
					if (full && y + 1 == bottom[x] && bottom[x] < height) shadow(output, at + width);
				}
			}
			// Only the next row can still cast a shadow on this one.
			if (y > 0) finish(output, row - width, row);
		}
		finish(output, area - width, area);
		check(current);
		return output;
	}

	private static int area(int width, int height) {
		if (width < 0 || height < 0) throw new IllegalArgumentException("Negative Atlas dimensions");
		return Math.multiplyExact(width, height);
	}

	private static void wave(int[] gold, double[] sheen, int scale, long millis) {
		double phase = Math.floorMod(millis, PERIOD) * (2.0D * Math.PI / PERIOD);
		for (int i = 0; i < gold.length; i++) {
			double diagonal = i * Math.PI / (64.0D * scale);
			double pulse = Math.sin(phase - 0.12D * Math.sin(diagonal));
			gold[i] = mix(GOLD, pulse < 0 ? DIM : BRIGHT, Math.abs(pulse));
			double light = Math.sin(diagonal - phase);
			sheen[i] = light * light;
		}
	}

	private static boolean selected(int color) {
		return color >>> 24 == 255;
	}

	// Alpha 2 marks an outer pixel once, even where several edges meet. It must never extend a selected run.
	private static void shadow(int[] pixels, int at) {
		if (pixels[at] >>> 24 == 1) pixels[at] = 0x02000000 | pixels[at] & 0x00FFFFFF;
	}

	private static void finish(int[] pixels, int from, int to) {
		for (int i = from; i < to; i++) {
			int color = pixels[i];
			if (color >>> 24 == 1) pixels[i] = 0;
			else if (color >>> 24 == 2) pixels[i] = mix(color, SHADOW, OPACITY);
		}
	}

	private static boolean snow(int color) {
		return 299 * (color & 255) + 587 * (color >>> 8 & 255) + 114 * (color >>> 16 & 255) > 205_000;
	}

	private static int ink(int rgb) {
		return Integer.reverseBytes(rgb << 8 | 255);
	}

	private static int mix(int base, int ink, double amount) {
		int color = 0xFF000000;
		for (int shift = 0; shift < 24; shift += 8) {
			int from = base >>> shift & 255, to = ink >>> shift & 255;
			color |= (int) (from + (to - from) * amount + 0.5D) << shift;
		}
		return color;
	}

	private static void check(BooleanSupplier current) {
		if (!current.getAsBoolean()) throw new CancellationException("Atlas hover superseded");
	}
}
