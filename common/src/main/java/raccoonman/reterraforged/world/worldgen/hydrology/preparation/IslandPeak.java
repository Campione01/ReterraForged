package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.PhaseFootprint;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;

/** Remaining peaks are absolute, on the same basis as the fixed lease checks.
 * An absent proof is distinct from an empty phase. No historical sample is a bound. */
final class IslandPeak {
	enum Phase {
		FIRST, FLOW, PROPOSAL, VALIDATION, ROLLBACK, BELT, NETWORK, COVERAGE,
		EXACT, Q4_FINAL, RILL, SERIALIZE, VERIFY, PUBLISH,
		E0_PORTS, REGULAR_LAYOUT, LAKE_BALANCE, LAKE_REROUTE, GRADE_PROJECTION,
		JOIN_CERTIFY, SHORE, CONTACT, RILL_BASELINE, FINAL_SURFACE, SLOPE_SOLVE,
		DRY_CERTIFY, DRY_WIDE, DRY_REPAIR, FINAL_RECHECK, ATTEMPT_DISCARD
	}

	static final long UNKNOWN = -1L;
	private final long[] peaks = new long[Phase.values().length];
	private Set<Phase> remaining = EnumSet.allOf(Phase.class);
	private @Nullable Remaining plan;
	private @Nullable HeapReservations.Reservation bound;
	private boolean retryPossible;
	private boolean dedicated;
	private long lastUpgrade;

