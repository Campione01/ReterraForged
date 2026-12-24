package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.ThreadFactory;
import java.util.function.IntConsumer;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Observe the existing row dispatch during the native census without changing any work boundaries. */
final class NativeCensusProgress implements RowParallel.BatchFactory {
	private final RowParallel.BatchFactory factory;
	private final SolveControl control;
	private final int first, end, height;
	private int next, reported = -1;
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
		report(100);
	}

	private void report(int percent) {
		if (percent > this.reported) {
			this.reported = percent;
			this.control.progress("native census", percent / 100.0);
		}
	}

	// In prepare(), each band begins with exactly one anchor-row dispatch. All other work
	// (terrain, ownership, encoding) uses forTasks. Only the preceding bands are complete.
	private void bandStarted() {
		report((int) (100L * (this.next - this.first) / (this.end - this.first)));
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
			@Override public void forTasks(int count, IntConsumer work) { delegate.forTasks(count, work); }
			@Override public void forLanes(int lanes, int count, RowParallel.LaneTask work) { delegate.forLanes(lanes, count, work); }
			@Override public void close() { delegate.close(); }
		};
	}
}
