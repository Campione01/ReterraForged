package raccoonman.reterraforged.world.worldgen.hydrology.domain;

public final class DomainNotEnclosedException extends IllegalStateException {
	private final int anchorX;
	private final int anchorZ;
	private final int exploredCoarseLand;
	private final HydrologyBounds exploredBounds;

	DomainNotEnclosedException(int anchorX, int anchorZ, int exploredCoarseLand, HydrologyBounds exploredBounds, String reason) {
		super("Island at (" + anchorX + ", " + anchorZ + ") is not enclosed: " + reason
			+ " after " + exploredCoarseLand + " coarse land nodes, bounds " + exploredBounds);
		this.anchorX = anchorX;
		this.anchorZ = anchorZ;
		this.exploredCoarseLand = exploredCoarseLand;
		this.exploredBounds = exploredBounds;
	}

	public int anchorX() { return this.anchorX; }
	public int anchorZ() { return this.anchorZ; }
	public int exploredCoarseLand() { return this.exploredCoarseLand; }
	public HydrologyBounds exploredBounds() { return this.exploredBounds; }
}
