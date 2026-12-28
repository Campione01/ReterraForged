package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.LongPredicate;

import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassScheduler.Job;

/** Seconds until a player's first tile can need a landmass. The sampler walks the coast outside the scheduler lock. */
final class AheadBudget {
	static final int PROCESSORS = Runtime.getRuntime().availableProcessors();
	// Sea influence extends 768 blocks, and the first tile also reads its rim.
	static final int SEA_MARGIN = 1000;
	private final CoarseMask mask;
	private final BooleanSupplier manual;
	private final LongPredicate almostDone;
	final long forecast;
	private int rank = Integer.MAX_VALUE;
	private volatile double lastArrival = Double.POSITIVE_INFINITY;
	private double deadline;

	AheadBudget(CoarseMask mask, BooleanSupplier manual, LongPredicate almostDone) {
		this(mask, manual, almostDone, 0L);
	}

	AheadBudget(CoarseMask mask, BooleanSupplier manual, LongPredicate almostDone, long forecast) {
		this.mask = mask;
		this.manual = manual;
		this.almostDone = almostDone;
		this.forecast = forecast;
	}

	static int workers(int processors, int allowed) {
		return Math.min(Math.max(1, processors / 4), allowed);
	}

	void sample(Collection<StartAhead.Player> players) {
		double first = Double.POSITIVE_INFINITY;
		for (var player : players) first = Math.min(first, this.arrival(player));
		this.lastArrival = first;
	}

	double seconds() {
		return this.lastArrival;
	}

	private double arrival(StartAhead.Player player) {
		if (player.viewBlocks() < 0) return Double.POSITIVE_INFINITY;
		long site = this.mask.nearestSite((int) Math.floor(player.x()), (int) Math.floor(player.z()));
		double dx = (double) CoarseMask.unpackX(site) * this.mask.spacing() - player.x();
		double dz = (double) CoarseMask.unpackZ(site) * this.mask.spacing() - player.z();
		double distance = Math.hypot(dx, dz);
		double left = distance - player.viewBlocks() - SEA_MARGIN;
		if (left <= 0) return 0;
		if (Math.hypot(player.velocityX(), player.velocityZ()) < StartAhead.MOVING) return Double.POSITIVE_INFINITY;
		double towards = dx * player.velocityX() + dz * player.velocityZ();
		return towards <= 0 ? Double.POSITIVE_INFINITY : left * distance / towards;
	}

	boolean automatic() {
		return !this.manual.getAsBoolean();
	}

	boolean finishing(long now) {
		return this.almostDone.test(now);
	}

	int rank() {
		return this.rank;
	}

	boolean shouldYieldTo(AheadBudget next, long now) {
		return Double.isFinite(next.deadline) && (Double.isInfinite(this.deadline)
			|| this.deadline - next.deadline >= 30 && !this.almostDone.test(now));
	}

	static List<Job> order(List<Job> queue, List<Job> suspended, List<Job> running) {
		List<Job> waiting = new ArrayList<>();
		for (var jobs : List.of(queue, suspended)) {
			for (Job job : jobs) if (job.approaching() && job.canCompete()) waiting.add(job);
		}
		if (waiting.isEmpty()) return waiting;
		// The owner rejoins this same order as soon as its drained checkpoint releases the slot.
		List<Job> ordered = new ArrayList<>(waiting);
		for (Job job : running) if (job.approaching()) ordered.add(job);
		ordered.sort(Comparator.comparingLong(job -> job.sequence()));
		List<AheadBudget> budgets = new ArrayList<>(ordered.size());
		for (Job job : ordered) budgets.add(job.budget());
		AheadBudget.rank(budgets);
		return waiting;
	}

	// A ten-second tie is not transitive. Keep the incumbent within each window instead of using it as a comparator.
	private static void rank(List<AheadBudget> waiting) {
		// The player sampler can publish another reading while a locator adds a job.
		for (var budget : waiting) budget.deadline = budget.lastArrival;
		waiting.sort(Comparator.comparingInt(budget -> budget.rank));
		for (int i = 0; i < waiting.size(); i++) {
			double first = Double.POSITIVE_INFINITY;
			for (int j = i; j < waiting.size(); j++) first = Math.min(first, waiting.get(j).deadline);
			if (!Double.isFinite(first)) {
				for (int j = i; j < waiting.size(); j++) waiting.get(j).rank = Integer.MAX_VALUE;
				break;
			}
			int pick = i;
			while (waiting.get(pick).deadline - first >= 10) pick++;
			AheadBudget winner = waiting.remove(pick);
			winner.rank = i;
			waiting.add(i, winner);
		}
	}
}
