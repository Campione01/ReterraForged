package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import java.util.function.IntPredicate;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.PendingTile;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassUnavailableException;

/** A level's read-only view of the exact Overworld landscape it borrowed. */
public final class MirrorFluvialOverlay implements FluvialOverlay, FluvialOverlay.Lazy {
	private final FluvialOverlayRegistry.OwnerBorrow borrow;
	private final String dimension;

	MirrorFluvialOverlay(FluvialOverlayRegistry.OwnerBorrow borrow, String dimension) {
		this.borrow = borrow;
		this.dimension = dimension;
	}

	public boolean isLiveMirrorOf(FluvialOverlay overlay) {
		return overlay != null && this.borrow.overlay() == overlay;
	}

	/** Checks the borrow even when the caller can answer from its own cached cells. */
	public void requireLiveOwner() {
		this.owner();
	}

	private FluvialOverlay owner() {
		FluvialOverlay overlay = this.borrow.overlay();
		if (overlay == null) {
			throw new LandmassUnavailableException("The Overworld REALISTIC landscape borrowed by " + this.dimension + " has closed");
		}
		return overlay;
	}

	@Override
	public ReadLease retain(float minX, float minZ, float maxX, float maxZ) {
		return this.owner().retain(minX, minZ, maxX, maxZ);
	}

	@Override
	public ReadLease retainRange(int minX, int minZ, int maxX, int maxZ) {
		return this.owner().retainRange(minX, minZ, maxX, maxZ);
	}

	@Override
	public RangeStatus classifyRange(int minX, int minZ, int maxX, int maxZ) {
		FluvialOverlay owner = this.borrow.overlay();
		return owner == null ? RangeStatus.NEEDS_PREPARATION : owner.classifyRange(minX, minZ, maxX, maxZ);
	}

	@Override
	public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
		return this.owner().intersects(minX, minZ, maxX, maxZ);
	}

	@Override
	public boolean intersects(float minX, float minZ, float maxX, float maxZ, PendingTile request) {
		return this.owner().intersects(minX, minZ, maxX, maxZ, request);
	}

	@Override
	public boolean mayWetRiver(int minX, int minZ, int maxX, int maxZ) {
		return this.owner().mayWetRiver(minX, minZ, maxX, maxZ);
	}

	@Override
	public boolean owns(float x, float z) {
		return this.owner().owns(x, z);
	}

	@Override
	public boolean suppressesLegacyRivers(Cell cell, float x, float z) {
		return this.owner().suppressesLegacyRivers(cell, x, z);
	}

	@Override
	public void mark(Cell cell, float x, float z) {
		this.owner().mark(cell, x, z);
	}

	@Override
	public boolean compose(Cell cell, float x, float z) {
		return this.owner().compose(cell, x, z);
	}

	@Override
	public Object newScratch() {
		return this.owner().newScratch();
	}

	@Override
	public void mark(Cell cell, float x, float z, Object scratch) {
		this.owner().mark(cell, x, z, scratch);
	}

	@Override
	public boolean compose(Cell cell, float x, float z, Object scratch) {
		return this.owner().compose(cell, x, z, scratch);
	}

	@Override
	public boolean composeWithShores(Cell cell, float x, float z, Object scratch) {
		return this.owner().composeWithShores(cell, x, z, scratch);
	}

	@Override
	@Nullable
	public IntPredicate hardFaceLayers(int x, int z, boolean gorge) {
		return this.owner().hardFaceLayers(x, z, gorge);
	}

	@Override
	@Nullable
	public DeltaShore deltaShore(float x, float z) {
		return this.owner().deltaShore(x, z);
	}

	@Override
	public boolean biomeRiverBeds(int x, int z) {
		return this.owner().biomeRiverBeds(x, z);
	}

	@Override public boolean riverSurface(int x, int z) { return this.owner().riverSurface(x, z); }
	@Override public boolean nearMouth(int x, int z) { return this.owner().nearMouth(x, z); }

	@Override
	public byte riverFlow(int x, int z, Object scratch) {
		return this.owner().riverFlow(x, z, scratch);
	}

	@Override
	public byte plannedRiverFlow(int x, int z, int waterY, int place, Object scratch) {
		return this.owner().plannedRiverFlow(x, z, waterY, place, scratch);
	}

	@Override
	public boolean keepsSurface(int x, int z, Object scratch) {
		return this.owner().keepsSurface(x, z, scratch);
	}

	@Override
	@Nullable
	public LandTemperature landTemperature() {
		return this.owner().landTemperature();
	}

	@Override
	public boolean ready(int minX, int minZ, int maxX, int maxZ) {
		return FluvialOverlay.ready(this.owner(), minX, minZ, maxX, maxZ);
	}

	@Override
	public Outlook outlook(int minX, int minZ, int maxX, int maxZ) {
		return FluvialOverlay.outlook(this.owner(), minX, minZ, maxX, maxZ);
	}

	@Override
	public void request(int minX, int minZ, int maxX, int maxZ, Priority priority) {
		FluvialOverlay.request(this.owner(), minX, minZ, maxX, maxZ, priority);
	}

	@Override
	public boolean looksAhead() {
		return FluvialOverlay.looksAhead(this.owner());
	}

	@Override
	public FluvialOverlay searchOwner() {
		return this.owner().searchOwner();
	}

	@Override
	public void requireSearchReady(int x, int z) {
		if (this.owner() instanceof FluvialOverlay.Lazy lazy) lazy.requireSearchReady(x, z);
	}
}
