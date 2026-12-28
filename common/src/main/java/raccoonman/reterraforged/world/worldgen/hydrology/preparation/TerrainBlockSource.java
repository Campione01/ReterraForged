package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ThreadFactory;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.config.PerformanceConfig;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.TerrainBatch;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeltas;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SeamDemand;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Exact block terrain on the sampled ownership mask. The solve coordinator owns this source. */
final class TerrainBlockSource implements RiverDeltas.ParallelSeaFloor, AutoCloseable {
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
	private final PointSampler point;
	private final ConcurrentLinkedQueue<FrameBatch> idle = new ConcurrentLinkedQueue<>();
	private BatchTrace batchTrace;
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
		if (options.pages != null) {
			options.pages.requireRaw();
			long scale = options.pages.source.revision().identity().terrain().scaleBits();
			if (scale != Double.doubleToRawLongBits(this.units)) throw new IllegalArgumentException("Different height scale");
		}
		this.rows = new RowParallel(workers, threads, this.control);
		this.threads = threads;
		this.coastal = heightmap.coastalProfile() != null;
		this.point = new PointSampler();
	}

	@Override
	public float height(int x, int z) {
		return this.point.height(x, z);
	}

	@Override
	public float seaHeight(int x, int z) {
		this.requireOpen();
		return this.point.evaluate(x, z) * this.units;
	}

	@Override
	public RiverDeltas.ShoreColumns pointSampler() {
		return new PointSampler();
	}

	/** The exact unfiltered block input to RealisticFluvialOverlay's read layer. */
	double rillBaseHeight(int x, int z) {
		return this.point.rillBaseHeight(x, z);
	}

	@FunctionalInterface
	interface RillHeight {
		double at(int x, int z);
	}

	RillHeight rillSampler() {
		return new PointSampler()::rillBaseHeight;
	}

	@Override
	public void prefillFrames(int x0, int z0, int stride, int tilesX, int tilesZ) {
		this.requireOpen();
		if (!this.options.prefetch || (this.options.scratch == null && this.options.pages == null) || this.prefillTried) return;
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
			if (selected == 0 || (this.options.pages == null && !this.frames.reservePrefill((long) bytes * selected))) return;
			int batchSize = Math.min(PREFILL_BATCH, selected);
			float[][] batch = new float[batchSize][count];
			SolveControl active = this.control instanceof LiveSolveControl live
				? new CappedControl(live, this.prefillWorkers) : this.control;
			try (var prefillRows = new RowParallel(this.prefillWorkers, this.threads, active)) {
				for (int first = 0; first < selected; first += batchSize) {
					this.checkPrefill();
					int n = Math.min(batchSize, selected - first);
					if (!this.admitPrefillHeap(heap, (long) bytes * batchSize)
							|| (this.options.pages == null && !this.frames.admitBatch((long) bytes * n))) return;
					int frameEdge = (int) edge;
					int start = first;
					var trace = this.seamDemand;
					SeamDemand.Frame[] costs = trace == null ? null : new SeamDemand.Frame[n];
					if (costs != null) Arrays.setAll(costs, ignored -> new SeamDemand.Frame());
					prefillRows.forRows(n * frameEdge, (from, to) -> {
						try (var samples = this.borrow()) {
							for (int row = from; row < to;) {
								int frame = row / frameEdge;
								int rowStart = frame * frameEdge;
								int stop = Math.min(to, rowStart + frameEdge);
								int panel = panels[start + frame];
								long begin = costs == null ? 0 : trace.cpu();
								this.fillRows(samples, x0 + panel % tilesX * stride, z0 + panel / tilesX * stride,
									frameEdge, batch[frame], row - rowStart, stop - rowStart, false);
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
					if (this.options.pages != null) continue;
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
		if (this.options.pages == null && this.frames.read(x0, z0, edge, count, destination)) {
			if (trace != null) {
				cost.add(trace.cpu() - begin);
				trace.frame(x0, z0, edge, destination, true, false, cost);
			}
			return;
		}
		this.rows.forRows(edge, (from, to) -> {
			boolean leaf = cost != null && Thread.currentThread() != caller;
			long taskStart = leaf ? trace.cpu() : 0;
			try (var samples = this.borrow()) {
				this.fillRows(samples, x0, z0, edge, destination, from, to, true);
			}
			if (leaf) cost.add(trace.cpu() - taskStart);
		});
		if (this.options.pages == null) this.frames.remember(x0, z0, edge, count, destination);
		if (trace != null) {
			cost.add(trace.cpu() - begin);
			trace.frame(x0, z0, edge, destination, false, false, cost);
		}
	}

	@FunctionalInterface
	interface BatchTrace {
		void sampled(int columns, long duplicates);
		default void scalar() {}
	}

	/** Installed by the coordinator between dispatches. Calls come from the actual sampling lane. */
	void traceBatches(@Nullable BatchTrace trace) {
		this.batchTrace = trace;
	}

	private Cell newCell() {
		return this.coastal ? new Cell.GeometrySample() : new Cell();
	}

	/** Finish a single miss before returning to the page publisher. The run's
	 * combined probe already covers interruption, work cancellation and revocation. */
	private float scalar(Cell cell, int x, int z) {
		this.heightmap.applyLatticeTerrain(cell.reset(), x, z);
		var probe = this.options.pointCancelled;
		if (probe == null ? this.control.cancelled() : probe.getAsBoolean()) {
			throw new CancellationException("Terrain sampling cancelled");
		}
		if (this.batchTrace != null) this.batchTrace.scalar();
		return cell.height;
	}

	/** One private cell and page memory per reader. A point lookup never creates frame scratch. */
	private final class PointSampler implements RiverDeltas.ShoreColumns, RawHeightPages.Evaluator {
		private final Cell cell = newCell();
		private final @Nullable RawHeightPages.Reader pages = options.pages == null ? null : options.pages.reader();

		double rillBaseHeight(int x, int z) {
			requireOpen();
			int j = nearestNode(z, lattice.originZ(), lattice.height());
			return j < 0 ? Double.NaN : normalizedHeight(this, x, z, j * lattice.width()) * (double) units;
		}

		@Override public float height(int x, int z) {
			requireOpen();
			int j = nearestNode(z, lattice.originZ(), lattice.height());
			return j < 0 ? Float.NaN : normalizedHeight(this, x, z, j * lattice.width()) * units;
		}

		/** Consecutive columns of one page share a pin and a batch, a lone missing column stays scalar. */
		@Override public void heights(int[] x, int[] z, int count, float[] heights) {
			requireOpen();
			try (var batch = borrow()) {
				long page = 0;
				int n = 0;
				for (int i = 0; i < count; i++) {
					int j = nearestNode(z[i], lattice.originZ(), lattice.height());
					if (j < 0 || !allowed(x[i], j * lattice.width())) {
						heights[i] = Float.NaN;
						continue;
					}
					long address = options.pages == null ? 0 : RawHeightKey.address(x[i], z[i]);
					if (n == FrameBatch.SIZE || (n > 0 && address != page)) {
						batch.flush(n, true, heights);
						n = 0;
					}
					page = address;
					batch.x[n] = x[i];
					batch.z[n] = z[i];
					batch.destination[n++] = i;
				}
				if (n != 0) batch.flush(n, true, heights);
			}
		}

		@Override public void seaHeights(int[] x, int[] z, int count, float[] heights) {
			requireOpen();
			// As in seaHeight, the unclaimed sea has neither an ownership mask nor a raw page.
			try (var batch = borrow()) {
				for (int first = 0; first < count; first += FrameBatch.SIZE) {
					int n = Math.min(FrameBatch.SIZE, count - first);
					System.arraycopy(x, first, batch.x, 0, n);
					System.arraycopy(z, first, batch.z, 0, n);
					batch.evaluateAll(n);
					for (int i = 0; i < n; i++) heights[first + i] = batch.values[i] * units;
				}
			}
		}

		/** On the calling worker, without the coordinator's frame cache and without a trace of its own. */
		@Override public void loadFrame(int x0, int z0, int edge, float[] destination) {
			requireOpen();
			if (edge < 0 || (long) edge * edge > destination.length) {
				throw new IllegalArgumentException("Frame does not fit destination");
			}
			try (var batch = borrow()) {
				fillRows(batch, x0, z0, edge, destination, 0, edge, true);
			}
		}

		@Override public float evaluate(int x, int z) {
			return scalar(this.cell, x, z);
		}
	}

	private final class FrameBatch extends RawHeightPages.RawBatch implements AutoCloseable {
		private static final int SIZE = 256;
		private final float[] xs = new float[SIZE], zs = new float[SIZE];
		private final Cell[] cells = new Cell[SIZE];
		private final int[] destination = new int[SIZE];
		private TerrainBatch kernel;
		private boolean measured;

		FrameBatch() { super(SIZE); }

		@Override void evaluateMissing(int count) {
			if (count == 1) {
				int lane = this.missing[0];
				if (this.cells[0] == null) this.cells[0] = newCell();
				this.values[lane] = scalar(this.cells[0], this.x[lane], this.z[lane]);
				return;
			}
			var trace = batchTrace;
			if (this.kernel == null || this.measured != (trace != null)) {
				this.measured = trace != null;
				this.kernel = new TerrainBatch(heightmap, SIZE, this.measured);
			}
			for (int i = 0; i < count; i++) {
				int lane = this.missing[i];
				this.xs[i] = this.x[lane];
				this.zs[i] = this.z[lane];
				if (this.cells[i] == null) this.cells[i] = newCell();
				this.cells[i].reset();
			}
			this.kernel.lattice(this.cells, this.xs, this.zs, count);
			if (control.cancelled()) throw new CancellationException("Terrain sampling cancelled");
			if (trace != null) trace.sampled(count, this.kernel.duplicateEvaluations());
			for (int i = 0; i < count; i++) this.values[this.missing[i]] = this.cells[i].height;
		}

		void flush(int count, boolean consume, float[] output) {
			if (options.pages == null) this.evaluateAll(count);
			else options.pages.rawBatch(this, count, consume);
			for (int i = 0; i < count; i++) output[this.destination[i]] = this.values[i] * units;
		}

		@Override public void close() {
			if (this.kernel != null) this.kernel.reset();
			idle.add(this);
		}
	}

	private FrameBatch borrow() {
		var batch = this.idle.poll();
		return batch == null ? new FrameBatch() : batch;
	}

	/** Finishes one page before the next, so a band of eight rows pins each page once and not once per row. */
	private void fillRows(FrameBatch batch, int x0, int z0, int edge, float[] destination, int from, int to, boolean consume) {
		int n = 0;
		for (int top = from, bottom; top < to; top = bottom) {
			bottom = Math.min(to, top + RawHeightKey.EDGE - Math.floorMod(z0 + top, RawHeightKey.EDGE));
			for (int left = 0, right; left < edge; left = right) {
				right = Math.min(edge, left + RawHeightKey.EDGE - Math.floorMod(x0 + left, RawHeightKey.EDGE));
				n = this.fillPage(batch, n, x0, z0, edge, destination, left, right, top, bottom, consume);
				if (n != 0 && this.options.pages != null) {
					batch.flush(n, consume, destination);
					n = 0;
				}
			}
		}
		if (n != 0) batch.flush(n, consume, destination);
	}

	/** Adds the columns of one page to the n that wait in the batch, and returns how many wait then. Ineligible sites do
	 * not acquire a page or occupy a sampling lane. */
	private int fillPage(FrameBatch batch, int n, int x0, int z0, int edge, float[] destination, int left, int right,
			int top, int bottom, boolean consume) {
		for (int z = top; z < bottom; z++) {
			int worldZ = z0 + z;
			int j = this.nearestNode(worldZ, this.lattice.originZ(), this.lattice.height());
			int start = z * edge;
			if (j < 0) {
				Arrays.fill(destination, start + left, start + right, Float.NaN);
				continue;
			}
			int row = j * this.lattice.width();
			for (int x = left; x < right; x++) {
				int worldX = x0 + x;
				if (!this.allowed(worldX, row)) {
					destination[start + x] = Float.NaN;
					continue;
				}
				if (n == FrameBatch.SIZE) {
					batch.flush(n, consume, destination);
					n = 0;
				}
				batch.x[n] = worldX;
				batch.z[n] = worldZ;
				batch.destination[n++] = start + x;
			}
		}
		return n;
	}

	private float normalizedHeight(PointSampler sampler, int x, int z, int row) {
		if (!this.allowed(x, row)) return Float.NaN;
		return sampler.pages == null ? sampler.evaluate(x, z) : sampler.pages.raw(x, z, true, sampler);
	}

	private boolean allowed(int x, int row) {
		int i = this.nearestNode(x, this.lattice.originX(), this.lattice.width());
		return i >= 0 && this.hasTerrain(row + i);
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
			this.idle.clear();
			this.frames.close();
		}
	}

	record Options(@Nullable TerrainScratch scratch, boolean prefetch, HeapReservations heap, LongSupplier available,
			@Nullable RawHeightPages.Access pages, @Nullable BooleanSupplier pointCancelled) {
		Options(TerrainScratch scratch, boolean prefetch, HeapReservations heap, LongSupplier available) {
			this(scratch, prefetch, heap, available, null, null);
		}

		Options withPointCancellation(BooleanSupplier cancelled) {
			return new Options(this.scratch, this.prefetch, this.heap, this.available, this.pages, cancelled);
		}

		/** The preparation owner retains the pool through the last rill read. */
		Options withPages(RawHeightPages.Access pages) {
			return new Options(this.scratch, this.prefetch, this.heap, this.available, pages, this.pointCancelled);
		}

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
