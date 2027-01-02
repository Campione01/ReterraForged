package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import static raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.PackedErosion.REACH;
import static raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.PackedErosion.WIDTH;

/** A whole brush meets at most four 8 by 8 blocks. Their lower bounds decide whether every cell can give its share. */
final class InteriorBrush {
	static final int REFRESH = 32;
	private static final int SHIFT = 3, STEP = 1 << SHIFT;
	private static final int WHOLE = REACH * WIDTH + REACH;
	private static final int FULL = 1, STILL = 2, RAMP = 4, SLOPE = 5, ABOVE = 8;
	private final int side, blocks;
	private final float start, end;
	private final Modifier range;
	private final PackedErosion.Brush whole;
	private final float[] height, erosion, strength, lower;
	private final byte[] masked;
	private final byte[] kind;
	private final float[] heaviest = new float[WIDTH * WIDTH];
	private final float w0, w1, w2, w4, w5, w8, w9, w10, w13;

	InteriorBrush(int side, PackedErosion.Brush[] shapes, float start, float end, Modifier range,
			float[] height, float[] erosion, float[] strength, byte[] masked) {
		this.side = side;
		this.blocks = Math.ceilDiv(side, STEP);
		this.start = start;
		this.end = end;
		this.range = range;
		this.height = height;
		this.erosion = erosion;
		this.strength = strength;
		this.masked = masked;
		this.lower = new float[blocks * blocks];
		this.kind = new byte[lower.length];
		for (int i = 0; i < shapes.length; i++) {
			for (float w : shapes[i].weights()) heaviest[i] = Math.max(heaviest[i], w);
		}
		// The first four rows of the 5,7,7,7,7,7,5 brush contain every distinct squared distance.
		this.whole = shapes[WHOLE];
		float[] w = whole.weights();
		w13 = w[0]; w10 = w[1]; w9 = w[2];
		w8 = w[6]; w5 = w[7]; w4 = w[8];
		w2 = w[14]; w1 = w[15]; w0 = w[22];
	}

	void measure() {
		for (int block = 0; block < lower.length; block++) {
			int x = (block % blocks) << SHIFT, z = (block / blocks) << SHIFT;
			float low = Float.POSITIVE_INFINITY;
			boolean full = true, still = true, above = false;
			for (int row = z; row < Math.min(side, z + STEP); row++) {
				for (int i = row * side + x, stop = row * side + Math.min(side, x + STEP); i < stop; i++) {
					float h = height[i], s = strength[i];
					low = Math.min(low, h);
					if (!(s >= 0 && s <= 1)) low = Float.NaN;
					full &= s == 1;
					above |= h > end;
					still &= masked[i] != 0 || h < start && Float.floatToRawIntBits(s) >= 0;
				}
			}
			lower[block] = low;
			kind[block] = (byte) ((still ? STILL : full ? FULL : FULL | STILL) | (above ? ABOVE : 0));
		}
	}

	void invalidate(int i) {
		lower[(i / side >> SHIFT) * blocks + (i % side >> SHIFT)] = Float.NaN;
	}

	// A deposit is the only way a valid block can rise past the top of the ramp.
	void aboveRamp(int i) {
		kind[(i / side >> SHIFT) * blocks + (i % side >> SHIFT)] |= ABOVE;
	}

	/** Charge each block once, even for a clipped brush. Normal deposits can only raise the bound's margin. */
	int take(int x, int z, int shape, float amount) {
		int west = Math.max(0, x - REACH) >> SHIFT, east = Math.min(side - 1, x + REACH) >> SHIFT;
		int north = (Math.max(0, z - REACH) >> SHIFT) * blocks, south = (Math.min(side - 1, z + REACH) >> SHIFT) * blocks;
		int a = north + west, b = north + east, c = south + west, d = south + east;
		float loss = amount >= 0 && Float.isFinite(amount) ? amount * heaviest[shape] : Float.NaN;
		float na = lower[a] - loss, nb = lower[b] - loss, nc = lower[c] - loss, nd = lower[d] - loss;
		lower[a] = na;
		lower[b] = nb;
		lower[c] = nc;
		lower[d] = nd;
		float left = Math.min(Math.min(na, nb), Math.min(nc, nd));
		if (shape != WHOLE || !(left > 0) || Float.floatToRawIntBits(amount) < 0) return 0;
		int flags = kind[a] | kind[b] | kind[c] | kind[d];
		int mode = flags & (FULL | STILL);
		if (mode == STILL || left > end) return mode;
		return left > start && (flags & ABOVE) == 0 ? SLOPE : RAMP;
	}

