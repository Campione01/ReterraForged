package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassLimitException;

final class LatticeGrowth {
	private static final int MAX_SIDE_STEPS = 32;
	private final PreparationLattice original;
	private final int coarseSpacing;
	private final int budget;
	private final boolean retryBudget;
	private final boolean canonical;
	private final int[] steps = new int[4];

	LatticeGrowth(PreparationLattice original, int coarseSpacing, int budget) {
		this(original, coarseSpacing, budget, false);
	}

	LatticeGrowth(PreparationLattice original, int coarseSpacing, int budget, boolean retryBudget) {
		this(original, coarseSpacing, budget, retryBudget, false);
	}

	static LatticeGrowth canonical(PreparationLattice original, int budget, boolean retryBudget) {
		return new LatticeGrowth(original, CanonicalLandmassResolver.COARSE_SPACING, budget, retryBudget, true);
	}

	private LatticeGrowth(PreparationLattice original, int coarseSpacing, int budget, boolean retryBudget, boolean canonical) {
		if (coarseSpacing < 1 || budget < original.nodes()) throw new IllegalArgumentException("Invalid preparation growth limits");
		this.original = original;
		this.coarseSpacing = coarseSpacing;
		this.budget = budget;
		this.retryBudget = retryBudget;
		this.canonical = canonical;
	}

	PreparationLattice next(NodeKindBuilder.BorderContact contact) throws FluvialPreparationRefusedException {
		for (int side = 0; side < this.steps.length; side++) {
			if (contact.touches(side) && ++this.steps[side] > MAX_SIDE_STEPS && !this.canonical) throw contact.refusal();
		}
		int spacing = this.original.spacing();
		long west = this.addedNodes(NodeKindBuilder.WEST), east = this.addedNodes(NodeKindBuilder.EAST);
		long north = this.addedNodes(NodeKindBuilder.NORTH), south = this.addedNodes(NodeKindBuilder.SOUTH);
		long width = this.original.width() + west + east;
		long height = this.original.height() + north + south;
		long x = this.original.originX() - west * spacing;
		long z = this.original.originZ() - north * spacing;
		if (x < Integer.MIN_VALUE || z < Integer.MIN_VALUE
			|| this.original.maxX() + east * spacing > Integer.MAX_VALUE || this.original.maxZ() + south * spacing > Integer.MAX_VALUE) {
			if (this.canonical) throw new LandmassLimitException(CanonicalLandmassResolver.Limits.PRODUCTION);
			throw contact.refusal();
		}
		if (width > this.budget / height) {
			if (this.retryBudget || this.canonical) throw new BudgetExceeded();
			throw contact.refusal();
		}
		return new PreparationLattice((int) x, (int) z, spacing, (int) width, (int) height, true);
	}

	/** The next representable box exceeds the node cap; the caller may try a coarser candidate. */
	static final class BudgetExceeded extends RuntimeException {
		private static final long serialVersionUID = 1L;
	}

	private long addedNodes(int side) {
		// Round the total reach from the original edge, not each increment independently.
		return Math.ceilDiv(2L * this.coarseSpacing * this.steps[side], this.original.spacing());
	}
}
