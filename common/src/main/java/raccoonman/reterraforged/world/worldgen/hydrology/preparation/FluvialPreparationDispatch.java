package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;

/** A preparation request receipt. Each deferred row captures the inputs for one canonical landmass. */
public record FluvialPreparationDispatch(int requestedCount, int verifiedCount, int timeBudgetSeconds, StopReason stopReason,
	List<DeferredIsland> deferredIslands, boolean neighborDiscoveryComplete, List<BudgetRefusal> budgetRefusals) {
	public static final int MAXIMUM_BUDGET_REFUSALS = 64;

	public FluvialPreparationDispatch(int requestedCount, int verifiedCount, int timeBudgetSeconds, StopReason stopReason,
		List<DeferredIsland> deferredIslands, boolean neighborDiscoveryComplete) {
		this(requestedCount, verifiedCount, timeBudgetSeconds, stopReason, deferredIslands, neighborDiscoveryComplete, List.of());
	}

	public static final int MAXIMUM_DEFERRED_ISLANDS = FluvialErosionSettings.MAXIMUM_COMPUTED_ISLANDS_MAX - 1;

	public FluvialPreparationDispatch(int requestedCount, int verifiedCount, int timeBudgetSeconds, StopReason stopReason,
		List<DeferredIsland> deferredIslands) {
		this(requestedCount, verifiedCount, timeBudgetSeconds, stopReason, deferredIslands, true);
	}

	public FluvialPreparationDispatch {
		Objects.requireNonNull(stopReason);
		deferredIslands = List.copyOf(deferredIslands);
		budgetRefusals = List.copyOf(budgetRefusals);
		if (budgetRefusals.size() > MAXIMUM_BUDGET_REFUSALS) throw new IllegalArgumentException("Too many budget refusals");
		if (requestedCount < 1 || requestedCount > FluvialErosionSettings.MAXIMUM_COMPUTED_ISLANDS_MAX
			|| verifiedCount < 1 || verifiedCount > requestedCount || deferredIslands.size() > requestedCount - verifiedCount
			|| timeBudgetSeconds < 0) {
			throw new IllegalArgumentException("Invalid preparation dispatch counts or budget");
		}
		switch (stopReason) {
			case COMPLETED -> {
				if (!deferredIslands.isEmpty()) throw new IllegalArgumentException("Completed preparation has deferred islands");
			}
			case DEFERRED_TO_EXPLORATION -> {
				if (deferredIslands.isEmpty() || verifiedCount != 1 || timeBudgetSeconds != 0) {
					throw new IllegalArgumentException("Spawn-first preparation requires one verified island and deferred neighbors");
				}
			}
			case TIME_BUDGET_EXHAUSTED -> {
				if (deferredIslands.isEmpty() || timeBudgetSeconds == 0) {
					throw new IllegalArgumentException("A time-budget stop requires a positive budget and deferred neighbors");
				}
			}
		}
		var ids = new HashSet<String>();
		for (var island : deferredIslands) {
			if (!ids.add(island.domainId())) throw new IllegalArgumentException("Duplicate deferred landmass " + island.domainId());
		}
		for (var refusal : budgetRefusals) {
			if (!ids.add(refusal.domainId())) throw new IllegalArgumentException("Duplicate preparation neighbor " + refusal.domainId());
		}
	}

	FluvialPreparationDispatch withBudgetRefusals(List<BudgetRefusal> refusals) {
		return new FluvialPreparationDispatch(this.requestedCount, this.verifiedCount, this.timeBudgetSeconds, this.stopReason,
			this.deferredIslands, this.neighborDiscoveryComplete, refusals);
	}

	/**
	 * An identified neighbor left to RTF's own rivers: its whole-landmass lattice exceeded the selected node budget, or, when
	 * {@code uncertified}, its adaptive drainage support could not be certified.
	 */
	public record BudgetRefusal(String domainId, int anchorX, int anchorZ, boolean uncertified) {
		public BudgetRefusal(String domainId, int anchorX, int anchorZ) {
			this(domainId, anchorX, anchorZ, false);
		}

		public BudgetRefusal {
			if (domainId == null || !domainId.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid refused landmass id");
		}
	}

	public enum StopReason {
		COMPLETED,
		DEFERRED_TO_EXPLORATION,
		TIME_BUDGET_EXHAUSTED
	}

	public record DeferredIsland(String domainId, int anchorX, int anchorZ, FluvialQuality quality) {
		public DeferredIsland {
			if (domainId == null || !domainId.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid deferred landmass id");
			Objects.requireNonNull(quality);
		}
	}
}
