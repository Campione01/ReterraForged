package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.atomic.AtomicInteger;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Four adjacent, independently clipped strips. Only the acquisition order changes.
 * Storage and retirement always use signed world row order. */
final class CensusBandPlan {
	static final int BANDS = 4;
	private static final int SIDE = NativeCensusTile.SIDE;

	private final int start, firstEnd, firstRows, end, across;
	private final int[] order;

	CensusBandPlan(int start, int firstEnd, int end, int across) {
		this.start = start;
		this.firstEnd = firstEnd;
		this.firstRows = Math.ceilDiv(firstEnd - start, SIDE);
		this.end = end;
		this.across = across;
		this.order = new int[(this.firstRows + Math.ceilDiv(end - firstEnd, SIDE)) * across];
	}

	int size() { return this.order.length; }

	int first(int z) {
		int row = z < this.firstEnd ? (z - this.start) / SIDE : this.firstRows + (z - this.firstEnd) / SIDE;
		return row * this.across;
	}

	int top(int task) {
		int row = task / this.across;
		return row < this.firstRows ? this.start + row * SIDE : this.firstEnd + (row - this.firstRows) * SIDE;
	}

	int bottom(int z) {
		int limit = z < this.firstEnd ? this.firstEnd : this.end;
		return z + Math.min(SIDE, limit - z);
	}

	/** Interleave the four strips within each priority bucket. The first and last
	 * strips can be partial. Clipping must not shift the tile grid of the next strip. */
	void rank(int left, int right, int stripRows, CensusProofLane predictor) {
		int[] cursor = new int[4];
		int unit = Math.ceilDiv(stripRows, SIDE);
		int rows = this.order.length / this.across;
		byte[] ranks = new byte[this.order.length];
		for (int i = 0; i < this.order.length; i++) {
			int x = left + i % this.across * SIDE, z = this.top(i);
			int rank = predictor.priority(x, z, Math.min(SIDE, right - x), this.bottom(z) - z);
			ranks[i] = (byte) rank;
			cursor[rank]++;
		}
		int next = 0;
		for (int i = 0; i < cursor.length; i++) {
			int size = cursor[i];
			cursor[i] = next;
			next += size;
		}
		for (int row = 0; row < unit; row++) {
			for (int x = 0; x < this.across; x++) {
				for (int band = 0; band < BANDS; band++) {
					int r = band == 0 ? row : this.firstRows + (band - 1) * unit + row;
					if (r >= rows || band == 0 && r >= this.firstRows) continue;
					int id = r * this.across + x;
					this.order[cursor[ranks[id]]++] = id;
				}
			}
		}
	}

	int task(int index) { return this.order[index]; }

	@FunctionalInterface
	interface Work { void run(int slot, int index); }

	/** Only the coordinator redispatches. A promotion never creates a new slot.
	 * A worker relinquishes its slot on a pause or reduction before taking more work. */
	static void dispatch(RowParallel rows, SolveControl control, int slots, int count, Work work) {
		AtomicInteger next = new AtomicInteger();
		while (next.get() < count) {
			rows.forTasks(Math.min(slots, count - next.get()), slot -> {
				for (;;) {
					int i = next.getAndIncrement();
					if (i >= count) return;
					work.run(slot, i);
					if (control instanceof LiveSolveControl live && live.checkpoint(false) <= slot) return;
				}
			});
		}
	}
}
