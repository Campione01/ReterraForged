package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.function.IntPredicate;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.DeltaShore;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialTile;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.PendingTile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay.Ready;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TileWork;

/** One writer per chunk. Placement reads the same owners and their channel rows after the fill barrier. */
final class LazyFluvialTile implements FluvialTile, FluvialOverlay.Lazy {
	private static final class Grid {
		final int side;
		final TileWork tile;
		final RealisticFluvialOverlay[] first;
		final RealisticFluvialOverlay[][] mixed;
		final IdentityHashMap<Ready, RealisticFluvialOverlay> views = new IdentityHashMap<>(2);

		Grid(int side, TileWork tile) {
			this.side = side;
			this.tile = tile;
			this.first = new RealisticFluvialOverlay[side * side];
			this.mixed = new RealisticFluvialOverlay[side * side][];
		}

		// Once per owner per fill. The mutable selection in the returned view belongs to placement.
		synchronized RealisticFluvialOverlay view(Ready owner) {
			return this.views.computeIfAbsent(owner, ready -> ready.single.forOwnedColumns(this.tile.channels()));
		}

		void put(int chunk, int column, @Nullable RealisticFluvialOverlay view) {
			if (column == 0) this.first[chunk] = view;
			var row = this.mixed[chunk];
			if (row == null) {
				if (this.first[chunk] == view) return;
				this.mixed[chunk] = row = new RealisticFluvialOverlay[256];
				Arrays.fill(row, 0, column, this.first[chunk]);
			}
			row[column] = view;
		}
	}

	private record Lane(RealisticFluvialOverlay placement, RealisticFluvialOverlay fill) {}

	private final LazyFluvialOverlay source;
	private final Grid grid;
	private final TileWork work;
	private final boolean search;
	private IdentityHashMap<Ready, Lane> lanes;
	private Ready last;
	private Lane lane;
	private RealisticFluvialOverlay selected;
	private BlockSample sample;
	private int whole = -1, cellX, cellZ;

	LazyFluvialTile(LazyFluvialOverlay source, int side, TileWork tile) {
		this(source, new Grid(side, tile), tile);
	}

	private LazyFluvialTile(LazyFluvialOverlay source, Grid grid, TileWork work) {
		this.source = source;
		this.grid = grid;
		this.work = work;
		this.search = HydrologySearch.activeResident(source);
	}

	@Override public FluvialTile forFill() { return new LazyFluvialTile(this.source, this.grid, this.grid.tile.fill()); }
	@Override
	public void finish() {
		if (this.sample != null) {
			this.grid.tile.channels().returnBare(this.sample);
			this.sample = null;
		}
		this.work.finish();
	}

	@Override
	public boolean selectForMark(float x, float z, int cx, int cz, int column) {
		int chunk = cz * this.grid.side + cx;
		if (chunk == this.whole && column != 0 && LazyFluvialOverlay.block(x) >> 4 == this.cellX
				&& LazyFluvialOverlay.block(z) >> 4 == this.cellZ) {
			this.selected.selectOwnedColumn(chunk * 256 + column);
			return true;
		}
		this.whole = -1;
		Ready owner = this.source.ownerAt(x, z);
		if (owner == null) {
			this.grid.put(chunk, column, null);
			this.selected = null;
			return false;
		}
		if (this.last != owner) {
			if (this.last == null) {
				this.lane = this.open(owner);
			} else {
				if (this.lanes == null) {
					this.lanes = new IdentityHashMap<>(2);
					this.lanes.put(this.last, this.lane);
				}
				this.lane = this.lanes.computeIfAbsent(owner, this::open);
			}
			this.last = owner;
		}
		this.grid.put(chunk, column, this.lane.placement);
		this.selected = this.lane.fill;
		if (column == 0 && !this.search && this.wholeCell(owner, x, z)) this.whole = chunk;
		this.selected.selectOwnedColumn(chunk * 256 + column);
		return true;
	}

	private Lane open(Ready owner) {
		var placement = this.grid.view(owner);
		return new Lane(placement, placement.forFill());
	}

	// Only a single published run and complete raster coverage prove the other
	// 255 answers. A witness, a clipped owner or a contest still needs ownerAt.
	private boolean wholeCell(Ready owner, float x, float z) {
		if (owner.own != null) return false;
		this.cellX = LazyFluvialOverlay.block(x) >> 4;
		this.cellZ = LazyFluvialOverlay.block(z) >> 4;
		var view = this.source.published(this.cellX, this.cellZ);
		if (view == null || view.exact() == null || view.exact().cellSize() != 16) return false;
		var exact = view.exact();
		if (exact.owners().length != 1 || exact.unattachedRuns() != null && exact.unattachedRuns().get(0)) return false;
		int slot = exact.owners()[0];
		if (slot == LazyFluvialOverlay.REGULAR) {
			if (view.regular().length != 1 || view.regular()[0] != owner) return false;
		} else if (slot < 0 || view.explicit()[slot] != owner) return false;
		int left = this.cellX << 4, top = this.cellZ << 4;
		if (left < owner.minX || left + 15 > owner.maxX || top < owner.minZ || top + 15 > owner.maxZ) return false;
		var island = owner.kept.island();
		var tiles = island.tiles();
		if (tiles == null) return false;
		var h = island.reader().header();
		double inverse = 1.0 / h.spacing;
		// Include both the containing and nearest nodes, even across a tile seam.
		int x0 = (int) Math.floor((left - h.originX) * inverse);
		int z0 = (int) Math.floor((top - h.originZ) * inverse);
		int x1 = (int) Math.floor((left + 15 - h.originX) * inverse + 0.5);
		int z1 = (int) Math.floor((top + 15 - h.originZ) * inverse + 0.5);
		if (x0 < 0 || z0 < 0 || x1 >= h.width || z1 >= h.height) return false;
		for (int j = z0 / StoredForm.TILE; j <= z1 / StoredForm.TILE; j++) {
			for (int i = x0 / StoredForm.TILE; i <= x1 / StoredForm.TILE; i++) {
				if (!tiles.present(i, j) || !tiles.allOwned(i, j)) return false;
			}
		}
		return true;
	}

