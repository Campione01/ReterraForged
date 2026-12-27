package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import java.util.Arrays;
import java.util.BitSet;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.util.FastRandom;

/**
 * The drops of {@link PackedErosion} for a caller that reads nothing but the heights, which come out with the same bits. It
 * records no erosion and no sediment. One owner at a time.
 *
 * <p>Every block of 8 by 8 cells has a lower bound of its heights. Above the ramp of the height modifier the modifier is 1, so
 * where all blocks of a brush are known to lie there, a cell loses its share of the drop's amount times its strength.
 *
 * <p>Locked cells and cells below the ramp never change. A drop moves by one cell a step, so far enough from every other cell the
 * rest of its way changes nothing, and a drop that met only such cells changes nothing whenever it starts there again.
 */
public final class HeightErosion {
	private static final int SHIFT = 3;
	private static final int BLOCK = 1 << SHIFT;
	// What the cells of a block do. The union over the blocks of a brush says how to write it.
	private static final int FULL = 1, STILL = 2;
	/** A float minus at most this part of itself is the same float: the next lower one is at least 2^-24 of it away. */
	private static final float UNMOVED = 0x1p-26F;
	/** Heights and speeds below this keep a drop's sums finite, so that no cell and no position turns into NaN. */
	private static final float SANE = 0x1p20F;
	/** Brushes that must have lowered a bound before its block is searched again. */
	private static final int SEARCH_AFTER = 16;

	private final int seed;
	private final FilterSettings.Erosion settings;
	private final Modifier range;
	private final float rampStart, rampEnd, ramp;
	/** Heights beyond this are positive and have the modifier 1. */
	private final float above;
	private final int side, blocks;
	private final byte[] axis;
	private final PackedErosion.Brush[] brushes;
	private final float[] heaviest;
	// The weights of the whole brush by squared distance from its centre.
	private final float w0, w1, w2, w4, w5, w8, w9, w10, w13;
	/** The strength, or 0 for a cell that no drop can change. */
	private final float[] pull;
	private final float[] bound, searched;
	private final byte[] kind;
	/** Rows or columns, whichever are more, to the next cell that a drop can change, at most {@link Byte#MAX_VALUE}. */
	private final byte[] far;
	/** Start cells whose drops met no cell that can change. */
	private final BitSet idle;
	private final boolean sane;
	private boolean nonnegative;
	private float[] height, strength;
	private boolean[] masked;

	/** @param side cells along one side of the padded tile */
	public HeightErosion(GeneratorContext context, int side) {
		this.seed = PackedErosion.seed(context);
		this.settings = context.preset.filters().erosion.copy();
		this.rampStart = context.levels.ground;
		this.rampEnd = context.levels.ground(PackedErosion.RAMP_BLOCKS);
		this.ramp = this.rampEnd - this.rampStart;
		this.above = Math.max(0.0F, this.rampEnd);
		this.range = Modifier.range(this.rampStart, this.rampEnd);
		this.side = side;
		this.blocks = Math.ceilDiv(side, BLOCK);
		this.axis = PackedErosion.axis(side);
		this.brushes = PackedErosion.brushes(side);
		this.heaviest = new float[this.brushes.length];
		for (int i = 0; i < this.brushes.length; i++) {
			for (float weight : this.brushes[i].weights()) this.heaviest[i] = Math.max(this.heaviest[i], weight);
		}
		var whole = this.brushes[PackedErosion.REACH * PackedErosion.WIDTH + PackedErosion.REACH];
		this.w0 = weight(whole, 0);
		this.w1 = weight(whole, 1);
		this.w2 = weight(whole, side + 1);
		this.w4 = weight(whole, 2);
		this.w5 = weight(whole, side + 2);
		this.w8 = weight(whole, 2 * side + 2);
		this.w9 = weight(whole, 3);
		this.w10 = weight(whole, side + 3);
		this.w13 = weight(whole, 2 * side + 3);
		this.pull = new float[side * side];
		this.bound = new float[this.blocks * this.blocks];
		this.searched = new float[this.bound.length];
		this.kind = new byte[this.bound.length];
		this.far = new byte[this.pull.length];
		this.idle = new BitSet(this.pull.length);
		this.sane = Math.abs(this.settings.dropletVelocity) < SANE && Math.abs(this.settings.dropletVolume) < SANE
			&& this.settings.erosionRate >= 0 && this.settings.erosionRate <= 1
			&& this.settings.depositeRate >= 0 && this.settings.depositeRate <= 1;
	}

