package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import java.util.Arrays;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.LongSupplier;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** A head can spend at most its share, so the share at the start of a window is a lower bound for every head in it. */
final class CreekSurveys {
	// A prefix visits at most 201 possible contacts and 180 centres with four banks each.
	// Per slot allow 64 bytes per site, the retained 8192-site and 2048-column hash tables
	// (16 bytes per slot), 12 line arrays, a point reader and table growth. Only the
	// coordinator completes a head. Its full maps and drawing scratch have a separate 2 MiB.
	private static final long SLOT_BYTES = 512L << 10;
	private static final int LIMIT = (int) Math.min(32, (RillPlanner.ordinarySearchBytes(false) - (2L << 20)) / SLOT_BYTES);
	private static final byte EMPTY = 0, DRAWN = 1, SURVEYED = 2;

	private final CreekBranches owner;
	private final RillLanes lanes;
	private final LongSupplier granted;
	private final int workers;
	private final CreekBranches[] slots;
	private final byte[] stage;
	private final int[] tasks;

	static CreekSurveys create(CreekBranches owner, RillLanes lanes, int heads, LongSupplier granted) {
		if (lanes == null || heads < 2 || !lanes.holds(granted.getAsLong())) return null;
		int workers = lanes.creekWorkers(Math.min(heads, LIMIT));
		return workers < 2 ? null : new CreekSurveys(owner, lanes, granted, workers, Math.min(heads, LIMIT));
	}

	private CreekSurveys(CreekBranches owner, RillLanes lanes, LongSupplier granted, int workers, int size) {
		this.owner = owner;
		this.lanes = lanes;
		this.granted = granted;
		this.workers = workers;
		this.slots = new CreekBranches[size];
		this.stage = new byte[size];
		this.tasks = new int[size];
	}

	int prepare(SolveControl control, List<ChannelNetwork.Stream> rivers, int[] order, long[] fitted,
			int first, int heads, int share) {
		int size = Math.min(this.slots.length, heads - first);
		if (size < 2 || !this.lanes.holds(this.granted.getAsLong())) return first;
		Arrays.fill(this.stage, EMPTY);
		int count = 0;
		for (int i = 0; i < size; i++) {
			try {
				if (this.slots[i] == null) this.slots[i] = new CreekBranches(this.owner);
				int stream = order[first + i];
				this.slots[i].begin(first + i, stream, CreekBranches.fitted(fitted, rivers.get(stream).nodes[0]));
				if (independent(this.slots[i], rivers, order, first, first + i)) this.tasks[count++] = i;
				this.stage[i] = DRAWN;
			} catch (RuntimeException | Error failure) {
				// Leave this head and its successors to the coordinator in order.
				if (failure instanceof OutOfMemoryError exhausted) this.lanes.ranOut(exhausted);
				break;
			}
		}
		if (count > 1) this.lanes.run(control, this.workers, count, () -> this.reader(share));
		return first + size;
	}

	private IntConsumer reader(int share) {
		RillPlanner.Survey reader;
		try {
			reader = this.lanes.survey();
		} catch (RuntimeException | Error failure) {
			if (failure instanceof OutOfMemoryError exhausted) this.lanes.ranOut(exhausted);
			return ignored -> {};
		}
		return task -> {
			int i = this.tasks[task];
			try {
				this.slots[i].surveySpine(reader, share);
				this.stage[i] = SURVEYED;
			} catch (RuntimeException | Error failure) {
				// As for ordinary rills, replay a failed survey on its own turn, including all control checks.
				this.stage[i] = EMPTY;
				if (failure instanceof OutOfMemoryError exhausted) this.lanes.ranOut(exhausted);
			}
		};
	}

	CreekBranches take(int index) {
		return this.stage[index] == EMPTY ? null : this.slots[index];
	}

	boolean surveyed(int index) {
		return this.stage[index] == SURVEYED;
	}

	/** Earlier heads can still fork and widen, including those left to the coordinator. */
	private static boolean independent(CreekBranches branch, List<ChannelNetwork.Stream> rivers, int[] order, int first, int index) {
		for (int i = first; i < index; i++) {
			var previous = rivers.get(order[i]);
			if (!branch.spineClearOf((int) Math.round(previous.x[0]), (int) Math.round(previous.z[0]))) return false;
		}
		return true;
	}
}
