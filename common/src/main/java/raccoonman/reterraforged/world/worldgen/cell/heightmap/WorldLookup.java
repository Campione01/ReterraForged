package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import java.util.concurrent.atomic.AtomicReferenceArray;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeGround;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomePatches;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeTrials;
import raccoonman.reterraforged.world.worldgen.biome.territory.Site;
import raccoonman.reterraforged.world.worldgen.biome.territory.SnowCaps;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialQueryOrigin;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialScratch;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.MirrorFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainCategory;
import raccoonman.reterraforged.world.worldgen.cell.terrain.fakewater.FakeWaterBiomeResolver;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSamples;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;
import raccoonman.reterraforged.world.worldgen.structure.StrongholdRingLookup;

public class WorldLookup {
	private static final int SUMMIT_SLOTS_SIDE = 8;

	// A cached token does not keep this lookup or its tile cache alive.
	private final Object cacheIdentity = new Object();
	private float waterLevel;
	private float beachLevel;
	private TileCache cache;
	private Heightmap heightmap;
	private Levels levels;
	@Nullable
	private final FluvialOverlay overlay;
	@Nullable
	private final MirrorFluvialOverlay mirror;
	private final boolean farView;
	private final boolean marksShores;
	private final boolean filteredSamplers;
	private final CellSamples samples;
	private final @Nullable FluvialScratch scratch;
	private final BiomePatches.Window directBanks;
	// A slot for each of 8 by 8 neighbouring windows, so that threads at work in different places leave each other's answers alone.
	private final AtomicReferenceArray<SnowCaps.Direct> summits = new AtomicReferenceArray<>(SUMMIT_SLOTS_SIDE * SUMMIT_SLOTS_SIDE);
	
	public WorldLookup(GeneratorContext context) {
		this.cache = context.cache;
		this.heightmap = context.generator.getHeightmap();
		this.overlay = context.generator.getFluvialOverlay();
		this.scratch = this.overlay == null ? null : new FluvialScratch();
		this.mirror = this.overlay instanceof MirrorFluvialOverlay mirror ? mirror : null;
		this.farView = context.generator.isFarView();
		this.marksShores = context.generator.marksShores();
		this.filteredSamplers = this.cache != null && !this.farView
			&& Boolean.parseBoolean(System.getProperty("rtf.fluvial.filteredSamplers", "true"));
		this.waterLevel = context.levels.water;
		this.beachLevel = context.levels.water(5);
		this.levels = context.levels;
		boolean loadsTiles = this.requiresTile(false);
		this.samples = new CellSamples(loadsTiles, loadsTiles ? null : this.cache);
		this.directBanks = this.levels.biomeRules.sites() && this.overlay != null ? context.generator.bankWindow(new DirectBanks()) : null;
	}
	
	public boolean smallSummit(int quartX, int quartZ) {
		if (CellSampler.onRenderThread()) {
			Tile tile = this.finished(quartX << 2, quartZ << 2);
			return tile != null && tile.smallSummit(quartX, quartZ);
		}
		if (this.cache != null && !this.inBoundedSearch()) {
			Tile tile = this.cache.provideAtChunkIfPresent(quartX >> 2, quartZ >> 2);
			if (tile != null) return tile.smallSummit(quartX, quartZ);
		}
		int left = quartX & ~31, top = quartZ & ~31;
		int slot = (left >> 5 & SUMMIT_SLOTS_SIDE - 1) + (top >> 5 & SUMMIT_SLOTS_SIDE - 1) * SUMMIT_SLOTS_SIDE;
		SnowCaps.Direct direct = this.summits.get(slot);
		if (direct == null || direct.left() != left || direct.top() != top) {
			direct = SnowCaps.Direct.make(this.heightmap, left, top, this.overlay != null);
			this.summits.set(slot, direct);
		}
		return direct.caps().small(quartX, quartZ);
	}

	public Heightmap getHeightmap() {
		this.requireLiveOwner();
		return this.heightmap;
	}

	public final Object cacheIdentity() {
		this.requireLiveOwner();
		return this.cacheIdentity;
	}