	private static float weight(PackedErosion.Brush brush, int offset) {
		for (int i = 0; i < brush.offsets().length; i++) if (brush.offsets()[i] == offset) return brush.weights()[i];
		throw new IllegalStateException("No brush cell at " + offset);
	}

	/**
	 * @param height normalized heights of the padded tile in row order, changed in place
	 * @param strength the part of each cell's modifier that its height does not change
	 * @param masked cells that keep their height and still feed a drop
	 * @param chunkX chunk coordinate of the first padded column
	 * @param iterations drops per chunk
	 * @param check runs before each row of chunks of each iteration; if it throws, the heights are half done
	 */
	public void apply(float[] height, float[] strength, boolean[] masked, int chunkX, int chunkZ, int iterations, @Nullable Runnable check) {
		if (this.side < 16 || this.settings.dropletLifetime <= 0) return;
		this.height = height;
		this.strength = strength;
		this.masked = masked;
		try {
			this.survey();
			int chunks = this.side >> 4;
			float maxPos = this.side - 2;
			var random = new FastRandom(this.seed);
			for (int i = 0; i < iterations; i++) {
				long iterationSeed = NoiseUtil.seed(this.seed, i);
				for (int z = 0; z < chunks; z++) {
					if (check != null) check.run();
					for (int x = 0; x < chunks; x++) {
						random.seed(NoiseUtil.seed(chunkX + x, chunkZ + z), iterationSeed);
						float px = NoiseUtil.clamp((float) ((x << 4) + random.nextInt(16)), 1.0F, maxPos);
						float pz = NoiseUtil.clamp((float) ((z << 4) + random.nextInt(16)), 1.0F, maxPos);
						int start = (int) pz * this.side + (int) px;
						if (!this.idle.get(start) && this.drop(px, pz)) this.idle.set(start);
					}
				}
			}
		} finally {
			this.height = null;
			this.strength = null;
			this.masked = null;
		}
	}

	private void survey() {
		boolean sane = this.sane;
		boolean positiveRange = this.rampEnd > this.rampStart;
		for (int i = 0; i < this.pull.length; i++) {
			// Below the ramp the modifier is 0, so such a height stays what it is.
			this.pull[i] = this.masked[i] || this.height[i] < this.rampStart ? 0.0F : this.strength[i];
			sane &= Math.abs(this.height[i]) < SANE && this.strength[i] >= 0 && this.strength[i] <= 1 && !negativeZero(this.height[i]);
			positiveRange &= this.height[i] >= 0;
		}
		// The brush takes at most the old height. On this plane a transfer of zero cannot change even a sign bit.
		this.nonnegative = sane && positiveRange;
		this.idle.clear();
		if (sane) this.measure();
		else Arrays.fill(this.far, (byte) 0);
		for (int block = 0; block < this.bound.length; block++) {
			int kinds = 0;
			boolean fair = true;
			int x0 = block % this.blocks << SHIFT, z0 = block / this.blocks << SHIFT;
			for (int z = z0; z < Math.min(this.side, z0 + BLOCK); z++) {
				for (int x = x0; x < Math.min(this.side, x0 + BLOCK); x++) {
					float pull = this.pull[z * this.side + x];
					kinds |= pull == 1.0F ? FULL : pull == 0.0F ? STILL : FULL | STILL;
					fair &= pull >= 0.0F && pull <= 1.0F && !negativeZero(this.height[z * this.side + x]);
				}
			}
			this.kind[block] = (byte) kinds;
			// NaN fails every comparison: such a block always takes the general way.
			this.bound[block] = this.searched[block] = fair ? this.lowest(block) : Float.NaN;
		}
	}

	/** A drop turns it into 0, even where it changes no other height. */
	private static boolean negativeZero(float height) {
		return Float.floatToRawIntBits(height) == Integer.MIN_VALUE;
	}

