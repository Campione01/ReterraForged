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
	/** The part of a cell's modifier that its height does not change. */
	static final Modifier UNIT_HEIGHT = height -> 1.0F;
	/** The height modifier rises from 0 to 1 over this many blocks above the ground level. */
	static final int RAMP_BLOCKS = 15;
	private static final int RADIUS = 4;
	static final int REACH = RADIUS - 1;
	static final int WIDTH = REACH * 2 + 1;
	private final int seed;
	private final FilterSettings.Erosion settings;
	private final Modifier range;
	private final float rampStart, rampEnd;
	private final int side;
	@Nullable private final Runnable checkCancelled;
	private final AtomicReference<Drops> spare = new AtomicReference<>();

	public static IntFunction<PackedErosion> factory(GeneratorContext context, @Nullable Runnable checkCancelled) {
		int seed = seed(context);
		var settings = context.preset.filters().erosion.copy();
		float start = context.levels.ground, end = context.levels.ground(RAMP_BLOCKS);
		return side -> new PackedErosion(seed, settings, start, end, side, checkCancelled);
	}

	/** Matches Erosion.Factory's seed before mixing each iteration and chunk. */
	static int seed(GeneratorContext context) {
		return context.seed.root() + 12_768;
	}

	private PackedErosion(int seed, FilterSettings.Erosion settings, float start, float end, int side, @Nullable Runnable checkCancelled) {
		this.seed = seed;
		this.settings = settings;
		this.range = Modifier.range(start, end);
		this.rampStart = start;
		this.rampEnd = end;
		this.side = side;
		this.checkCancelled = checkCancelled;
	}

	@Override
	public void apply(Filterable map, int regionX, int regionZ, int iterations) {
		apply(map, iterations, null);
	}

	void apply(Filterable map, int iterations, @Nullable Erosion.Witness witness) {
		if (this.side < 16 || this.settings.dropletLifetime <= 0) return;
		// Concurrent tiles never wait for or share mutable cells. Retain just one idle
		// workspace per cached size. The next borrow overwrites every lane before use.
		Drops drops = this.spare.getAndSet(null);
		if (drops == null) drops = new Drops(this.side);
		try {
			drops.apply(map, iterations, this.checkCancelled, witness);
		} finally {
			this.spare.compareAndSet(null, drops);
		}
	}

	record Brush(int[] offsets, float[] weights) {}

	/** The brush shape of each axis position; a brush is found at {@code axis[z] * WIDTH + axis[x]}. */
	static byte[] axis(int side) {
		var axis = new byte[side];
		for (int i = 0; i < side; i++) {
			// The middle class has the full reach on both sides. The others clip at one edge.
			axis[i] = (byte) (REACH + Math.min(i, REACH) - Math.min(side - 1 - i, REACH));
		}
		return axis;
	}

	static Brush[] brushes(int side) {
		var brushes = new Brush[WIDTH * WIDTH];
		int[] offsets = new int[WIDTH * WIDTH];
		float[] weights = new float[WIDTH * WIDTH];
		for (int z = 0; z < WIDTH; z++) {
			for (int x = 0; x < WIDTH; x++) {
				brushes[z * WIDTH + x] = brush(side, x, z, offsets, weights);
			}
		}
		return brushes;
	}

	private static Brush brush(int side, int centerX, int centerZ, int[] offsets, float[] weights) {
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
				offsets[count] = dz * side + dx;
				weights[count] = 1.0F - (float) Math.sqrt(squared) / RADIUS;
				sum += weights[count++];
			}
		}
		for (int i = 0; i < count; i++) weights[i] /= sum;
		return new Brush(Arrays.copyOf(offsets, count), Arrays.copyOf(weights, count));
	}

	// The native lane already reserves both brush arrays per padded cell. Instead keep 17 bytes
	// per cell, one byte per axis position and 49 shared brush shapes, even on the smallest tile.
	private final class Drops {
		private final int side;
		private final float[] height, erosion, deposit, strength;
		private final boolean[] masked;
		private final byte[] axis;
		private final Brush[] brushes;
		private final InteriorBrush interior;

		Drops(int side) {
			this.side = side;
			int area = side * side;
			this.height = new float[area];
			this.erosion = new float[area];
			this.deposit = new float[area];
			this.strength = new float[area];
			this.masked = new boolean[area];
			this.axis = axis(side);
			this.brushes = brushes(side);
			this.interior = new InteriorBrush(side, this.brushes, rampStart, rampEnd, range,
				this.height, this.erosion, this.strength, this.masked);
		}

		void apply(Filterable map, int iterations, @Nullable Runnable checkCancelled, @Nullable Erosion.Witness witness) {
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
				if (i % InteriorBrush.REFRESH == 0) this.interior.measure();
				long iterationSeed = NoiseUtil.seed(PackedErosion.this.seed, i);
				for (int z = 0; z < chunks; z++) {
					if (checkCancelled != null) checkCancelled.run();
					for (int x = 0; x < chunks; x++) {
						random.seed(NoiseUtil.seed(chunkX + x, chunkZ + z), iterationSeed);
						float px = NoiseUtil.clamp((float) ((x << 4) + random.nextInt(16)), 1.0F, maxPos);
						float pz = NoiseUtil.clamp((float) ((z << 4) + random.nextInt(16)), 1.0F, maxPos);
						if (witness != null) witness.drop(i, chunkX + x, chunkZ + z, px, pz);
						this.drop(px, pz, witness);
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

		private void drop(float px, float pz, @Nullable Erosion.Witness witness) {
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
				if ((dx == 0 && dz == 0) || px < 0 || px >= this.side - 1 || pz < 0 || pz >= this.side - 1) {
					if (witness != null) witness.step(index, 0, sediment, true);
					return;
				}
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
				if (witness != null) witness.step(index, delta, sediment, false);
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
			if (!(change >= 0)) this.interior.invalidate(index);
			this.deposit[index] += change;
		}

		private float erode(int center, int x, int z, float amount, float sediment) {
			int shape = this.axis[z] * WIDTH + this.axis[x];
			int kind = this.interior.take(x, z, shape, amount);
			if (kind != 0) return this.interior.apply(center, kind, amount, sediment);
			Brush brush = this.brushes[shape];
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