	/** A non-loading lookup can gain or lose its filtered answer even at the same position. */
	public final int tileChanges() {
		return this.cache == null ? 0 : this.cache.changes();
	}

	public final boolean inBoundedSearch() {
		return this.overlay != null && HydrologySearch.active(this.overlay);
	}

	/**
	 * A NoiseChunk uses its owner tile and must use the same filtered surface beyond it.
	 * REALISTIC also samples the state router directly for structure biomes. Keep standalone
	 * non-fluvial probes and bounded searches on their existing non-loading paths.
	 */
	public final boolean requiresSamplerTile(boolean chunkBound) {
		return this.requiresTile(chunkBound) && !this.inBoundedSearch();
	}

	private boolean requiresTile(boolean chunkBound) {
		return this.filteredSamplers && (chunkBound || this.overlay != null);
	}

	/**
	 * What direct samples of this lookup share on this thread now. A bounded search shares nothing with generation: it has its own
	 * ({@link HydrologySearch#landSamples}), or null and a column ({@link HydrologySearch#columnCell}).
	 */
	public @Nullable CellSamples samples() {
		return this.inBoundedSearch() ? HydrologySearch.landSamples() : this.samples;
	}

	public @Nullable Cell debugCell(int x, int z) {
		return CellSampler.onRenderThread() ? this.renderCell(x & ~3, z & ~3) : null;
	}

	private @Nullable Tile finished(int x, int z) {
		return this.cache == null ? null : this.cache.provideIfFinished(this.cache.chunkToTile(x >> 4), this.cache.chunkToTile(z >> 4));
	}

	public Cell renderCell(int x, int z) {
		if (this.overlay != null) return HydrologySearch.debugCell(this.overlay, this, x, z);
		var cell = new Cell.BiomeSample();
		Tile tile = this.finished(x, z);
		if (tile != null) tile.read(x, z, cell);
		else this.compute(cell, x, z, true);
		return cell;
	}

	public BiomeGround renderGround(int x, int z) {
		int site = this.cache == null ? -1 : this.cache.finishedSite(x, z);
		return site < 0 ? BiomeGround.UNCHANGED : BiomeGround.site(site);
	}

	public boolean applyCell(Cell cell, int x, int z, boolean applyClimate) {
		return this.applyCell(cell, x, z, false, applyClimate);
	}

	/** Climate before the filters, only where the whole quart excludes NoiseCorrection and its centre cannot become coast. */
	public @Nullable Cell plannerClimate(int x, int z) {
		if (!this.requiresSamplerTile(false) || this.finished(x, z) != null) return null;
		var map = this.getHeightmap();
		try (var lease = this.overlay.retain(x, z, x + 3, z + 3)) {
			if (!this.overlay.intersects(x, z, x + 3, z + 3) || this.overlay.nearMouth(x, z) || this.overlay.glacier(x, z) != 0) return null;
			Object scratch = this.scratch.get(this.overlay);
			Cell cell = new Cell();
			for (int i = 15; i >= 0; i--) {
				int bx = x + (i & 3), bz = z + (i >> 2);
				if (!this.overlay.owns(bx, bz)) return null;
				map.applyTerrainForFilters(cell.reset(), bx, bz);
				FluvialMarks.mark(this.overlay, map, cell, bx, bz, scratch);
				VolcanoPopulator.modifyVolcanoType(cell, map.levels());
				map.applyClimate(cell, bx, bz, true);
				FluvialMarks.afterClimate(this.overlay, cell, map, bx, bz);
				var terrain = cell.terrain;
				if (terrain.isCoast() || terrain.getDelegate() == TerrainCategory.BEACH || terrain.isDeepOcean() || terrain.isShallowOcean()) return null;
			}
			if (cell.fluvialLandform != FluvialLandform.NONE || cell.fluvialWetland || cell.erosionMask || cell.terrain.isSubmerged()
					|| FakeWaterBiomeResolver.isBadlands(cell.terrain) || FakeWaterBiomeResolver.isSteppe(cell.terrain)) return null;
			return cell;
		}
	}

