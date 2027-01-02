package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import java.util.LinkedHashMap;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.QuartPos;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.biome.territory.ManagedClimate;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/** Chunk-bound climate on the locate worker. No chunk, terrain or sampler is published to the level. */
public final class BiomeAreaSamples {
	private final Climate.Sampler world;
	private final @Nullable TileCache tiles;
	private @Nullable TileGenerator generator;
	private final Map<Long, Tile> dry = new LinkedHashMap<>(8, 0.75F, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<Long, Tile> eldest) {
			// A square can straddle the corner of four tiles.
			return this.size() > 4;
		}
	};
	private @Nullable Climate.Sampler last;
	private int lastX, lastZ;

	/** One per query. A level without an RTF tile cache already has the climate it needs. */
	public BiomeAreaSamples(Climate.Sampler world, @Nullable TileCache tiles) {
		this.world = world;
		this.tiles = tiles;
	}

	/** A finished tile needs no unfiltered lead, whose heights could miss a cave near the surface. */
	public boolean ready(int quartX, int quartZ) {
		if (this.tiles == null) return true;
		int tx = this.tiles.chunkToTile(QuartPos.toSection(quartX)), tz = this.tiles.chunkToTile(QuartPos.toSection(quartZ));
		if (this.tiles.provideIfFinished(tx, tz) != null || this.dry.containsKey(PosUtil.pack(tx, tz))) return true;
		var overlay = this.tiles.getGenerator().getFluvialOverlay();
		if (overlay == null || HydrologySearch.reading(overlay) != HydrologySearch.Reading.GENERATED) return false;
		try {
			return HydrologySearch.decidedTiles().holds(this.tiles, tx, tz);
		} catch (HydrologySearch.Unavailable missing) {
			return false;
		}
	}

	/** The sampler for this column of quarts, within the generated reading of a search. */
	public Climate.Sampler at(int quartX, int quartZ) {
		if (this.tiles == null) return this.world;
		int cx = QuartPos.toSection(quartX), cz = QuartPos.toSection(quartZ);
		if (this.last != null && cx == this.lastX && cz == this.lastZ) return this.last;
		Tile tile = this.tile(this.tiles.chunkToTile(cx), this.tiles.chunkToTile(cz));
		Tile.Chunk chunk = tile.getChunkReader(cx, cz);
		var columns = new CellSampler.Cache2d();
		DensityFunction.Visitor bind = function -> function instanceof CellSampler cell
			? cell.new CacheChunk(chunk, columns, cx, cz) : function;
		var sampler = new Climate.Sampler(this.world.temperature().mapAll(bind), this.world.humidity().mapAll(bind),
			this.world.continentalness().mapAll(bind), this.world.erosion().mapAll(bind), this.world.depth().mapAll(bind),
			this.world.weirdness().mapAll(bind), this.world.spawnTarget());
		sampler = ManagedClimate.forSearchChunk(this.world, sampler, bind);
		this.lastX = cx;
		this.lastZ = cz;
		return this.last = sampler;
	}

	private Tile tile(int tx, int tz) {
		var overlay = this.tiles.getGenerator().getFluvialOverlay();
		if (overlay != null) {
			if (HydrologySearch.reading(overlay) != HydrologySearch.Reading.GENERATED) throw HydrologySearch.unavailable();
			return HydrologySearch.decidedTiles().provide(this.tiles, tx, tz);
		}
		Tile ready = this.tiles.provideIfFinished(tx, tz);
		if (ready != null) return ready;
		// Without an overlay there is nothing for DecidedTiles to retain or classify.
		return this.dry.computeIfAbsent(PosUtil.pack(tx, tz), key -> {
			if (this.generator == null) this.generator = this.tiles.getGenerator().sharing(ThreadPools.BACKGROUND);
			return HydrologySearch.await(this.generator.generate(tx, tz).thenApply(PackedTile::of));
		});
	}
}
