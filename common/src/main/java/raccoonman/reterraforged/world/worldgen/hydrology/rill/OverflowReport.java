package raccoonman.reterraforged.world.worldgen.hydrology.rill;

/** Only the coordinator records an attempt, after it has taken the result in lake order. */
final class OverflowReport {
	enum Outcome { UNROUTED, NO_DONOR, NO_LIP, NO_RECEIVER, NO_PATH, BUDGET, WET, FITTED }

	private static final Outcome[] OUTCOMES = Outcome.values();
	private final int[] first = new int[OUTCOMES.length];
	final int[] retry = new int[this.first.length];
	final int[] tarn = new int[this.first.length];
	int indexed, belowFreeboard, missingNode, untried;
	private int atSill, wetAtSill, downstream, wetDownstream;

	static long bytes() {
		return 96L + 3 * RillPlanner.arrayBytes(4L * OUTCOMES.length);
	}

	void first(Outcome result, boolean immediate) {
		if (result == null) return;
		this.first[result.ordinal()]++;
		if (result == Outcome.UNROUTED) return;
		if (immediate) {
			this.atSill++;
			if (result == Outcome.WET) this.wetAtSill++;
		} else {
			this.downstream++;
			if (result == Outcome.WET) this.wetDownstream++;
		}
	}

	private static String counts(int[] attempts) {
		var text = new StringBuilder();
		for (Outcome result : OUTCOMES) {
			int count = attempts[result.ordinal()];
			if (count == 0) continue;
			if (!text.isEmpty()) text.append(',');
			text.append(result).append('=').append(count);
		}
		return text.toString();
	}

	void report(RillPlanner.Metrics metrics) {
		System.err.println("RTF_OVERFLOWS indexed=" + this.indexed + " belowFreeboard=" + this.belowFreeboard
			+ " missingNode=" + this.missingNode + " firstWetAtSill=" + this.wetAtSill + "/" + this.atSill
			+ " firstWetDownstream=" + this.wetDownstream + "/" + this.downstream
			+ " streamFirst={" + counts(this.first) + "} streamRetry={" + counts(this.retry) + "} streamTarn={" + counts(this.tarn)
			+ "} untriedTarns=" + this.untried + " visible=" + metrics.visibleOutlets()
			+ " fitted=" + metrics.fittedOutlets() + " wanted=" + metrics.requiredOutlets()
			+ " chains=" + metrics.fittedChains() + "/" + metrics.candidateChains() + " visibleChains=" + metrics.visibleChains()
			+ " unresolved=" + (metrics.requiredOutlets() - metrics.fittedOutlets())
			+ " allSurveys=" + metrics.surveyedColumns() + " allStates=" + metrics.searchStates());
	}
}
