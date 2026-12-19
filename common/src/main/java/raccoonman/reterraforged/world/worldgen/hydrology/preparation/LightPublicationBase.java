package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Smoothing;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativePublicationSurvey.Page;

/**
 * Worker-local pre-compose heights. The caller certifies the tile including the two-block apron.
 * A first-pass value depends only on raw heights, even when another requested point shares its stencil.
 */
final class LightPublicationBase implements NativePublicationSurvey.Renderer {
	private static final int HALO = 2;
	private static final byte SUPPORT = 1, MIDDLE = 2, LOCKED = 4;
	private final Heightmap heightmap;
	private final FluvialOverlay overlay;
	private final Object scratch;
	private final Cell geometry = new Cell.GeometrySample();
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
		// Renderer, two cells, overlay scratch, smoothing, nine weights and array headers.
		return 4096L + (2L * Float.BYTES + 1) * cells(side);
	}

	private static int cells(int side) {
		if (side < 1) throw new IllegalArgumentException("Empty publication tile");
		int stride = Math.addExact(side, 2 * HALO);
		return Math.multiplyExact(stride, stride);
	}

	LightPublicationBase(GeneratorContext context, FluvialOverlay overlay, int side) {
		this.side = side;
		this.heightmap = context.generator.getHeightmap();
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
		int rank = 0;
		for (int word = 0; word < page.bits.length; word++) {
			if ((word & 3) == 0) check.run();
			for (long bits = page.bits[word]; bits != 0; bits &= bits - 1) {
				int i = (word << 6) + Long.numberOfTrailingZeros(bits);
				int x = i % this.side, z = i / this.side;
				int center = (z + HALO) * stride + x + HALO;
				float height = this.finish(center, stride, x0 + x, z0 + z);
				page.values[rank++] = height;
				finite &= Float.isFinite(height);
				if (page.lightBits != null && (this.state[center] & LOCKED) == 0) {
					page.lightBits[word] |= 1L << i;
				}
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
		float height = this.finish(center, stride, x, z);
		this.lastLight = (this.state[center] & LOCKED) == 0;
		return height;
	}

	boolean lastLight() { return this.lastLight; }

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
		for (int i = 0; i < count; i++) {
			if ((i & 255) == 0) check.run();
			if (this.state[i] == 0) continue;
			int x = x0 + i % stride, z = z0 + i / stride;
			boolean middle = (this.state[i] & MIDDLE) != 0;
			this.heightmap.applyLatticeTerrain(this.geometry.reset(), x, z);
			// Match the native frame's float block height, then return to normalized units.
			float height = (float) (this.geometry.height * (double) this.units) / this.units;
			if (height < this.water) {
				this.heightmap.applyTerrainForFilters(this.cell.reset(), x, z);
				height = this.cell.height;
				if (middle) this.markShore(x, z);
			} else if (middle) {
				this.cell.reset().height = height;
				this.overlay.mark(this.cell, x, z, this.scratch);
			}
			this.raw[i] = height;
			if (middle && this.cell.erosionMask) this.state[i] |= LOCKED;
		}
		long filled = timed ? PublicationCounters.cpu() : 0;
		for (int i = 0; i < count; i++) {
			if ((i & 4095) == 0) check.run();
			if ((this.state[i] & MIDDLE) != 0) this.first[i] = this.smooth(this.raw, i, stride);
		}
		return filled;
	}

	private void markShore(int x, int z) {
		FluvialMarks.mark(this.overlay, this.heightmap, this.cell, x, z, this.scratch);
		VolcanoPopulator.modifyVolcanoType(this.cell, this.heightmap.levels());
		this.heightmap.applyClimate(this.cell, x, z, true);
		FluvialMarks.afterClimate(this.cell, this.heightmap, this.overlay.landTemperature());
	}

	private float finish(int center, int stride, int x, int z) {
		float height = this.smooth(this.first, center, stride);
		if (height < this.water) {
			// Rebuild the marked cell on demand, including for a newly submerged column.
			this.heightmap.applyTerrainForFilters(this.cell.reset(), x, z);
			this.markShore(x, z);
			this.cell.height = height;
			this.heightmap.finishTerrain(this.cell, x, z);
			height = this.cell.height;
		}
		return height;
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
