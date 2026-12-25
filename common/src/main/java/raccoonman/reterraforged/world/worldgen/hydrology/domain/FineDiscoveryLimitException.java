package raccoonman.reterraforged.world.worldgen.hydrology.domain;

/**
 * Fine discovery did not produce a complete classification within its limits. At the fixed production limits that is a property
 * of the world: the editor and the world refuse the land as beyond the fixed identity limits, and this reason and place stay as the
 * diagnostic. At smaller limits it only says this search stopped; a bounded search persists no partial component.
 */
public final class FineDiscoveryLimitException extends IllegalStateException {
	private static final long serialVersionUID = 1L;
	private final CanonicalLandmassResolver.IncompleteReason reason;
	private final CanonicalLandmassResolver.Limits limits;
	private final int x, z;

	public FineDiscoveryLimitException(CanonicalLandmassResolver.IncompleteReason reason, CanonicalLandmassResolver.Limits limits, int x, int z) {
		super("Fine land classification is incomplete (" + reason + ") at " + x + ", " + z);
		this.reason = reason;
		this.limits = limits;
		this.x = x;
		this.z = z;
	}

	public CanonicalLandmassResolver.IncompleteReason reason() { return this.reason; }
	public CanonicalLandmassResolver.Limits limits() { return this.limits; }
	public int x() { return this.x; }
	public int z() { return this.z; }
}