	/** A neighbour is sampled from terrain, never from another biome query. */
	public BiomeGround biomeGround(Cell cell, int x, int z) {
		BiomeTrials rules = this.levels.biomeRules;
		boolean edge = rules.borders() && BiomeGround.atEdge(cell);
		if (!edge && !(rules.sites() && Site.candidate(cell) != Site.NONE)) return BiomeGround.UNCHANGED;
		if (CellSampler.onRenderThread()) return this.renderGround(x, z);
		if (rules.sites() && this.cache != null && !this.inBoundedSearch() && !StrongholdRingLookup.placing()) {
			Tile tile = this.cache.provideAtChunkIfPresent(x >> 4, z >> 4);
			if (tile != null) {
				int site = tile.getChunkReader(x >> 4, z >> 4).site(x, z);
				if (site >= 0 && (!edge || site != 0)) return BiomeGround.site(site);
			}
		}
		boolean solved = rules.sites() && this.overlay != null && !HydrologySearch.readsLand()
			&& !StrongholdRingLookup.placing() && this.overlay.owns(x, z);
		var options = HydrologySearch.alternatives();
		// Only this overlay's unfiltered search column is uncached. Shared and LAND samples must keep the actual vote.
		if (options != null && HydrologySearch.reading(this.overlay) == HydrologySearch.Reading.UNFILTERED) {
			return options.ground(cell, this.heightmap, x, z, solved, edge);
		}
		if (solved) return BiomeGround.read(cell, this.heightmap, x, z, true,
			this.inBoundedSearch() ? HydrologySearch.banks(this, x, z) : this.directBanks);
		return BiomeGround.read(cell, this.heightmap, x, z, false, (nx, nz) -> {
			if (this.cache != null && (this.cache.chunkToTile(nx >> 4) != this.cache.chunkToTile(x >> 4)
					|| this.cache.chunkToTile(nz >> 4) != this.cache.chunkToTile(z >> 4))) return null;
			return this.biomeNeighbour(nx, nz);
		});
	}

	public BiomePatches.Search searchBanks(boolean confirmingBiome) {
		return new BiomePatches.Search(this::biomeNeighbour, this.cache, this.overlay, confirmingBiome);
	}

	private Cell biomeNeighbour(int x, int z) {
		Cell cell = new Cell.BiomeSample();
		if (this.cache == null) this.compute(cell, x, z, true);
		else this.applyCell(cell, x, z, false, true);
		return cell;
	}

	private final class DirectBanks implements CellLookup {
		@Override
		public Cell lookup(int x, int z) {
			Cell cell = new Cell.BiomeSample();
			WorldLookup.this.compute(cell, x, z, true);
			return cell;
		}

		@Override
		public byte landform(int x, int z) {
			Cell cell = new Cell.LandformSample();
			WorldLookup.this.compute(cell, x, z, true);
			return cell.fluvialLandform;
		}
	}

	public boolean applyCell(Cell cell, int x, int z, boolean load, boolean applyClimate) {
		if (this.farView) {
			try (var scope = FluvialQueryOrigin.farView()) {
				FluvialQueryOrigin.checkInterrupted();
				boolean cached = this.sample(cell, x, z, load, applyClimate);
				FluvialQueryOrigin.checkInterrupted();
				return cached;
			}
		}
		return this.sample(cell, x, z, load, applyClimate);
	}

