package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntFunction;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.util.FastRandom;

/** Same drop order as Erosion, with one terrain-strength lookup per cell. */
public final class PackedErosion implements Filter {
	private static final Modifier UNIT_HEIGHT = height -> 1.0F;
	private final int seed;
	private final FilterSettings.Erosion settings;
	private final Modifier range;
	private final int side;
	@Nullable private final Runnable checkCancelled;
	private final AtomicReference<Drops> spare = new AtomicReference<>();

	public static IntFunction<PackedErosion> factory(GeneratorContext context, @Nullable Runnable checkCancelled) {
		// Match Erosion.Factory's snapshot and seed before mixing each iteration and chunk.
		int seed = context.seed.root() + 12_768;
		var settings = context.preset.filters().erosion.copy();
		var range = Modifier.range(context.levels.ground, context.levels.ground(15));
		return side -> new PackedErosion(seed, settings, range, side, checkCancelled);
	}

	private PackedErosion(int seed, FilterSettings.Erosion settings, Modifier range, int side, @Nullable Runnable checkCancelled) {
		this.seed = seed;
		this.settings = settings;
		this.range = range;
		this.side = side;
		this.checkCancelled = checkCancelled;
	}

	@Override
	public void apply(Filterable map, int regionX, int regionZ, int iterations) {
		if (this.side < 16 || this.settings.dropletLifetime <= 0) return;
		// Concurrent tiles never wait for or share mutable cells. Retain just one idle
		// workspace per cached size. The next borrow overwrites every lane before use.
		Drops drops = this.spare.getAndSet(null);
		if (drops == null) drops = new Drops(this.side);
		try {
			drops.apply(map, iterations, this.checkCancelled);
		} finally {
			this.spare.compareAndSet(null, drops);
		}
	}

	private record Brush(int[] offsets, float[] weights) {}

	// The native lane already reserves both brush arrays per padded cell. Instead keep 17 bytes
	// per cell, one byte per axis position and 49 shared brush shapes, even on the smallest tile.
	private final class Drops {
		private static final int RADIUS = 4;
		private static final int REACH = RADIUS - 1;
		private static final int WIDTH = REACH * 2 + 1;
		private final int side;
		private final float[] height, erosion, deposit, strength;
		private final boolean[] masked;
		private final byte[] axis;
		private final Brush[] brushes = new Brush[WIDTH * WIDTH];

		Drops(int side) {
			this.side = side;
			int area = side * side;
			this.height = new float[area];
			this.erosion = new float[area];
			this.deposit = new float[area];
			this.strength = new float[area];
			this.masked = new boolean[area];
			this.axis = new byte[side];
			for (int i = 0; i < side; i++) {
				// The middle class has the full reach on both sides. The others clip at one edge.
				this.axis[i] = (byte) (REACH + Math.min(i, REACH) - Math.min(side - 1 - i, REACH));
			}
			int[] offsets = new int[WIDTH * WIDTH];
			float[] weights = new float[WIDTH * WIDTH];
			for (int z = 0; z < WIDTH; z++) {
				for (int x = 0; x < WIDTH; x++) {
					this.brushes[z * WIDTH + x] = this.brush(x, z, offsets, weights);
				}
			}
		}

		private Brush brush(int centerX, int centerZ, int[] offsets, float[] weights) {
			// Clipping on this small square yields exactly the surviving offsets in Erosion's
			// row order. Normalize each clipped shape with its own float sum.
			int count = 0;
			float sum = 0;
			for (int z = 0; z < WIDTH; z++) {
				int dz = z - centerZ;
				for (int x = 0; x < WIDTH; x++) {
					int dx = x - centerX;
					int squared = dx * dx + dz * dz;
					if (squared >= RADIUS * RADIUS) continue;
					offsets[count] = dz * this.side + dx;
					weights[count] = 1.0F - (float) Math.sqrt(squared) / RADIUS;
					sum += weights[count++];
				}
			}
			for (int i = 0; i < count; i++) weights[i] /= sum;
			return new Brush(Arrays.copyOf(offsets, count), Arrays.copyOf(weights, count));
		}