	private void measure() {
		byte[] far = this.far;
		int side = this.side, last = side - 1;
		for (int i = 0; i < far.length; i++) {
			int x = i % side, near = Byte.MAX_VALUE - 1;
			if (this.pull[i] != 0) near = -1;
			else {
				if (x > 0) near = Math.min(near, far[i - 1]);
				if (i >= side) {
					near = Math.min(near, far[i - side]);
					if (x > 0) near = Math.min(near, far[i - side - 1]);
					if (x < last) near = Math.min(near, far[i - side + 1]);
				}
			}
			far[i] = (byte) (near + 1);
		}
		for (int i = far.length - 1; i >= 0; i--) {
			int x = i % side, near = far[i] - 1;
			if (x < last) near = Math.min(near, far[i + 1]);
			if (i < far.length - side) {
				near = Math.min(near, far[i + side]);
				if (x > 0) near = Math.min(near, far[i + side - 1]);
				if (x < last) near = Math.min(near, far[i + side + 1]);
			}
			far[i] = (byte) (near + 1);
		}
	}

	private float lowest(int block) {
		int x0 = block % this.blocks << SHIFT, z0 = block / this.blocks << SHIFT;
		int x1 = Math.min(this.side, x0 + BLOCK), z1 = Math.min(this.side, z0 + BLOCK);
		float low = Float.POSITIVE_INFINITY;
		for (int z = z0; z < z1; z++) {
			for (int i = z * this.side + x0, end = z * this.side + x1; i < end; i++) low = Math.min(low, this.height[i]);
		}
		return low;
	}

	/** @return whether every cell that the drop read or wrote is one that never changes, so that it can be left out from now on */
	private boolean drop(float px, float pz) {
		var settings = this.settings;
		float[] height = this.height;
		int side = this.side;
		float dx = 0, dz = 0, sediment = 0;
		int nearest = Byte.MAX_VALUE;
		// One cell per step, including a cell for rounding down at the last brush.
		int range = settings.dropletLifetime + PackedErosion.REACH;
		boolean nonnegative = this.nonnegative;
		float speed = settings.dropletVelocity, water = settings.dropletVolume;
		for (int step = 0; step < settings.dropletLifetime; step++) {
			int x = (int) px, z = (int) pz, index = z * side + x;
			nearest = Math.min(nearest, this.far[index]);
			if (this.far[index] > range - step) break;
			float u = px - x, v = pz - z, u1 = 1 - u, v1 = 1 - v;
			float nw = height[index], ne = height[index + 1];
			float sw = height[index + side], se = height[index + side + 1];
			float gradientX = (ne - nw) * v1 + (se - sw) * v;
			float gradientZ = (sw - nw) * u1 + (se - ne) * u;
			float old = nw * u1 * v1 + ne * u * v1 + sw * u1 * v + se * u * v;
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
			if ((dx == 0 && dz == 0) || px < 0 || px >= side - 1 || pz < 0 || pz >= side - 1) break;
			int nextX = (int) px, nextZ = (int) pz, next = nextZ * side + nextX;
			float p = px - nextX, q = pz - nextZ, p1 = 1 - p, q1 = 1 - q;
			float delta = height[next] * p1 * q1 + height[next + 1] * p * q1 + height[next + side] * p1 * q
				+ height[next + side + 1] * p * q - old;
			float capacity = Math.max(-delta * speed * water * 4.0F, 0.01F);
			speed = (float) Math.sqrt(speed * speed + delta * 3.0F);
			water *= 0.99F;
			if (Float.isNaN(speed)) speed = 0;
			if (sediment > capacity || delta > 0) {
				float amount = delta > 0 ? Math.min(delta, sediment) : (sediment - capacity) * settings.depositeRate;
				sediment -= amount;
				// Deposits touch only this square and leave the drop even if all four cells are locked.
				if (nonnegative && (amount == 0 || this.far[index] > 1)) continue;
				if (nw > this.above && ne > this.above && sw > this.above && se > this.above && amount >= 0 && amount <= Float.MAX_VALUE) {
					if (amount > 0) {
						float[] pull = this.pull;
						height[index] = nw + pull[index] * (amount * u1 * v1);
						height[index + 1] = ne + pull[index + 1] * (amount * u * v1);
						height[index + side] = sw + pull[index + side] * (amount * u1 * v);
						height[index + side + 1] = se + pull[index + side + 1] * (amount * u * v);
					}
				} else {
					this.deposit(index, amount * u1 * v1);
					this.deposit(index + 1, amount * u * v1);
					this.deposit(index + side, amount * u1 * v);
					this.deposit(index + side + 1, amount * u * v);
				}
			} else {
				float amount = Math.min((capacity - sediment) * settings.erosionRate, -delta);
				if (nonnegative && amount == 0) continue;
				sediment = this.erode(index, x, z, amount, sediment);
			}
		}
		return nearest > PackedErosion.REACH;
	}