	IslandPeak() { Arrays.fill(this.peaks, UNKNOWN); }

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
		this.plan = null;
		this.remaining = legacyWork(first);
		this.retryPossible = retryPossible;
		this.dedicated = dedicated;
	}

	// Existing callbacks describe only the stages of the current engine. No ordinal
	// range: re-entry, late retry and optional phases use the explicit plan below.
	private static Set<Phase> legacyWork(Phase first) {
		if (first == Phase.FIRST) return EnumSet.allOf(Phase.class);
		var work = EnumSet.noneOf(Phase.class);
		Phase next = first;
		while (next != null) {
			work.add(next);
			next = switch (next) {
				case FLOW -> Phase.PROPOSAL;
				case PROPOSAL -> Phase.VALIDATION;
				case VALIDATION -> Phase.ROLLBACK;
				case ROLLBACK -> Phase.BELT;
				case BELT -> Phase.NETWORK;
				case NETWORK -> Phase.COVERAGE;
				case COVERAGE -> Phase.EXACT;
				case EXACT -> Phase.Q4_FINAL;
				case Q4_FINAL -> Phase.RILL;
				case RILL -> Phase.SERIALIZE;
				case SERIALIZE -> Phase.VERIFY;
				case VERIFY -> Phase.PUBLISH;
				case PUBLISH -> null;
				default -> throw new IllegalArgumentException("Explicit remaining work required: " + first);
			};
		}
		return work;
	}

	/** The predecessor list covers allocations that survive the discard. Use an
	 * empty list only after proving the last-reader boundary for every old page. */
	record Retry(Remaining next, List<PhaseReservation.Part> retained, long retainedExternal) {
		Retry {
			retained = List.copyOf(retained);
			if (retainedExternal < 0 || next.retry != null) throw new IllegalArgumentException("Invalid retry overlap");
		}
	}

	/** One immutable branch. ATTEMPT_DISCARD without a proved successor is on demand. */
	static final class Remaining implements WorkspacePlan<Phase> {
		private final WorkKey key;
		private final Set<Phase> work;
		private final Map<Phase, PhaseReservation> windows;
		private final @Nullable Remaining retry;

		Remaining(WorkKey key, Set<Phase> remaining, List<PhaseReservation> windows, @Nullable Retry branch) {
			this.key = java.util.Objects.requireNonNull(key);
			var pending = EnumSet.noneOf(Phase.class);
			pending.addAll(remaining);
			if (pending.contains(Phase.FIRST)) pending.addAll(legacyWork(Phase.FLOW));
			pending.add(Phase.PUBLISH);
			if (pending.stream().anyMatch(p -> p != Phase.VERIFY && p != Phase.PUBLISH)) {
				pending.add(Phase.SERIALIZE);
				pending.add(Phase.VERIFY);
			}
			if (pending.contains(Phase.SLOPE_SOLVE)) pending.add(Phase.GRADE_PROJECTION);
			if (pending.contains(Phase.DRY_REPAIR) || pending.contains(Phase.GRADE_PROJECTION)) pending.add(Phase.FINAL_RECHECK);
			if (branch != null) {
				pending.add(Phase.ATTEMPT_DISCARD);
				pending.add(Phase.Q4_FINAL);
			}
			this.work = Set.copyOf(pending);
			this.windows = new EnumMap<>(Phase.class);
			for (var window : windows) {
				if (!key.equals(window.key()) || !pending.contains(window.phase())
						|| this.windows.put(window.phase(), window) != null) {
					throw new IllegalArgumentException("Foreign or duplicate phase");
				}
			}
			this.retry = branch == null ? null : successor(branch);
		}

		private Remaining successor(Retry branch) {
			var other = branch.next.key;
			var id = this.key.identity();
			var next = other.identity();
			if (!this.key.runId().equals(other.runId()) || this.key.requestId() != other.requestId()
					|| !this.key.ownerKey().equals(other.ownerKey()) || this.key.islandCount() != other.islandCount()
					|| this.key.preflight() != other.preflight() || next.attempt() != Math.incrementExact(id.attempt())
					|| !id.terrain().equals(next.terrain()) || !id.inputHash().equals(next.inputHash()) || !id.settingsHash().equals(next.settingsHash())
					|| id.arm() != next.arm() || id.algorithm() != next.algorithm()
					|| id.canonicalVersion() != next.canonicalVersion() || id.transportVersion() != next.transportVersion()) {
				throw new IllegalArgumentException("Invalid Q4 successor");
			}
			var discard = this.windows.get(Phase.ATTEMPT_DISCARD);
			if (discard != null && (!discard.parts().containsAll(branch.retained)
					|| discard.mandatoryExternal() < branch.retainedExternal || discard.securedExternal() < branch.retainedExternal)) {
				throw new IllegalArgumentException("Unfunded retry predecessor");
			}
			var reentry = EnumSet.copyOf(branch.next.work);
			reentry.addAll(legacyWork(Phase.FLOW));
			for (var phase : this.work) {
				if (phase != Phase.ATTEMPT_DISCARD && phase != Phase.FIRST && phase != Phase.E0_PORTS) reentry.add(phase);
			}
			var windows = branch.next.windows.values().stream()
				.map(part -> part.retaining(branch.retained, branch.retainedExternal)).toList();
			return new Remaining(other, reentry, windows, null);
		}

		@Override public WorkKey key() { return this.key; }
		Set<Phase> remainingWork() { return this.work; }
		@Nullable Remaining retry() { return this.retry; }
		@Override public PhaseFootprint at(Phase phase) {
			var window = this.windows.get(phase);
			if (window == null || !window.joinWorkspaceCovered()) return new PhaseFootprint(UNKNOWN, 0, 0, 0, 0);
			return window.footprint();
		}

		@Override public boolean mandatoryStorageReady() {
			return this.windows.size() == this.work.size() && this.windows.values().stream().allMatch(PhaseReservation::storageReady)
				&& (this.retry == null || this.retry.mandatoryStorageReady());
		}

		@Override public boolean retryCovered() {
			if (!this.work.contains(Phase.ATTEMPT_DISCARD)) return true;
			return this.retry != null && at(Phase.ATTEMPT_DISCARD).totalBytes() >= 0
				&& this.retry.work.containsAll(legacyWork(Phase.FLOW)) && this.retry.remainingPeak() >= 0;
		}

		@Override public long remainingPeak() {
			if (!mandatoryStorageReady() || !retryCovered()) return UNKNOWN;
			long peak = this.retry == null ? 0 : this.retry.remainingPeak();
			for (var phase : this.work) {
				long total = at(phase).totalBytes();
				if (total < 0) return UNKNOWN;
				peak = Math.max(peak, total);
			}
			return peak;
		}

		/** Refusal is reported only by the caller that performed mandatory admission. */
		PhaseReservation.Receipt receipt(Phase phase, HeapReservations.Reservation lease, long measuredAllocated,
				boolean refused) {
			if (lease.guaranteedBytes() > 0 && (remainingPeak() < 0 || remainingPeak() > lease.guaranteedBytes())) {
				throw new IllegalStateException("Incomplete guaranteed work");
			}
			return this.windows.get(phase).receipt(this.work, lease, measuredAllocated, refused);
		}
	}

	void remaining(Remaining plan) {
		long next = plan.remainingPeak();
		if (this.lastUpgrade > 0 && (next < 0 || next > this.lastUpgrade || this.plan == null
				|| !this.plan.key().equals(plan.key()) && this.plan.retry() != plan)) {
			throw new IllegalStateException("Remaining work exceeds the island guarantee");
		}
		this.plan = plan;
	}

	/** Once the caller has selected a binding, later observations are diagnostic only. */
	long upper() {
		if (this.lastUpgrade > 0) return this.lastUpgrade;
		if (this.plan != null) return this.plan.remainingPeak();
		if (this.retryPossible || !this.dedicated) return UNKNOWN;
		long max = 0;
		for (var phase : this.remaining) {
			long value = this.peaks[phase.ordinal()];
			if (value < 0) return UNKNOWN;
			max = Math.max(max, value);
		}
		return max;
	}

	boolean bind(HeapReservations.Reservation lease, HeapReservations.Handoff current,
			long available, HeapReservations.Snapshot baseline, boolean collected) {
		if (this.lastUpgrade > 0) {
			if (this.bound != lease || lease.guaranteedBytes() != this.lastUpgrade || current.fixed() > this.lastUpgrade
					|| current.pending() > this.lastUpgrade) {
				throw new IllegalStateException("Stale or exceeded island guarantee");
			}
			return true;
		}
		long upper = upper();
		if (upper <= 0 || upper < current.fixed() || upper < current.pending()
				|| this.plan != null && this.plan.key().preflight()) return false;
		var decision = lease.bind(current, upper, available, baseline, collected, true);
		if (!decision.guaranteed() || lease.guaranteedBytes() < upper) return false;
		this.bound = lease;
		this.lastUpgrade = lease.guaranteedBytes();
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
		for (var phase : Phase.values()) {
			result.put(phase, this.plan == null ? this.peaks[phase.ordinal()] : this.plan.at(phase).totalBytes());
		}
		return result;
	}
}
