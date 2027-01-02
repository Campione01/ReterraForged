package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.TerrainBatch;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Smoothing;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativePublicationSurvey.Page;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

/**
 * Worker-local pre-compose heights. The caller certifies the tile including the two-block apron.
 * A first-pass value depends only on raw heights, even when another requested point shares its stencil.
 */
final class LightPublicationBase implements NativePublicationSurvey.Renderer {
	/** Blocks on each side of a column whose native heights its value depends on. */
	static final int HALO = 2;
	/** Normalized heights. Rounding in both passes loses less than 2^-13 below the lowest input of a stencil that
	 * stays under the ceiling, so an input clear of the water by this much never reaches the shore profile. */
	static final float CLEARANCE = 0x1p-12F, CEILING = 32.0F;
	/** Words of a page whose wet columns are finished together, and the columns of one batch. */
	private static final int GROUP = 2, BATCH = GROUP * Long.SIZE;
	/** One half for the ground of a batch, the other for its wet columns. */
	private static final int CELLS = 2 * BATCH;
	private static final byte SUPPORT = 1, MIDDLE = 2, LOCKED = 4, SHORE = 8;
	/** Blocks along the squares in which the dry columns are read. It changes only the time this takes. */
	private static final int SQUARE = 8;
	private final Heightmap heightmap;
	private final TerrainBatch terrain;
	private final Cell[] ground = new Cell[BATCH], wet = new Cell[BATCH];
	/** Of the ground, then of the wet columns, which are never more. */
	private final float[] xs = new float[BATCH], zs = new float[BATCH];
	private final int[] slots = new int[BATCH];
	private final FluvialOverlay overlay;
	private final Object scratch;
	private final Cell cell = new Cell();
	private final Smoothing smoothing;
	private final float[] weights = new float[9];
	private final float weightSum;
	private final int side;
	private final int units;
	private final float water;
	private final byte[] state;
	private final float[] raw, first;
	private boolean lastLight;

	static long workspaceBytes(int side) {
		// Same kernel and Cell (including reference) bounds as CensusProofLane. Both halves share their positions, so those take
		// half of what is counted.
		long batch = TerrainBatch.MAX_BYTES + Lease.array(320L * CELLS)
			+ 2 * Lease.array(Float.BYTES * CELLS) + Lease.array(Integer.BYTES * CELLS);
		// Renderer, one cell, overlay scratch, smoothing, nine weights and array headers.
		return batch + 4096L + (2L * Float.BYTES + 1) * cells(side);
	}

	private static int cells(int side) {
		if (side < 1) throw new IllegalArgumentException("Empty publication tile");
		int stride = Math.addExact(side, 2 * HALO);
		return Math.multiplyExact(stride, stride);
	}

