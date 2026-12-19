package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ThreadFactory;
import java.util.function.LongSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.concurrent.Resource;
import raccoonman.reterraforged.config.PerformanceConfig;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SeamDemand;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TerraceDrainage;

/** Exact block terrain on the sampled ownership mask. The solve coordinator owns this source. */
final class TerrainBlockSource implements TerraceDrainage.ParallelHeightSource, AutoCloseable {
	private static final int PREFILL_BATCH = 8;
	private static final long PREFILL_BYTES = 32L << 20;
	private static final long PREFILL_MARGIN = 256L << 20;

	private final Heightmap heightmap;
	private final PreparationLattice lattice;
	private final byte[] kind;
	private final byte[] owned;
	private final int units;
	private final RowParallel rows;
	private final SolveControl control;
	private final ThreadFactory threads;
	private final TerrainFrameCache frames;
	private final Options options;
	private final int prefillWorkers;
	private final boolean coastal;
	private final Cell point;
	private boolean closed;
	private boolean prefillTried;
	private SeamDemand seamDemand;

	@Override public void traceSeams(SeamDemand trace) { this.seamDemand = trace; }

	TerrainBlockSource(Heightmap heightmap, PreparationLattice lattice, LatticeSampler.Sampled sampled,
		int workers, SolveControl control, ThreadFactory threads) {
		this(heightmap, lattice, sampled, workers, control, threads, Options.NONE);
	}

	TerrainBlockSource(Heightmap heightmap, PreparationLattice lattice, LatticeSampler.Sampled sampled,
		int workers, SolveControl control, ThreadFactory threads, Options options) {
		this.heightmap = heightmap;
		this.control = Objects.requireNonNull(control, "preparation solve control");
		this.options = options;
		this.frames = new TerrainFrameCache(options.scratch);
		this.prefillWorkers = Math.min(workers, Math.max(1, Runtime.getRuntime().availableProcessors() - 2));
		this.lattice = lattice;
		this.kind = sampled.nodeKind();
		this.owned = sampled.owned();
		this.units = sampled.unitsPerNormalized();
		this.rows = new RowParallel(workers, threads, this.control);
		this.threads = threads;
		this.coastal = heightmap.coastalProfile() != null;
		this.point = this.coastal ? new Cell.GeometrySample() : new Cell();
	}

	@Override
	public float height(int x, int z) {
		this.requireOpen();
		int j = this.nearestNode(z, this.lattice.originZ(), this.lattice.height());
		return j < 0 ? Float.NaN : this.height(this.point, x, z, j * this.lattice.width());
	}

	@Override
	public TerraceDrainage.HeightSource pointSampler() {
		Cell cell = this.coastal ? new Cell.GeometrySample() : new Cell();
		return (x, z) -> {
			this.requireOpen();
			int j = this.nearestNode(z, this.lattice.originZ(), this.lattice.height());
			return j < 0 ? Float.NaN : this.height(cell, x, z, j * this.lattice.width());
		};
	}

	/** The exact unfiltered block input to RealisticFluvialOverlay's read layer. */
	double rillBaseHeight(int x, int z) {
		this.requireOpen();
		int j = this.nearestNode(z, this.lattice.originZ(), this.lattice.height());
		return j < 0 ? Double.NaN : this.normalizedHeight(this.point, x, z, j * this.lattice.width()) * (double) this.units;
	}

