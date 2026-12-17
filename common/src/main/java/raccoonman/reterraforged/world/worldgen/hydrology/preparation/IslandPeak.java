package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;

/** Remaining peaks are absolute, on the same basis as the fixed lease checks.
 * An absent proof is distinct from an empty phase. No historical sample is a bound. */
final class IslandPeak {
	enum Phase {
		FIRST, FLOW, PROPOSAL, VALIDATION, ROLLBACK, BELT, NETWORK, COVERAGE,
		EXACT, Q4_FINAL, RILL, SERIALIZE, VERIFY, PUBLISH
	}

	static final long UNKNOWN = -1L;
	private final long[] peaks = new long[Phase.values().length];
	private Phase first;
	private boolean retryPossible;
	private boolean dedicated;
	private long lastUpgrade;

	IslandPeak() { Arrays.fill(this.peaks, UNKNOWN); this.first = Phase.FIRST; }

	void phase(Phase phase, long base, long... extras) {
		long value = base;
		for (long extra : extras) {
			if (extra < 0 || value < 0) {
				value = UNKNOWN;
				break;
			}
			value = Math.addExact(value, extra);
		}
		this.peaks[phase.ordinal()] = value;
	}

	void remaining(Phase first, boolean retryPossible, boolean dedicated) {
		this.first = first;
		this.retryPossible = retryPossible;
		this.dedicated = dedicated;
	}

	/** Once the caller has selected a binding, later observations are diagnostic only. */
	long upper() {
		if (this.lastUpgrade > 0) return this.lastUpgrade;
		if (this.retryPossible || !this.dedicated) return UNKNOWN;
		long max = 0;
		for (int i = this.first.ordinal(); i < this.peaks.length; i++) {
			if (this.peaks[i] < 0) return UNKNOWN;
			max = Math.max(max, this.peaks[i]);
		}
		return max;
	}

	boolean bind(HeapReservations.Reservation lease, HeapReservations.Handoff current,
			long available, HeapReservations.Snapshot baseline, boolean collected) {
		if (this.lastUpgrade > 0) return true;
		long upper = upper();
		if (upper < current.fixed()) return false;
		var decision = lease.bind(current, upper, available, baseline, collected, true);
		if (!decision.guaranteed()) return false;
		this.lastUpgrade = upper;
		return true;
	}

	void output(long base, long survey, BlockCompositionAssembly.OutputBytes output, long segment,
			long assemblyExtra, long materialExtra) {
		long value = UNKNOWN;
		if (output.representable() && assemblyExtra >= 0 && materialExtra >= 0) {
			long peak = Math.max(Math.addExact(output.assemblyBytes(), assemblyExtra),
				Math.addExact(output.materialBytes(), materialExtra));
			if (output.covered(peak, segment, assemblyExtra, materialExtra)) value = Math.addExact(peak, survey);
		}
		phase(Phase.EXACT, base, value);
	}

	Map<Phase, Long> snapshot() {
		var result = new EnumMap<Phase, Long>(Phase.class);
		for (var phase : Phase.values()) result.put(phase, this.peaks[phase.ordinal()]);
		return result;
	}
}