	LightPublicationBase(GeneratorContext context, FluvialOverlay overlay, int side) {
		this.side = side;
		this.heightmap = context.generator.getHeightmap();
		this.terrain = this.heightmap.terrainBatch(BATCH);
		for (int i = 0; i < BATCH; i++) {
			this.ground[i] = new Cell.GeometrySample();
			this.wet[i] = new Cell();
		}
		this.units = this.heightmap.levels().worldHeight;
		this.water = this.heightmap.levels().water;
		this.overlay = overlay;
		this.scratch = overlay.newScratch();
		this.smoothing = Smoothing.make(context.preset.filters().smoothing, context.levels);
		float radiusSq = this.smoothing.smoothingRadius() * this.smoothing.smoothingRadius();
		float sum = 0.0F;
		int k = 0;
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				float weight = 1.0F - (dx * dx + dz * dz) / radiusSq;
				this.weights[k++] = weight;
				sum += weight;
			}
		}
		this.weightSum = sum;
		int cells = cells(side);
		this.state = new byte[cells];
		this.raw = new float[cells];
		this.first = new float[cells];
	}

	@Override public void generate(Page page, Runnable check) {
		long start = page.price == null ? 0 : PublicationCounters.cpu();
		page.allFinite = false;
		if (page.lightBits != null) Arrays.fill(page.lightBits, 0L);
		int stride = this.side + 2 * HALO;
		int x0 = page.x * this.side, z0 = page.z * this.side;
		Arrays.fill(this.state, (byte) 0);
		for (int word = 0; word < page.bits.length; word++) {
			if ((word & 63) == 0) check.run();
			for (long bits = page.bits[word]; bits != 0; bits &= bits - 1) {
				int i = (word << 6) + Long.numberOfTrailingZeros(bits);
				this.include((i / this.side + HALO) * stride + i % this.side + HALO, stride);
			}
		}
		long filled = this.prepare(x0 - HALO, z0 - HALO, stride, check, page.price != null);

		boolean finite = true;
		int rank = 0, pending = 0;
		for (int word = 0; word < page.bits.length; word++) {
			if ((word & 3) == 0) check.run();
			for (long bits = page.bits[word]; bits != 0; bits &= bits - 1) {
				int i = (word << 6) + Long.numberOfTrailingZeros(bits);
				int x = i % this.side, z = i / this.side;
				int center = (z + HALO) * stride + x + HALO;
				float height = this.smooth(this.first, center, stride);
				if (height < this.water) this.queue(pending++, rank, x0 + x, z0 + z);
				else finite &= Float.isFinite(height);
				page.values[rank++] = height;
				if (page.lightBits != null && (this.state[center] & LOCKED) == 0) {
					page.lightBits[word] |= 1L << i;
				}
			}
			// Complete this group before the next cancellation check, including a short tail.
			if (pending != 0 && (word % GROUP == GROUP - 1 || word + 1 == page.bits.length)) {
				this.filters(pending);
				for (int i = 0; i < pending; i++) {
					int slot = this.slots[i];
					float height = this.finish(i, page.values[slot]);
					page.values[slot] = height;
					finite &= Float.isFinite(height);
				}
				pending = 0;
			}
		}
		page.allFinite = finite && rank == this.side * this.side;
		if (page.price != null) page.price.light(start, filled, PublicationCounters.cpu(), this.raw, this.state,
			stride * stride, page.values, page.lightBits);
	}

	float sample(int x, int z, Runnable check) {
		// Use only a 5-by-5 prefix, including on a worker previously used for a full tile.
		int stride = 1 + 2 * HALO;
		int center = HALO * stride + HALO;
		Arrays.fill(this.state, 0, stride * stride, (byte) 0);
		this.include(center, stride);
		this.prepare(x - HALO, z - HALO, stride, check, false);
		float height = this.smooth(this.first, center, stride);
		if (height < this.water) {
			this.queue(0, 0, x, z);
			this.filters(1);
			height = this.finish(0, height);
		}
		this.lastLight = (this.state[center] & LOCKED) == 0;
		return height;
	}

	boolean lastLight() { return this.lastLight; }

	/**
	 * Whether a pass is a rounded convex combination of its nine inputs. With every input of the stencil in
	 * [water + CLEARANCE, CEILING], the placement is then finite without the native filters.
	 */
	boolean convex() {
		for (float weight : this.weights) if (!(weight >= 0.0F && weight <= 1.0F)) return false;
		var levels = this.heightmap.levels();
		// Smoothing.make() fades from one to zero between these two heights.
		return this.weightSum >= 1.0F && this.smoothing.smoothingRate() >= 0.0F && this.smoothing.smoothingRate() <= 1.0F
			&& levels.ground(1) < levels.ground(120) && this.water == levels.water && this.units == levels.worldHeight
			&& this.water > 0.0F && this.water <= 1.0F && this.units > 0 && this.units < 1 << 24;
	}

	// Only the inner 3 by 3 needs placement marks and the first pass. An outer ring of one
	// request may be in the middle of another, so accumulate the union before sampling.
	private void include(int center, int stride) {
		for (int dz = -HALO; dz <= HALO; dz++) {
			int row = center + dz * stride;
			for (int dx = -HALO; dx <= HALO; dx++) {
				this.state[row + dx] |= Math.abs(dx) == HALO || Math.abs(dz) == HALO ? SUPPORT : MIDDLE;
			}
		}
	}

	private long prepare(int x0, int z0, int stride, Runnable check, boolean timed) {
		int count = stride * stride;
		for (int start = 0; start < count;) {
			check.run();
			int end = start + Math.min(BATCH, count - start);
			this.prepareBlock(x0, z0, stride, start, end);
			start = end;
		}
		this.lockDry(x0, z0, stride, check);
		long filled = timed ? PublicationCounters.cpu() : 0;
		for (int i = 0; i < count; i++) {
			if ((i & 4095) == 0) check.run();
			if ((this.state[i] & MIDDLE) != 0) this.first[i] = this.smooth(this.raw, i, stride);
		}
		return filled;
	}

	private void prepareBlock(int x0, int z0, int stride, int start, int end) {
		int asked = 0;
		for (int i = start; i < end; i++) {
			if (this.state[i] == 0) continue;
			this.ground[asked].reset();
			this.slots[asked] = i;
			this.xs[asked] = x0 + i % stride;
			this.zs[asked++] = z0 + i / stride;
		}
		if (asked == 0) return;
		try {
			this.terrain.lattice(this.ground, this.xs, this.zs, asked);
		} finally {
			this.terrain.reset();
		}
		int pending = 0;
		for (int j = 0; j < asked; j++) {
			int i = this.slots[j];
			// Match the native frame's float block height, then return to normalized units.
			float height = (float) (this.ground[j].height * (double) this.units) / this.units;
			this.raw[i] = height;
			if (height < this.water) this.queue(pending++, i, x0 + i % stride, z0 + i / stride);
		}
		if (pending == 0) return;
		this.filters(pending);
		for (int lane = 0; lane < pending; lane++) {
			int i = this.slots[lane];
			Cell marked = this.wet[lane];
			this.raw[i] = marked.height;
			this.state[i] |= SHORE;
			if ((this.state[i] & MIDDLE) != 0) {
				this.markShore(lane);
				if (marked.erosionMask) this.state[i] |= LOCKED;
			}
		}
	}

	// A sample keeps the channels of the last few squares, so a square is read to its end before the next.
	private void lockDry(int x0, int z0, int stride, Runnable check) {
		for (int top = 0, bottom; top < stride; top = bottom) {
			check.run();
			bottom = Math.min(stride, top + SQUARE - Math.floorMod(z0 + top, SQUARE));
			for (int left = 0, right; left < stride; left = right) {
				right = Math.min(stride, left + SQUARE - Math.floorMod(x0 + left, SQUARE));
				for (int z = top; z < bottom; z++) {
					for (int x = left; x < right; x++) {
						int i = z * stride + x;
						if ((this.state[i] & (MIDDLE | SHORE)) == MIDDLE) this.lockDry(i, x0 + x, z0 + z);
					}
				}
			}
		}
	}

	private void lockDry(int i, int x, int z) {
		if (this.heightmap.volcanoes() != null && this.heightmap.volcanoes().liveNear(x, z, 8) != null) {
			this.state[i] |= LOCKED;
			return;
		}
		this.cell.reset().height = this.raw[i];
		this.overlay.lock(this.cell, x, z, this.scratch);
		if (this.cell.erosionMask) this.state[i] |= LOCKED;
	}

	private void queue(int lane, int slot, int x, int z) {
		this.wet[lane].reset();
		this.slots[lane] = slot;
		this.xs[lane] = x;
		this.zs[lane] = z;
	}

	private void filters(int count) {
		try {
			this.terrain.filters(this.wet, this.xs, this.zs, count);
		} finally {
			this.terrain.reset();
		}
	}

	private void markShore(int lane) {
		Cell marked = this.wet[lane];
		float x = this.xs[lane], z = this.zs[lane];
		FluvialMarks.mark(this.overlay, this.heightmap, marked, x, z, this.scratch);
		VolcanoPopulator.modifyVolcanoType(marked, this.heightmap.levels());
		this.heightmap.applyClimate(marked, x, z, true);
		FluvialMarks.afterClimate(marked, this.heightmap, this.overlay.landTemperature());
	}

	// Rebuild from the post-smoothing wet set, which can include newly submerged columns.
	private float finish(int lane, float height) {
		this.markShore(lane);
		Cell marked = this.wet[lane];
		marked.height = height;
		this.heightmap.finishTerrain(marked, this.xs[lane], this.zs[lane]);
		return marked.height;
	}

	private float smooth(float[] source, int center, int stride) {
		float height = source[center];
		if ((this.state[center] & LOCKED) != 0) return height;
		float sum = 0.0F;
		int k = 0;
		for (int dz = -1; dz <= 1; dz++) {
			int row = center + dz * stride;
			for (int dx = -1; dx <= 1; dx++) {
				sum += this.weights[k++] * source[row + dx];
			}
		}
		return height - this.smoothing.modifier().getValueModifier(height)
			* ((height - sum / this.weightSum) * this.smoothing.smoothingRate());
	}
}