		void apply(Filterable map, int iterations, @Nullable Runnable checkCancelled) {
			Cell[] cells = map.getBacking();
			for (int i = 0; i < this.height.length; i++) {
				Cell cell = cells[i];
				this.height[i] = cell.height;
				this.erosion[i] = cell.heightErosion;
				this.deposit[i] = cell.sediment;
				this.masked[i] = cell.erosionMask;
				// Only terrain and river strength are constant. The height factor changes per visit.
				this.strength[i] = cell.erosionMask ? 0.0F : UNIT_HEIGHT.modify(cell, 1.0F);
			}
			int border = map.getBlockSize().border() >> 4;
			int chunkX = (map.getBlockX() >> 4) - border;
			int chunkZ = (map.getBlockZ() >> 4) - border;
			int chunks = this.side >> 4;
			float maxPos = this.side - 2;
			var random = new FastRandom(PackedErosion.this.seed);
			for (int i = 0; i < iterations; i++) {
				long iterationSeed = NoiseUtil.seed(PackedErosion.this.seed, i);
				for (int z = 0; z < chunks; z++) {
					if (checkCancelled != null) checkCancelled.run();
					for (int x = 0; x < chunks; x++) {
						random.seed(NoiseUtil.seed(chunkX + x, chunkZ + z), iterationSeed);
						float px = NoiseUtil.clamp((float) ((x << 4) + random.nextInt(16)), 1.0F, maxPos);
						float pz = NoiseUtil.clamp((float) ((z << 4) + random.nextInt(16)), 1.0F, maxPos);
						this.drop(px, pz);
					}
				}
			}
			for (int i = 0; i < this.height.length; i++) {
				Cell cell = cells[i];
				cell.height = this.height[i];
				cell.heightErosion = this.erosion[i];
				cell.sediment = this.deposit[i];
			}
		}

		private void drop(float px, float pz) {
			var settings = PackedErosion.this.settings;
			float dx = 0, dz = 0, sediment = 0;
			float speed = settings.dropletVelocity, water = settings.dropletVolume;
			for (int step = 0; step < settings.dropletLifetime; step++) {
				int x = (int) px, z = (int) pz, index = z * this.side + x;
				float u = px - x, v = pz - z;
				float nw = this.height[index], ne = this.height[index + 1];
				float sw = this.height[index + this.side], se = this.height[index + this.side + 1];
				float gradientX = (ne - nw) * (1 - v) + (se - sw) * v;
				float gradientZ = (sw - nw) * (1 - u) + (se - ne) * u;
				float old = this.heightAt(index, u, v);
				dx = dx * 0.05F - gradientX * 0.95F;
				dz = dz * 0.05F - gradientZ * 0.95F;
				float length = (float) Math.sqrt(dx * dx + dz * dz);
				if (Float.isNaN(length)) length = 0;
				if (length != 0) {
					dx /= length;
					dz /= length;
				}
				px += dx;
				pz += dz;
				if ((dx == 0 && dz == 0) || px < 0 || px >= this.side - 1 || pz < 0 || pz >= this.side - 1) return;
				int nextX = (int) px, nextZ = (int) pz;
				float delta = this.heightAt(nextZ * this.side + nextX, px - nextX, pz - nextZ) - old;
				float capacity = Math.max(-delta * speed * water * 4.0F, 0.01F);
				if (sediment > capacity || delta > 0) {
					float amount = delta > 0 ? Math.min(delta, sediment) : (sediment - capacity) * settings.depositeRate;
					sediment -= amount;
					this.deposit(index, amount * (1 - u) * (1 - v));
					this.deposit(index + 1, amount * u * (1 - v));
					this.deposit(index + this.side, amount * (1 - u) * v);
					this.deposit(index + this.side + 1, amount * u * v);
				} else {
					float amount = Math.min((capacity - sediment) * settings.erosionRate, -delta);
					sediment = this.erode(index, x, z, amount, sediment);
				}
				speed = (float) Math.sqrt(speed * speed + delta * 3.0F);
				water *= 0.99F;
				if (Float.isNaN(speed)) speed = 0;
			}
		}

		private float heightAt(int index, float u, float v) {
			return this.height[index] * (1 - u) * (1 - v) + this.height[index + 1] * u * (1 - v)
				+ this.height[index + this.side] * (1 - u) * v + this.height[index + this.side + 1] * u * v;
		}

		private void deposit(int index, float amount) {
			if (this.masked[index]) return;
			float old = this.height[index];
			float change = PackedErosion.this.range.getValueModifier(old) * this.strength[index] * amount;
			this.height[index] = old + change;
			this.deposit[index] += change;
		}

		private float erode(int center, int x, int z, float amount, float sediment) {
			Brush brush = this.brushes[this.axis[z] * WIDTH + this.axis[x]];
			int[] offsets = brush.offsets;
			float[] weights = brush.weights;
			for (int i = 0; i < offsets.length; i++) {
				int index = center + offsets[i];
				float old = this.height[index];
				float delta = Math.min(old, amount * weights[i]);
				if (!this.masked[index]) {
					float change = PackedErosion.this.range.getValueModifier(old) * this.strength[index] * delta;
					this.height[index] = old - change;
					this.erosion[index] -= change;
				}
				// Even masked cells carry sediment. Keep the original left-to-right additions.
				sediment += delta;
			}
			return sediment;
		}
	}
}