	float apply(int center, int mode, float amount, float sediment) {
		if (mode == RAMP) return ramp(center, amount, sediment);
		if (mode == SLOPE) return slope(center, amount, sediment);
		float d0 = amount * w0, d1 = amount * w1, d2 = amount * w2;
		float d4 = amount * w4, d5 = amount * w5, d8 = amount * w8;
		float d9 = amount * w9, d10 = amount * w10, d13 = amount * w13;
		if (mode != STILL) {
			int stride = side;
			boolean full = mode == FULL;
			row(center - 3 * stride - 2, d13, d10, d9, full);
			row(center - 2 * stride - 3, d13, d8, d5, d4, full);
			row(center - stride - 3, d10, d5, d2, d1, full);
			row(center - 3, d9, d4, d1, d0, full);
			row(center + stride - 3, d10, d5, d2, d1, full);
			row(center + 2 * stride - 3, d13, d8, d5, d4, full);
			row(center + 3 * stride - 2, d13, d10, d9, full);
		}
		return carry(sediment, d0, d1, d2, d4, d5, d8, d9, d10, d13);
	}

	// Masked cells also feed the drop. Preserve each rounded addition in row order.
	private static float carry(float sediment, float d0, float d1, float d2, float d4, float d5, float d8,
			float d9, float d10, float d13) {
		sediment = sediment + d13 + d10 + d9 + d10 + d13;
		sediment = sediment + d13 + d8 + d5 + d4 + d5 + d8 + d13;
		sediment = sediment + d10 + d5 + d2 + d1 + d2 + d5 + d10;
		sediment = sediment + d9 + d4 + d1 + d0 + d1 + d4 + d9;
		sediment = sediment + d10 + d5 + d2 + d1 + d2 + d5 + d10;
		sediment = sediment + d13 + d8 + d5 + d4 + d5 + d8 + d13;
		return sediment + d13 + d10 + d9 + d10 + d13;
	}

	// Above the ramp each share depends only on the cell's fixed strength. Keep both writes together.
	private void row(int i, float a, float b, float c, boolean full) {
		float[] h = height, e = erosion, s = strength;
		float rightB = b, rightA = a;
		if (!full) {
			a = s[i] * a;
			b = s[i + 1] * b;
			c = s[i + 2] * c;
			rightB = s[i + 3] * rightB;
			rightA = s[i + 4] * rightA;
		}
		h[i] -= a;
		e[i] -= a;
		h[i + 1] -= b;
		e[i + 1] -= b;
		h[i + 2] -= c;
		e[i + 2] -= c;
		h[i + 3] -= rightB;
		e[i + 3] -= rightB;
		h[i + 4] -= rightA;
		e[i + 4] -= rightA;
	}

	private void row(int i, float a, float b, float c, float d, boolean full) {
		float[] h = height, e = erosion, s = strength;
		float rightC = c, rightB = b, rightA = a;
		if (!full) {
			a = s[i] * a;
			b = s[i + 1] * b;
			c = s[i + 2] * c;
			d = s[i + 3] * d;
			rightC = s[i + 4] * rightC;
			rightB = s[i + 5] * rightB;
			rightA = s[i + 6] * rightA;
		}
		h[i] -= a;
		e[i] -= a;
		h[i + 1] -= b;
		e[i + 1] -= b;
		h[i + 2] -= c;
		e[i + 2] -= c;
		h[i + 3] -= d;
		e[i + 3] -= d;
		h[i + 4] -= rightC;
		e[i + 4] -= rightC;
		h[i + 5] -= rightB;
		e[i + 5] -= rightB;
		h[i + 6] -= rightA;
		e[i + 6] -= rightA;
	}

	// All taps are between the two knees. Walk contiguous rows without looking
	// up offsets or testing either knee. Keep the float division and tap order.
	private float slope(int center, float amount, float sediment) {
		float[] weights = whole.weights(), h = height, e = erosion, s = strength;
		float span = end - start;
		int k = 0;
		for (int row = -REACH; row <= REACH; row++) {
			int reach = Math.abs(row) == REACH ? REACH - 1 : REACH;
			int first = center + row * side - reach;
			for (int i = first, stop = first + 2 * reach; i <= stop; i++) {
				float old = h[i];
				float share = amount * weights[k++];
				float change = ((old - start) / span * s[i]) * share;
				h[i] = old - change;
				e[i] -= change;
				sediment += share;
			}
		}
		return sediment;
	}

	// A brush crossing a knee needs the individual modifier at every tap.
	private float ramp(int center, float amount, float sediment) {
		int[] offsets = whole.offsets();
		float[] weights = whole.weights(), h = height, e = erosion, s = strength;
		Modifier modifier = range;
		for (int k = 0; k < offsets.length; k++) {
			int i = center + offsets[k];
			float old = h[i];
			float share = amount * weights[k];
			float change = (modifier.getValueModifier(old) * s[i]) * share;
			h[i] = old - change;
			e[i] -= change;
			sediment += share;
		}
		return sediment;
	}
}