	private boolean sample(Cell cell, int x, int z, boolean load, boolean applyClimate) {
		this.requireLiveOwner();
		if (this.inBoundedSearch()) {
			HydrologySearch.checkTime();
			if (HydrologySearch.debug() && !HydrologySearch.readsLand()) {
				Tile tile = this.finished(x, z);
				if (tile != null) {
					tile.read(x, z, cell);
					this.classifyIslandBeach(cell);
					return true;
				}
				if (!FluvialOverlay.ready(this.overlay, x, z, x, z)) throw HydrologySearch.unavailable();
			}
			// Bounded probes use the same unfiltered terrain even if a tile has finished
			// since the last probe. Only an explicit tile read may use a resident result.
			if (load && this.computeCached(cell, x, z)) return true;
			if (!load && HydrologySearch.readsLand()) {
				this.heightmap.applyLand(cell, x, z, applyClimate);
				this.classifyBeach(cell);
				return false;
			}
			if (this.overlay instanceof FluvialOverlay.Lazy lazy) lazy.requireSearchReady(x, z);
			if (load) throw HydrologySearch.unavailable();
			return this.compute(cell, x, z, applyClimate);
		}
		if (CellSampler.onRenderThread()) {
			cell.copyFrom(this.renderCell(x, z));
			return false;
		}
		if (load && this.computeAccurate(cell, x, z)) {
			return true;
		}
		if (this.computeCached(cell, x, z)) {
			return true;
		}
		return this.compute(cell, x, z, applyClimate);
	}

	private void requireLiveOwner() {
		if (this.mirror != null) {
			this.mirror.requireLiveOwner();
		}
	}

	private boolean computeAccurate(Cell cell, int x, int z) {
		if (this.cache == null) return false;
		int rx = this.cache.chunkToTile(x >> 4);
		int rz = this.cache.chunkToTile(z >> 4);
		this.cache.provide(rx, rz).read(x, z, cell);
		this.classifyIslandBeach(cell);
		return cell.terrain != null;
	}

	private boolean computeCached(Cell cell, int x, int z) {
		if (this.cache == null) return false;
		int rx = this.cache.chunkToTile(x >> 4);
		int rz = this.cache.chunkToTile(z >> 4);
		Tile tile = this.cache.provideIfPresent(rx, rz);
		if (tile != null) {
			tile.read(x, z, cell);
			this.classifyIslandBeach(cell);
			return cell.terrain != null;
		}
		return false;
	}

	private boolean compute(Cell cell, int x, int z, boolean applyClimate) {
		FluvialOverlay overlay = this.overlay;
		if (overlay == null) {
			this.heightmap.apply(cell, x, z, applyClimate);
		} else {
			this.applyWithOverlay(overlay, cell, x, z, applyClimate);
		}
		this.classifyBeach(cell);
		return false;
	}

	private void classifyBeach(Cell cell) {
		if (cell.terrain == TerrainType.COAST && cell.height > this.waterLevel && cell.height <= this.beachLevel) {
			cell.terrain = TerrainType.BEACH;
		}
		this.classifyIslandBeach(cell);
	}

	private void classifyIslandBeach(Cell cell) {
		if (cell.terrain == TerrainType.ISLAND_BEACH && cell.height > this.waterLevel && cell.height <= this.beachLevel
				&& !(cell instanceof Cell.BiomeSample)) {
			cell.terrain = TerrainType.BEACH;
		}
	}

	// Heightmap.apply with the overlay, in the order of the Tile path (TileGenerator.fillWithOverlay, then composeWithOverlay);
	// this path has no tile filters, so compose follows climate directly.
	private void applyWithOverlay(FluvialOverlay overlay, Cell cell, int x, int z, boolean applyClimate) {
		this.heightmap.applyTerrainForFilters(cell, x, z);
		boolean owned = overlay.owns(x, z);
		Object scratch = owned ? this.scratch.get(overlay) : null;
		if (owned) {
			FluvialMarks.mark(overlay, this.heightmap, cell, x, z, scratch);
			VolcanoPopulator.modifyVolcanoType(cell, this.heightmap.levels());
		} else if (overlay.suppressesLegacyRivers(cell, x, z)) {
			VolcanoPopulator.modifyVolcanoType(cell, this.heightmap.levels());
		} else {
			this.heightmap.applyRivers(cell, x, z, this.heightmap.continent().getRivermap(cell));
		}
		this.heightmap.finishTerrain(cell, x, z);
		this.heightmap.applyClimate(cell, x, z, applyClimate);
		if (owned) {
			FluvialMarks.afterClimate(overlay, cell, this.heightmap, x, z);
			FluvialMarks.composePoint(overlay, this.heightmap, cell, x, z, scratch, this.marksShores);
		}
	}
}
