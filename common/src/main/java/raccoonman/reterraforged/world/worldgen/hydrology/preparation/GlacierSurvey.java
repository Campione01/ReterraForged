package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.CancellationException;
import it.unimi.dsi.fastutil.ints.IntSet;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.PlacementChunks;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.PlacementHeights;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptivePlacementBase.Layout;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FilterMark;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierBasins;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Each worker filters a whole native tile in its original order. Adjacent tiles share their unfiltered chunks. */
final class GlacierSurvey implements GlacierBasins.Floor, AutoCloseable {
	private static final String PART = "ice-survey";
	private final GeneratorContext context;
	private final RealisticFluvialOverlay overlay;
	private final Layout layout;
	private final Lease lease;
	private final RowParallel workers;
	private final SolveControl control;
	private final FluvialReader reader;
	private final FilterMark.Divides divides;
	private final RillPlan rills;
	private final int size, border;
	private final double units;
	private Lane[] lanes;
	private long reserved;

	private record Lane(PlacementHeights heights, float[] core, BlockSample point) {}

	GlacierSurvey(GeneratorContext context, RealisticFluvialOverlay overlay, Layout layout, RowParallel workers,
			FluvialReader reader, RillPlan rills, SolveControl control) {
		this.context = context;
		this.overlay = overlay;
		this.layout = layout;
		this.lease = control.riverLease();
		this.workers = workers;
		this.control = control;
		this.reader = reader;
		this.divides = FluvialMarks.lakeDivides(context.generator.getHeightmap());
		this.rills = rills;
		this.size = layout.blocks().size();
		this.border = layout.blocks().border();
		this.units = context.generator.getHeightmap().levels().worldHeight;
	}

	// The reader and the publisher's valley workspace must have their claims before the optional lanes.
	private void openLanes() {
		long budget = NativeAdaptivePlacementBase.tileWorkspaceBytes(this.context, this.layout);
		long planes = PlacementHeights.laneBytes(this.layout.blocks().total(), this.context.preset.filters().erosion.isPhacelle());
		long lane = planes + (long) this.size * this.size * Float.BYTES + (256L << 10);
		long minimum = NativeAdaptivePlacementBase.coastalWorkspaceBytes(this.context) + budget + lane;
		this.lease.reserveRequired(PART, minimum);
		this.reserved = minimum;
		int count = 1, limit = Math.min(this.workers.threads(), this.layout.cacheTiles());
		while (count < limit && this.lease.reserveIfFree(PART, lane)) {
			this.reserved += lane;
			count++;
		}
		int capacity = this.layout.sharedChunks(this.context, budget, this.layout.cacheTiles());
		var chunks = new PlacementChunks(this.context.generator.getHeightmap(), this.overlay, capacity);
		this.lanes = new Lane[count];
		for (int i = 0; i < this.lanes.length; i++) {
			var heights = new PlacementHeights(this.context, chunks, this.layout.tileSize(), this.layout.borderChunks());
			this.lanes[i] = new Lane(heights, new float[this.size * this.size], new BlockSample());
		}
	}

	@Override public void close() {
		if (this.reserved != 0) this.lease.releaseReserved(PART, this.reserved);
	}

	@Override public void read(int x, int z, int width, byte[] wanted, double[] ground) {
		read(x, z, width, wanted, ground, null, null, null);
	}

	void read(int x, int z, int width, byte[] wanted, double[] ground, long[] inputs, IntSet banks, FluvialReader bed) {
		if (inputs != null && banks != null) {
			var point = new BlockSample();
			for (int i = 0; i < inputs.length; i++) {
				long input = inputs[i];
				if (input == 0 || !banks.contains((int) (input >>> 32) - 1)) continue;
				double base = Float.intBitsToFloat((int) input) * this.units;
				ground[i] = dry(bed, this.rills, this.divides, point, x + i % width, z + i / width, base);
			}
			return;
		}
		if (this.lanes == null) openLanes();
		var read = this.reader.header().read;
		boolean shores = this.context.preset.glaciersEnabled() && read.glaciers && read.gradedFills;
		int minX = Math.floorDiv(x, this.size), minZ = Math.floorDiv(z, this.size);
		int height = wanted.length / width;
		int nx = Math.floorDiv(x + width - 1, this.size) - minX + 1;
		int nz = Math.floorDiv(z + height - 1, this.size) - minZ + 1;
		this.workers.forLanes(this.lanes.length, nx * nz, (lane, i) -> {
			int tx = minX + i % nx, tz = minZ + i / nx;
			int left = tx * this.size, top = tz * this.size;
			int x1 = Math.min(x + width, left + this.size), z1 = Math.min(z + height, top + this.size);
			var work = this.lanes[lane];
			boolean rendered = false;
			for (int pz = Math.max(z, top); pz < z1; pz++) {
				for (int px = Math.max(x, left); px < x1; px++) {
					int index = (pz - z) * width + px - x;
					if (wanted[index] <= 0 && wanted[index] != FRINGE) continue;
					if (!rendered) {
						if (!NativeAdaptivePlacementBase.unaliased(left - this.border, top - this.border)
								|| !NativeAdaptivePlacementBase.unaliased(left + this.size + this.border - 1, top + this.size + this.border - 1)) {
							ground[index] = Double.NaN;
							continue;
						}
						work.heights.render(tx, tz, work.core, this::check);
						rendered = true;
					}
					float base = work.core[(pz - top) * this.size + px - left];
					if (!Float.isFinite(base)) throw new Refusal(Reason.MISSING_SURFACE, "Nonfinite filtered native terrain at " + px + ", " + pz);
					ground[index] = dry(this.reader, this.rills, this.divides, work.point, px, pz, base * this.units);
					if ((inputs != null || banks != null) && Double.isFinite(ground[index])) {
						int lake = GlacierBasins.bankLake(work.point, px, pz);
						if (lake < 0) continue;
						// Until ice is laid, its word can hold the exact filtered input and the outline it belongs to.
						if (inputs != null) inputs[index] = (long) (lake + 1) << 32 | Integer.toUnsignedLong(Float.floatToRawIntBits(base));
						else if (banks.contains(lake)) ground[index] = dry(bed, this.rills, this.divides, work.point, px, pz, base * this.units);
						continue;
					}
					if (shores && work.point.owned && work.point.landform == BlockSample.LAKE
							&& work.point.lake >= 0 && Double.isFinite(work.point.water)) {
						GlacierBasins.Floor.lake(wanted, ground, index, work.point.lake, work.point.water);
					} else if (wanted[index] == FRINGE && work.point.owned) {
						var rill = work.point.placedRill(this.rills, px, pz);
						if (rill != null || Double.isFinite(work.point.water)) {
							wanted[index] = rill == null && work.point.landform == BlockSample.CHANNEL ? CHANNEL : SEAL;
							ground[index] = rill == null ? Math.floor((float) work.point.water) : rill.waterY();
						}
					}
				}
			}
		});
	}

	static double dry(FluvialReader reader, RillPlan rills, FilterMark.Divides divides, BlockSample point, int x, int z, double base) {
		reader.sampleForPlacement(x, z, base, point, true, rills, divides);
		if (!point.owned || Double.isFinite(point.water) || point.entrenched >= 0
				|| point.exactColumn != null && point.exactColumn.overridesPlacement()
				|| point.placedRill(rills, x, z) != null) return Double.NaN;
		return point.height;
	}

	private void check() {
		if (Thread.currentThread().isInterrupted()) throw new CancellationException("Ice survey interrupted");
		if (this.control instanceof LiveSolveControl live) live.checkpoint(false);
	}
}
