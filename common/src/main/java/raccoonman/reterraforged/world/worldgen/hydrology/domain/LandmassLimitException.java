package raccoonman.reterraforged.world.worldgen.hydrology.domain;

/** A fixed world-geometry limit, never a solve budget or a machine-memory refusal. */
public final class LandmassLimitException extends IllegalStateException {
	private static final long serialVersionUID = 1L;
	private final CanonicalLandmassResolver.Limits limits;

	public LandmassLimitException(CanonicalLandmassResolver.Limits limits) {
		super("Landmass exceeds fixed identity limits: " + limits.maxClassifiedNodes()
			+ " coarse nodes, " + limits.maxExtentBlocks() + " blocks, or representable coordinates");
		this.limits = limits;
	}

	public CanonicalLandmassResolver.Limits limits() { return this.limits; }
}
