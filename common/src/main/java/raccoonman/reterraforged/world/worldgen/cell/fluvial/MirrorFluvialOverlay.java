package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import java.util.function.IntPredicate;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.PendingTile;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassUnavailableException;

/** A level's read-only view of the exact Overworld landscape it borrowed. */
public final class MirrorFluvialOverlay implements FluvialTile, FluvialOverlay.Lazy, FluvialTile.Source {
	private final FluvialOverlayRegistry.OwnerBorrow borrow;
	private final String dimension;
	@Nullable private final FluvialTile view;

	MirrorFluvialOverlay(FluvialOverlayRegistry.OwnerBorrow borrow, String dimension) {
		this(borrow, dimension, null);
	}

	private MirrorFluvialOverlay(FluvialOverlayRegistry.OwnerBorrow borrow, String dimension, @Nullable FluvialTile view) {
		this.borrow = borrow;
		this.dimension = dimension;
		this.view = view;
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
		return this.view == null ? overlay : this.view;
	}

	@Override
	public FluvialOverlay forTile(int chunks) {
		// Keep checking the borrow even after a fill has selected an island.
		return this.owner() instanceof FluvialTile.Source source && source.forTile(chunks) instanceof FluvialTile tile
			? new MirrorFluvialOverlay(this.borrow, this.dimension, tile) : this;
	}

	@Override
	public FluvialTile forFill() {
		return this.view == null ? this : new MirrorFluvialOverlay(this.borrow, this.dimension, this.view.forFill());
	}

	@Override
	public void finish() {
		if (this.view != null) this.view.finish();
	}

	@Override
	public boolean selectForMark(float x, float z, int cx, int cz, int column) {
		this.requireLiveOwner();
		return this.view == null ? this.owns(x, z) : this.view.selectForMark(x, z, cx, cz, column);
	}

	@Override
	public boolean selectForPlacement(int x, int z, float worldX, float worldZ) {
		this.requireLiveOwner();
		return this.view == null ? this.owns(worldX, worldZ) : this.view.selectForPlacement(x, z, worldX, worldZ);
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
	public boolean wetsFootprint(Cell cell, int x, int z, Object scratch, @Nullable CellPopulator incoming) {
		return this.owner().wetsFootprint(cell, x, z, scratch, incoming);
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
	public long glacier(int x, int z) {
		return this.owner().glacier(x, z);
	}

	@Override
	public boolean iceLake(int x, int z, Heightmap map) {
		return this.owner().iceLake(x, z, map);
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