	@Override
	public void prefillFrames(int x0, int z0, int stride, int tilesX, int tilesZ) {
		this.requireOpen();
		if (!this.options.prefetch || this.options.scratch == null || this.prefillTried) return;
		this.prefillTried = true;
		long bounds = (long) tilesX * tilesZ;
		long edge = (long) stride + 1;
		if (stride < 1 || edge > TerrainFrameCache.MAX_BUFFER_BYTES / Float.BYTES
				|| edge * edge > TerrainFrameCache.MAX_BUFFER_BYTES / Float.BYTES
				|| tilesX < 1 || tilesZ < 1 || bounds > Integer.MAX_VALUE) return;
		int count = (int) (edge * edge);
		int bytes = count * Float.BYTES;
		int maxFrames = (int) Math.min(TerrainFrameCache.MAX_FRAMES, TerrainScratch.ISLAND_BYTES / bytes);
		try (var heap = this.options.heap.open()) {
			if (!this.admitPrefillHeap(heap, 0)) return;
			int[] panels = new int[(int) Math.min(bounds, maxFrames)];
			int selected = 0;
			for (int tz = 0; tz < tilesZ; tz++) {
				this.checkPrefill();
				long z = z0 + (long) tz * stride;
				int firstZ = this.firstNode(z, this.lattice.originZ(), this.lattice.height());
				int afterZ = this.afterNode(z + stride, this.lattice.originZ(), this.lattice.height());
				for (int tx = 0; tx < tilesX; tx++) {
					long x = x0 + (long) tx * stride;
					int firstX = this.firstNode(x, this.lattice.originX(), this.lattice.width());
					int afterX = this.afterNode(x + stride, this.lattice.originX(), this.lattice.width());
					if (this.intersectsMask(firstX, afterX, firstZ, afterZ)) {
						if (selected == panels.length || x + stride > Integer.MAX_VALUE || z + stride > Integer.MAX_VALUE) return;
						panels[selected++] = tz * tilesX + tx;
					}
				}
			}
			if (selected == 0 || !this.frames.reservePrefill((long) bytes * selected)) return;
			int batchSize = Math.min(PREFILL_BATCH, selected);
			float[][] batch = new float[batchSize][count];
			SolveControl active = this.control instanceof LiveSolveControl live
				? new CappedControl(live, this.prefillWorkers) : this.control;
			try (var prefillRows = new RowParallel(this.prefillWorkers, this.threads, active)) {
				for (int first = 0; first < selected; first += batchSize) {
					this.checkPrefill();
					int n = Math.min(batchSize, selected - first);
					if (!this.admitPrefillHeap(heap, (long) bytes * batchSize)
							|| !this.frames.admitBatch((long) bytes * n)) return;
					int frameEdge = (int) edge;
					int start = first;
					var trace = this.seamDemand;
					SeamDemand.Frame[] costs = trace == null ? null : new SeamDemand.Frame[n];
					if (costs != null) Arrays.setAll(costs, ignored -> new SeamDemand.Frame());
					prefillRows.forRows(n * frameEdge, (from, to) -> {
						try (var scratch = this.coastal ? Resource.<Cell>empty() : Cell.getResource()) {
							Cell cell = this.coastal ? new Cell.GeometrySample() : scratch.get();
							for (int row = from; row < to;) {
								int frame = row / frameEdge;
								int rowStart = frame * frameEdge;
								int stop = Math.min(to, rowStart + frameEdge);
								int panel = panels[start + frame];
								long begin = costs == null ? 0 : trace.cpu();
								this.fillRows(cell, x0 + panel % tilesX * stride, z0 + panel / tilesX * stride,
									frameEdge, batch[frame], row - rowStart, stop - rowStart);
								if (costs != null) costs[frame].add(trace.cpu() - begin);
								row = stop;
							}
						}
					});
					if (costs != null) for (int i = 0; i < n; i++) {
						int panel = panels[start + i];
						this.seamDemand.frame(x0 + panel % tilesX * stride, z0 + panel / tilesX * stride,
							frameEdge, batch[i], false, true, costs[i]);
					}
					if (!this.frames.admitBatch((long) bytes * n)) return;
					for (int frame = 0; frame < n; frame++) {
						this.checkPrefill();
						int panel = panels[first + frame];
						if (!this.frames.remember(x0 + panel % tilesX * stride, z0 + panel / tilesX * stride,
								frameEdge, count, batch[frame])) return;
					}
				}
			} finally {
				this.frames.endBatch();
			}
		} catch (CancellationException cancelled) {
			this.frames.close();
			throw cancelled;
		}
	}

	private boolean admitPrefillHeap(HeapReservations.Reservation heap, long allocated) {
		var baseline = this.options.heap.snapshot();
		long available = this.options.available.getAsLong();
		try {
			heap.admitSolve(PREFILL_BYTES + PREFILL_MARGIN - allocated, PREFILL_BYTES, allocated,
				PREFILL_MARGIN, available, baseline);
			return true;
		} catch (HeapReservations.Shortage refused) {
			return false;
		}
	}