	private void deposit(int index, float amount) {
		if (this.masked[index]) return;
		float old = this.height[index];
		float now = old + this.range.getValueModifier(old) * this.strength[index] * amount;
		this.height[index] = now;
		int block = (index / this.side >> SHIFT) * this.blocks + (index % this.side >> SHIFT);
		// A bound that is NaN stays so.
		if (now < this.bound[block] || Float.isNaN(now)) this.bound[block] = now;
	}

	private float erode(int center, int x, int z, float amount, float sediment) {
		int shape = this.axis[z] * PackedErosion.WIDTH + this.axis[x];
		// No cell loses more than this.
		float most = amount * this.heaviest[shape];
		int reach = PackedErosion.REACH, last = this.side - 1;
		int west = Math.max(0, x - reach) >> SHIFT, east = Math.min(last, x + reach) >> SHIFT;
		int north = (Math.max(0, z - reach) >> SHIFT) * this.blocks, south = (Math.min(last, z + reach) >> SHIFT) * this.blocks;
		int a = north + west, b = north + east, c = south + west, d = south + east;
		float[] bound = this.bound;
		boolean inside = x >= reach && x <= last - reach && z >= reach && z <= last - reach;
		float low = Math.min(Math.min(bound[a], bound[b]), Math.min(bound[c], bound[d]));
		// On gentle ground the sediment ends a few floats below the smallest capacity, and most brushes there carry no more than
		// that difference: no height moves, and mostly not even the sediment.
		if (most >= 0 && most <= low * UNMOVED) {
			if (most + most < Float.intBitsToFloat(Float.floatToRawIntBits(sediment) + 1) - sediment) return sediment;
			if (inside) return this.whole(center, amount, sediment, STILL, false);
		}
		float left = low - most;
		if (!(left > this.above)) {
			this.search(a, most);
			this.search(b, most);
			this.search(c, most);
			this.search(d, most);
			left = Math.min(Math.min(bound[a], bound[b]), Math.min(bound[c], bound[d])) - most;
		}
		float na = bound[a] - most, nb = bound[b] - most, nc = bound[c] - most, nd = bound[d] - most;
		bound[a] = na;
		bound[b] = nb;
		bound[c] = nc;
		bound[d] = nd;
		// left >= 0: each height is at least the cell's share, so the share is what it gives.
		if (left >= 0 && amount >= 0 && inside) {
			int kinds = this.kind[a] | this.kind[b] | this.kind[c] | this.kind[d];
			return this.whole(center, amount, sediment, kinds, left > this.above);
		}
		if (!(amount >= 0)) bound[a] = bound[b] = bound[c] = bound[d] = Float.NaN;
		return this.general(center, this.brushes[shape], amount, sediment);
	}

	/** Replaces a bound that many brushes have lowered by the lowest height itself. */
	private void search(int block, float most) {
		if (this.searched[block] - this.bound[block] >= SEARCH_AFTER * most && most > 0) {
			this.bound[block] = this.searched[block] = this.lowest(block);
		}
	}

