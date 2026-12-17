package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.function.BooleanSupplier;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.SubgridLandSearch;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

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

	/**
	 * Aligned nodes can only belong to the resolved field. Other nodes can attach at most
	 * MAX_STEPS blocks beyond it, less than one growth strip. The all-sides bound only
	 * decides whether to inspect the actual border. It never rejects an island.
	 */
	boolean needsBorderCheck() {
		int spacing = this.original.spacing();
		if (spacing % CanonicalLandmassResolver.CONNECTION_SPACING == 0) return false;
		long extra = 2L * Math.ceilDiv(2L * this.coarseSpacing, spacing);
		long width = this.original.width() + extra, height = this.original.height() + extra;
		long blocksX = (width - 1) * spacing + 1, blocksZ = (height - 1) * spacing + 1;
		// Inspect actual contacts if growth could change the pin layout or the selected spacing.
		return width > this.budget / height || !NativeAdaptivePreparation.fitsCensus(blocksX, blocksZ)
			|| blocksX > NativeAdaptiveDrainage.LINEAR_PIN_LIMIT / blocksZ;
	}

	/** Aligned points need no growth. The canonical preflight already checked the border
	 * where taking the whole strip could change the spacing or the pin format. */
	PreparationLattice maximumFrame() {
		int step = this.original.spacing();
		if (step % CanonicalLandmassResolver.CONNECTION_SPACING == 0 || needsBorderCheck()) return this.original;
		int extra = Math.ceilDiv(2 * this.coarseSpacing, step);
		return new PreparationLattice(this.original.originX() - extra * step, this.original.originZ() - extra * step,
			step, this.original.width() + 2 * extra, this.original.height() + 2 * extra, true);
	}

	/** completePartition includes every owned LAND candidate, even if disconnected on the solve grid. */
	PreparationLattice checkBorder(LandmassOwnership owner, HydrologyBounds seeds, TerrainSurfaceSampler sampler,
		BooleanSupplier cancelled) throws FluvialPreparationRefusedException {
		var lattice = this.original;
		int clearance = NodeKindBuilder.clearanceNodes(lattice.spacing());
		var contact = new NodeKindBuilder.BorderContact();
		var sample = new TerrainSurfaceSampler.Sample();
		var possible = seeds.expand(SubgridLandSearch.MAX_STEPS);
		for (int j = 0; j < lattice.height(); j++) {
			LatticeSampler.checkCancelled(cancelled);
			int z = lattice.blockZ(j);
			boolean interiorRow = j >= clearance && j < lattice.height() - clearance;
			for (int i = 0; i < lattice.width(); i++) {
				if (interiorRow && i == clearance && i < lattice.width() - clearance) i = lattice.width() - clearance;
				int x = lattice.blockX(i);
				if (!possible.contains(x, z)) continue;
				sampler.sample(x, z, sample);
				if (sample.land() && owner.land(x, z)) contact.include(i, j);
			}
		}
		contact.requireCanonicalExtent(lattice, seeds, CanonicalLandmassResolver.Limits.PRODUCTION);
		contact.requireClearance(lattice, clearance);
		return contact.hit() ? next(contact) : lattice;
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
