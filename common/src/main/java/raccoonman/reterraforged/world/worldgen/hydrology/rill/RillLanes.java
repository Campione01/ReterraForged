package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

import org.apache.logging.log4j.LogManager;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/**
 * Workers and memory a caller lends to one rill plan, on the preparation side. The planner fits a window of routes ahead on
 * them, each against the columns planned before the window, and takes the attempts over in the planning order. An attempt whose
 * ground an earlier route of its window has occupied is fitted again by the coordinator, so the plan, its metrics and its
 * witnesses are those of a single thread.
 */
public final class RillLanes {
	/** Routes fitted ahead before the coordinator takes them over. */
	static final int WINDOW = 128;
	/** Working memory of one lane in bytes, without its guide. A route that needs more is left to the coordinator. */
	static final long LANE_BYTES = 4L << 20;
	/** Private point cell and reader of the 64 most recent raw pages, including page references and use counters. */
	static final long POINT_BYTES = 2048;
	/** Planned columns one attempt can keep. */
	static final int ATTEMPT_COLUMNS = 1024;
	/** Bytes the attempts of a window can keep until they are taken over: planner shell, witnesses and columns. */
	static final long WINDOW_BYTES = WINDOW * (1024L + RillPlanner.arrayBytes(8L * ATTEMPT_COLUMNS) + RillPlanner.arrayBytes(4L * ATTEMPT_COLUMNS));

	/** Stops an attempt that outgrows its lane. It never leaves the planner: the coordinator fits that route again. */
	static final class Full extends RuntimeException {
		private Full() {
			super("rill lane is full", null, false, false);
		}
	}

	private final RowParallel rows;
	private final Supplier<RillPlanner.Survey> surveys;
	private final long heldBytes;
	private int taken;
	// First one of any lane. It is only stored there, because a log line needs memory too.
	private volatile OutOfMemoryError exhausted;
	private boolean reported;

	/**
	 * @param rows the calling coordinator's pool
	 * @param surveys makes a further reader of the planner's own survey, called on the worker that will use it. A reader serves
	 *     one thread at a time, gives the same sites as the planner's survey and never calls the solve control. Its own memory
	 *     includes the private terrain sampler charged to the lane. Never null
	 * @param heldBytes planner capacity in bytes the caller has already reserved. Lanes are used only while the whole planner,
	 *     lanes included, stays within it
	 */
	public RillLanes(RowParallel rows, Supplier<RillPlanner.Survey> surveys, long heldBytes) {
		this.rows = Objects.requireNonNull(rows);
		this.surveys = Objects.requireNonNull(surveys);
		this.heldBytes = heldBytes;
	}

	RillPlanner.Survey survey() {
		return Objects.requireNonNull(this.surveys.get(), "rill lane survey");
	}

	/** Routes whose attempt on a lane became part of the plan. Coordinator only. */
	public int takenRoutes() {
		return this.taken;
	}

	void took() {
		this.taken++;
	}

	/** Any lane. The coordinator fits the route again, so the plan stands, and logs the first shortage of the plan. */
	void ranOut(OutOfMemoryError failure) {
		if (this.exhausted == null) this.exhausted = failure;
	}

	boolean holds(long plannerBytes) {
		return plannerBytes <= this.heldBytes;
	}

	/** Creek readers and surveyed prefixes fit inside the granted source search. */
	int creekWorkers(int heads) {
		return Math.min(this.rows.threads(), heads);
	}

	/** Lanes that fit beside the planner's other bytes, at most one per route. Zero when there is no room for two. */
	int fitting(long plannerBytes, long laneBytes, int routes) {
		long room = Math.max(0, this.heldBytes - plannerBytes - WINDOW_BYTES);
		int lanes = (int) Math.min(Math.min(this.rows.threads(), routes), room / laneBytes);
		return lanes < 2 ? 0 : lanes;
	}

	/**
	 * Hands routes 0 to count - 1 out in order to at most {@code lanes} workers at once, also when the allowance grows. After
	 * every route a worker leaves if a pause or a lower allowance no longer covers its lane. The working state of the lane goes
	 * with it, so a paused solve keeps none, and the coordinator hands the other routes out once it is admitted again.
	 *
	 * @param control the control of the pool
	 * @param lane makes the working state of one lane, called on the worker that runs it
	 */
	void run(SolveControl control, int lanes, int count, Supplier<IntConsumer> lane) {
		var next = new AtomicInteger();
		while (next.get() < count) {
			this.rows.forTasks(Math.min(lanes, count - next.get()), slot -> {
				IntConsumer fit = null;
				for (int route = next.getAndIncrement(); route < count; route = next.getAndIncrement()) {
					if (fit == null) fit = lane.get();
					fit.accept(route);
					HydrologyWorkers.chargeCpu();
					if (control instanceof LiveSolveControl live && live.checkpoint(false) <= slot) return;
				}
			});
		}
		if (this.exhausted != null && !this.reported) {
			this.reported = true;
			LogManager.getLogger("ReTerraForged").warn("A rill lane ran out of memory. Its route is planned again on the solving thread.", this.exhausted);
		}
	}

	/** What a lane keeps of one route: the columns it would plan, in their order, and the ground it asked about. */
	static final class Attempt {
		private long[] keys;
		private int[] packed;
		int count;
		int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
		/** The route has to be fitted by the coordinator. */
		boolean refused;

		void probe(int x, int z) {
			if (x < this.minX) this.minX = x;
			if (x > this.maxX) this.maxX = x;
			if (z < this.minZ) this.minZ = z;
			if (z > this.maxZ) this.maxZ = z;
		}

		void put(long key, RillPlan.Column column) {
			require(this.count + 1, ATTEMPT_COLUMNS);
			if (this.keys == null) {
				this.keys = new long[64];
				this.packed = new int[64];
			} else if (this.count == this.keys.length) {
				this.keys = Arrays.copyOf(this.keys, 2 * this.count);
				this.packed = Arrays.copyOf(this.packed, 2 * this.count);
			}
			this.keys[this.count] = key;
			this.packed[this.count++] = RillPlan.pack(column);
		}

		long key(int index) {
			return this.keys[index];
		}

		RillPlan.Column column(int index) {
			return RillPlan.unpack(this.keys[index], this.packed[index]);
		}
	}

	/** Leaves a route to the coordinator before a lane allocates more than its share. */
	static void require(long amount, long share) {
		if (amount > share) throw new Full();
	}
}
