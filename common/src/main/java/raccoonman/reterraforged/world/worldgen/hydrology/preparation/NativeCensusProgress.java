package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.ThreadFactory;
import java.util.function.IntConsumer;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Observe the existing row dispatch during the native census without changing any work boundaries. */
final class NativeCensusProgress implements RowParallel.BatchFactory {
	/** The fraction at which the first band begins, under the whole percents at which the others do. */
	static final double CONTROLS = 0.005;
	private final RowParallel.BatchFactory factory;
	private final SolveControl control;
	private final int first, end, height;
	private int next;
	private double reported = -1;
	private boolean active;

	NativeCensusProgress(ThreadFactory factory, SolveControl control, PreparationLattice lattice) {
		this.factory = (RowParallel.BatchFactory) factory;
		this.control = control;
		this.first = this.next = lattice.originZ();
		this.end = lattice.maxZ() + 1;
		this.height = NativeAdaptiveTerrain.bandRows(new Bounds(lattice.originX(), this.first, lattice.maxX() + 1, this.end));
	}

	void begin() {
		this.active = true;
		report(0);
	}

	void finish() {
		this.active = false;
		report(1);
	}

	private void report(double fraction) {
		if (fraction > this.reported) {
			this.reported = fraction;
			this.control.progress("native census", fraction);
		}
	}

	// The control grid is read in rounds that follow the land, so nobody knows their number before.
	// Each one begins a part of the way that is left.
	private void controlsDispatched() {
		if (this.active && this.next == this.first) report(this.reported + (CONTROLS - this.reported) / 4);
	}

	// In prepare(), each band begins with exactly one anchor-row dispatch. All other work
	// (terrain, ownership, encoding) uses forTasks. Only the preceding bands are complete.
	// The first one begins when the control grid has been read.
	private void bandStarted() {
		report(this.next == this.first ? CONTROLS : (int) (100L * (this.next - this.first) / (this.end - this.first)) / 100.0);
		this.next += Math.min(this.end - this.next, this.height - Math.floorMod(this.next, this.height));
	}

	@Override public Thread newThread(Runnable task) { return this.factory.newThread(task); }

	@Override public RowParallel.BatchExecutor batches(int threads, SolveControl control) {
		var delegate = this.factory.batches(threads, control);
		if (!this.active) return delegate;
		return new RowParallel.BatchExecutor() {
			@Override public void forRows(int rows, RowParallel.RowTask work) {
				if (active && next < end) bandStarted();
				delegate.forRows(rows, work);
			}
			@Override public void forTasks(int count, IntConsumer work) {
				controlsDispatched();
				delegate.forTasks(count, work);
			}
			@Override public void forLanes(int lanes, int count, RowParallel.LaneTask work) {
				controlsDispatched();
				delegate.forLanes(lanes, count, work);
			}
			@Override public void close() { delegate.close(); }
		};
	}
}