	private float whole(int center, float amount, float sediment, int kinds, boolean above) {
		float d0 = amount * this.w0, d1 = amount * this.w1, d2 = amount * this.w2;
		float d4 = amount * this.w4, d5 = amount * this.w5, d8 = amount * this.w8;
		float d9 = amount * this.w9, d10 = amount * this.w10, d13 = amount * this.w13;
		int side = this.side;
		if (kinds == STILL) {
			// Every cell keeps its height and still feeds the drop.
		} else if (!above) {
			this.ramp5(center - 3 * side - 2, d13, d10, d9);
			this.ramp7(center - 2 * side - 3, d13, d8, d5, d4);
			this.ramp7(center - side - 3, d10, d5, d2, d1);
			this.ramp7(center - 3, d9, d4, d1, d0);
			this.ramp7(center + side - 3, d10, d5, d2, d1);
			this.ramp7(center + 2 * side - 3, d13, d8, d5, d4);
			this.ramp5(center + 3 * side - 2, d13, d10, d9);
		} else if (kinds == FULL) {
			float[] height = this.height;
			full5(height, center - 3 * side - 2, d13, d10, d9);
			full7(height, center - 2 * side - 3, d13, d8, d5, d4);
			full7(height, center - side - 3, d10, d5, d2, d1);
			full7(height, center - 3, d9, d4, d1, d0);
			full7(height, center + side - 3, d10, d5, d2, d1);
			full7(height, center + 2 * side - 3, d13, d8, d5, d4);
			full5(height, center + 3 * side - 2, d13, d10, d9);
		} else {
			float[] height = this.height, pull = this.pull;
			part5(height, pull, center - 3 * side - 2, d13, d10, d9);
			part7(height, pull, center - 2 * side - 3, d13, d8, d5, d4);
			part7(height, pull, center - side - 3, d10, d5, d2, d1);
			part7(height, pull, center - 3, d9, d4, d1, d0);
			part7(height, pull, center + side - 3, d10, d5, d2, d1);
			part7(height, pull, center + 2 * side - 3, d13, d8, d5, d4);
			part5(height, pull, center + 3 * side - 2, d13, d10, d9);
		}
		// Row by row from left to right: float sums depend on their order.
		sediment = sediment + d13 + d10 + d9 + d10 + d13;
		sediment = sediment + d13 + d8 + d5 + d4 + d5 + d8 + d13;
		sediment = sediment + d10 + d5 + d2 + d1 + d2 + d5 + d10;
		sediment = sediment + d9 + d4 + d1 + d0 + d1 + d4 + d9;
		sediment = sediment + d10 + d5 + d2 + d1 + d2 + d5 + d10;
		sediment = sediment + d13 + d8 + d5 + d4 + d5 + d8 + d13;
		return sediment + d13 + d10 + d9 + d10 + d13;
	}

	private static void full5(float[] height, int i, float a, float b, float c) {
		height[i] -= a;
		height[i + 1] -= b;
		height[i + 2] -= c;
		height[i + 3] -= b;
		height[i + 4] -= a;
	}

	private static void full7(float[] height, int i, float a, float b, float c, float d) {
		height[i] -= a;
		height[i + 1] -= b;
		height[i + 2] -= c;
		height[i + 3] -= d;
		height[i + 4] -= c;
		height[i + 5] -= b;
		height[i + 6] -= a;
	}

	private static void part5(float[] height, float[] pull, int i, float a, float b, float c) {
		height[i] -= pull[i] * a;
		height[i + 1] -= pull[i + 1] * b;
		height[i + 2] -= pull[i + 2] * c;
		height[i + 3] -= pull[i + 3] * b;
		height[i + 4] -= pull[i + 4] * a;
	}

	private static void part7(float[] height, float[] pull, int i, float a, float b, float c, float d) {
		height[i] -= pull[i] * a;
		height[i + 1] -= pull[i + 1] * b;
		height[i + 2] -= pull[i + 2] * c;
		height[i + 3] -= pull[i + 3] * d;
		height[i + 4] -= pull[i + 4] * c;
		height[i + 5] -= pull[i + 5] * b;
		height[i + 6] -= pull[i + 6] * a;
	}

	private void ramp5(int i, float a, float b, float c) {
		this.ramp(i, a);
		this.ramp(i + 1, b);
		this.ramp(i + 2, c);
		this.ramp(i + 3, b);
		this.ramp(i + 4, a);
	}

	private void ramp7(int i, float a, float b, float c, float d) {
		this.ramp(i, a);
		this.ramp(i + 1, b);
		this.ramp(i + 2, c);
		this.ramp(i + 3, d);
		this.ramp(i + 4, c);
		this.ramp(i + 5, b);
		this.ramp(i + 6, a);
	}

	// Modifier.range, written out. A height below the ramp loses nothing.
	private void ramp(int i, float share) {
		float old = this.height[i];
		if (old > this.rampEnd) this.height[i] = old - this.pull[i] * share;
		else if (!(old < this.rampStart)) this.height[i] = old - (old - this.rampStart) / this.ramp * this.pull[i] * share;
	}

	private float general(int center, PackedErosion.Brush brush, float amount, float sediment) {
		int[] offsets = brush.offsets();
		float[] weights = brush.weights();
		for (int i = 0; i < offsets.length; i++) {
			int index = center + offsets[i];
			float old = this.height[index];
			float share = Math.min(old, amount * weights[i]);
			if (!this.masked[index]) {
				this.height[index] = old - this.range.getValueModifier(old) * this.strength[index] * share;
			}
			sediment += share;
		}
		return sediment;
	}
}