	@Override
	public boolean selectForPlacement(int x, int z, float worldX, float worldZ) {
		int chunk = (z >> 4) * this.grid.side + (x >> 4);
		int column = (z & 15) * 16 + (x & 15);
		var row = this.grid.mixed[chunk];
		this.selected = row == null ? this.grid.first[chunk] : row[column];
		if (this.search) {
			// A resident search has no lease. Discovery can replace a provisional owner even with sea.
			Ready current = this.source.ownerAt(worldX, worldZ);
			if (current == null ? this.selected != null : this.selected == null || this.grid.views.get(current) != this.selected) {
				throw HydrologySearch.unavailable();
			}
		}
		if (this.selected == null) return false;
		this.selected.selectOwnedColumn(chunk * 256 + column);
		return true;
	}

	@Override public void mark(Cell cell, float x, float z, Object scratch) { this.selected.mark(cell, x, z, scratch); }
	@Override public boolean compose(Cell cell, float x, float z, Object scratch) { return this.selected.compose(cell, x, z, scratch); }
	@Override public boolean composeWithShores(Cell cell, float x, float z, Object scratch) {
		return this.selected.composeWithShores(cell, x, z, scratch);
	}

	// Only the generator's paired selections use the tile. All other questions belong to the world.
	@Override
	public Object newScratch() {
		this.sample = this.work.scratch();
		this.grid.tile.channels().takeBare(this.sample);
		return this.sample;
	}
	@Override public boolean owns(float x, float z) { return this.source.owns(x, z); }
	@Override public boolean wetsFootprint(Cell cell, int x, int z, Object scratch, @Nullable CellPopulator incoming) {
		return this.source.wetsFootprint(cell, x, z, scratch, incoming);
	}
	@Override public void mark(Cell c, float x, float z) { this.source.mark(c, x, z); }
	@Override public void lock(Cell c, float x, float z, Object scratch) { this.source.lock(c, x, z, scratch); }
	@Override public boolean compose(Cell c, float x, float z) { return this.source.compose(c, x, z); }
	@Override public boolean suppressesLegacyRivers(Cell c, float x, float z) { return this.source.suppressesLegacyRivers(c, x, z); }
	@Override public LandTemperature landTemperature() { return this.source.landTemperature(); }
	@Override public void bindLandTemperature(LandTemperature land) { this.source.bindLandTemperature(land); }
	@Override public DeltaShore deltaShore(float x, float z) { return this.source.deltaShore(x, z); }
	@Override public IntPredicate hardFaceLayers(int x, int z, boolean gorge) { return this.source.hardFaceLayers(x, z, gorge); }
	@Override public boolean biomeRiverBeds(int x, int z) { return this.source.biomeRiverBeds(x, z); }
	@Override public boolean riverSurface(int x, int z) { return this.source.riverSurface(x, z); }
	@Override public boolean nearMouth(int x, int z) { return this.source.nearMouth(x, z); }
	@Override public byte riverFlow(int x, int z, Object scratch) { return this.source.riverFlow(x, z, scratch); }
	@Override public byte plannedRiverFlow(int x, int z, int y, int place, Object scratch) {
		return this.source.plannedRiverFlow(x, z, y, place, scratch);
	}
	@Override public long glacier(int x, int z) { return this.source.glacier(x, z); }
	@Override public boolean iceLake(int x, int z, Heightmap map) { return this.source.iceLake(x, z, map); }
	@Override public boolean keepsSurface(int x, int z, Object scratch) { return this.source.keepsSurface(x, z, scratch); }
	@Override public ReadLease retain(float x, float z, float u, float v) { return this.source.retain(x, z, u, v); }
	@Override public ReadLease retainRange(int x, int z, int u, int v) { return this.source.retainRange(x, z, u, v); }
	@Override public boolean intersects(float x, float z, float u, float v) { return this.source.intersects(x, z, u, v); }
	@Override public boolean intersects(float x, float z, float u, float v, PendingTile tile) {
		return this.source.intersects(x, z, u, v, tile);
	}
	@Override public boolean mayWetRiver(int x, int z, int u, int v) { return this.source.mayWetRiver(x, z, u, v); }
	@Override public boolean ready(int x, int z, int u, int v) { return this.source.ready(x, z, u, v); }
	@Override public RangeStatus classifyRange(int x, int z, int u, int v) { return this.source.classifyRange(x, z, u, v); }
	@Override public Outlook outlook(int x, int z, int u, int v) { return this.source.outlook(x, z, u, v); }
	@Override public void request(int x, int z, int u, int v, Priority priority) { this.source.request(x, z, u, v, priority); }
	@Override public boolean looksAhead() { return this.source.looksAhead(); }
	@Override public FluvialOverlay searchOwner() { return this.source.searchOwner(); }
	@Override public void requireSearchReady(int x, int z) { this.source.requireSearchReady(x, z); }
	@Override public void release() { this.source.release(); }
}
