package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

/**
 * Distances for the local sea rules, from a block to the nearest identity node of a landmass ({@link CoarseMask}).
 * <ul>
 * <li>A legacy plan owns a block only within {@code ownClip} of its coarse land. Canonical plans use their stored ownership,
 * including extended land and whole islets; an explicit unowned override has neither ownership nor suppression.</li>
 * <li>RTF's own rivers of a landmass's continents are switched off in below-sea cells within {@code suppression} of its coarse
 * land, and within its canonically owned extension below sea level.</li>
 * <li>Legacy discovery needs only coarse land within {@link #trigger()}; canonical cell discovery includes the same local
 * reach plus whole-component dependencies not visible on the coarse bitmap.</li>
 * <li>Where several computed landmasses own a block, the one with the nearer coarse land has it; ties go to the smaller
 * canonical start.</li>
 * </ul>
 */
public record LocalSeaRules(int ownClip, int suppression) {
	/**
	 * The prototype's values: three coarse cells for both distances.
	 * <p>
	 * Ownership: with today's ring of 8 lattice nodes, owned nodes were measured up to 691 blocks from the coarse land of their
	 * landmass (a ring node of a reference-preset landmass at spacing 24; land nodes up to 477), so 768 clips nothing measured.
	 * <p>
	 * RTF's rivers: at 256 and at 512 river marks stay in the sea next to the owned ring (on the default preset's islands they
	 * reach 740 blocks from the coarse land). 768 takes those and costs no wider trigger; marks farther out, which a large
	 * landmass has in its bays up to 2,700 blocks from its coarse land, come back with RTF's own rivers. A cell within 768 of a
	 * coarse land node lies inside the landmass's lattice rectangle (coarse land bounds plus 768 at least).
	 */
	public static final LocalSeaRules PROVISIONAL = new LocalSeaRules(768, 768);

	public LocalSeaRules {
		if (ownClip < 0 || suppression < 0) {
			throw new IllegalArgumentException("Distances cannot be negative");
		}
	}

	/** The distance within which a coarse land node makes its landmass needed. */
	public int trigger() {
		return Math.max(this.ownClip, this.suppression);
	}

	/** Coarse nodes below a 256-block cell that can lie within {@link #trigger()} of one of its blocks. */
	public int nodesBelow() {
		return this.trigger() / CoarseLandBitmap.SPACING;
	}

	/** Coarse nodes above a 256-block cell that can lie within {@link #trigger()} of one of its blocks. */
	public int nodesAbove() {
		return (this.trigger() + CoarseLandBitmap.SPACING - 1) / CoarseLandBitmap.SPACING;
	}

	/**
	 * The width of the owned sea ring in lattice nodes proposed for the stage after the prototype: about 96 blocks, at least 2
	 * nodes and at most today's 8. At spacings 8 and 12 it is today's ring. The prototype does not apply it: the ring is given to
	 * the ownership rule by the preparation.
	 */
	public static int ringNodes(int spacing) {
		if (spacing < 1) {
			throw new IllegalArgumentException("A lattice spacing is positive");
		}
		return Math.min(8, Math.max(2, Math.ceilDiv(96, spacing)));
	}
}