	@Override
	public void loadFrame(int x0, int z0, int edge, float[] destination) {
		this.requireOpen();
		if (edge < 0 || (long) edge * edge > destination.length) {
			throw new IllegalArgumentException("Frame does not fit destination");
		}
		int count = edge * edge;
		this.control.check();
		var trace = this.seamDemand;
		var cost = trace == null ? null : new SeamDemand.Frame();
		Thread caller = Thread.currentThread();
		long begin = trace == null ? 0 : trace.cpu();
		if (this.frames.read(x0, z0, edge, count, destination)) {
			if (trace != null) {
				cost.add(trace.cpu() - begin);
				trace.frame(x0, z0, edge, destination, true, false, cost);
			}
			return;
		}
		this.rows.forRows(edge, (from, to) -> {
			boolean leaf = cost != null && Thread.currentThread() != caller;
			long taskStart = leaf ? trace.cpu() : 0;
			try (var scratch = this.coastal ? Resource.<Cell>empty() : Cell.getResource()) {
				Cell cell = this.coastal ? new Cell.GeometrySample() : scratch.get();
				this.fillRows(cell, x0, z0, edge, destination, from, to);
			}
			if (leaf) cost.add(trace.cpu() - taskStart);
		});
		this.frames.remember(x0, z0, edge, count, destination);
		if (trace != null) {
			cost.add(trace.cpu() - begin);
			trace.frame(x0, z0, edge, destination, false, false, cost);
		}
	}

	private void fillRows(Cell cell, int x0, int z0, int edge, float[] destination, int from, int to) {
		for (int z = from; z < to; z++) {
			int worldZ = z0 + z;
			int j = this.nearestNode(worldZ, this.lattice.originZ(), this.lattice.height());
			int start = z * edge;
			if (j < 0) {
				Arrays.fill(destination, start, start + edge, Float.NaN);
				continue;
			}
			int row = j * this.lattice.width();
			for (int x = 0; x < edge; x++) {
				destination[start + x] = this.height(cell, x0 + x, worldZ, row);
			}
		}
	}

	private float height(Cell cell, int x, int z, int row) {
		return this.normalizedHeight(cell, x, z, row) * this.units;
	}

	private float normalizedHeight(Cell cell, int x, int z, int row) {
		int i = this.nearestNode(x, this.lattice.originX(), this.lattice.width());
		if (i < 0 || !this.hasTerrain(row + i)) return Float.NaN;
		this.heightmap.applyLatticeTerrain(cell.reset(), x, z);
		return cell.height;
	}

	private boolean hasTerrain(int index) {
		return this.owned[index] != 0 && this.kind[index] != HydrologyInput.OUTSIDE;
	}

	private boolean intersectsMask(int firstX, int afterX, int firstZ, int afterZ) {
		int width = this.lattice.width();
		for (int z = firstZ; z < afterZ; z++) {
			int row = z * width;
			for (int x = firstX; x < afterX; x++) if (this.hasTerrain(row + x)) return true;
		}
		return false;
	}

	// The interval of nearest nodes on one frame axis, with ties belonging to the upper node.
	private int firstNode(long lower, int origin, int count) {
		return (int) Math.min(count, this.roundedNode(Math.max(0L, lower - origin)));
	}

	private int afterNode(long upper, int origin, int count) {
		return upper < origin ? 0 : (int) Math.min(count, this.roundedNode(upper - origin) + 1);
	}

	private int nearestNode(int coordinate, int origin, int count) {
		long delta = (long) coordinate - origin;
		if (delta < 0) return -1;
		long node = this.roundedNode(delta);
		return node < count ? (int) node : -1;
	}

	private long roundedNode(long delta) {
		return (delta + this.lattice.spacing() / 2) / this.lattice.spacing();
	}

	private void checkPrefill() {
		if (Thread.currentThread().isInterrupted()) throw new CancellationException("Raw terrain prefill interrupted");
		this.control.check();
	}

	private void requireOpen() {
		if (this.closed) throw new IllegalStateException("Terrain block source is closed");
	}

	@Override
	public void close() {
		if (this.closed) return;
		this.closed = true;
		try {
			this.rows.close();
		} finally {
			this.frames.close();
		}
	}

	record Options(@Nullable TerrainScratch scratch, boolean prefetch, HeapReservations heap, LongSupplier available) {
		static final Options NONE = new Options(null, false, HeapReservations.shared(), AdmissionCollector::freeHeap);

		static Options configured(long seed, ArtifactFingerprint terrain, HeapReservations heap, LongSupplier available) {
			var scratch = TerrainScratch.configured(seed, terrain);
			return new Options(scratch, scratch != null && PerformanceConfig.readPrefetchExactHeights(), heap, available);
		}
	}

	private record CappedControl(LiveSolveControl delegate, int cap) implements LiveSolveControl {
		@Override public boolean cancelled() { return this.delegate.cancelled(); }
		@Override public void progress(String stage, double fraction) { this.delegate.progress(stage, fraction); }
		@Override public void violation(String message) { this.delegate.violation(message); }
		@Override public int threadPriority() { return this.delegate.threadPriority(); }
		@Override public int checkpoint(boolean await) { return Math.min(this.cap, this.delegate.checkpoint(await)); }
	}

}
