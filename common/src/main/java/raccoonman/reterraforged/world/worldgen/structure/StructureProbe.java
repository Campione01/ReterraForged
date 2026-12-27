package raccoonman.reterraforged.world.worldgen.structure;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import net.minecraft.core.SectionPos;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;

/**
 * Between {@link #enter} and {@link #exit} a query for one column on this thread takes the unfiltered height of the column, where it would
 * otherwise make the whole tile first. For searches that only ask where a structure could start: the start itself is made outside of the
 * scope, from the tile. Changes nothing with Realistic Hydrology, which has limits of its own for these searches.
 */
public final class StructureProbe {
	private static final ThreadLocal<Integer> DEPTH = new ThreadLocal<>();
	private static final AtomicBoolean FIRST_BYPASS = new AtomicBoolean();
	private static final AtomicBoolean LOOKUP_FAILED = new AtomicBoolean();

	private StructureProbe() {
	}

	/** Both searches ask about a possible start. Only the chunk system needs the final footprint. */
	public static boolean searching() {
		return HydrologySearch.active() || DEPTH.get() != null;
	}

	public static void enter() {
		Integer depth = DEPTH.get();
		DEPTH.set(depth == null ? 1 : depth + 1);
	}

	public static void exit() {
		Integer depth = DEPTH.get();
		if(depth == null || depth == 1) {
			DEPTH.remove();
		} else {
			DEPTH.set(depth - 1);
		}
	}

	/**
	 * Whether a query on this thread is to read the terrain without its tile. Waits for a tile that is being made, but starts none.
	 *
	 * @param randomState of the level; only RTF's own ever answers true
	 * @param cellCountXZ of the noise chunk, 1 for a query for one column
	 * @param minBlockX a block in the chunk of the column, as is minBlockZ
	 */
	public static boolean bypass(Object randomState, int cellCountXZ, int minBlockX, int minBlockZ) {
		if(cellCountXZ != 1 || LOOKUP_FAILED.get() || DEPTH.get() == null) {
			return false;
		}
		try {
			if(!(randomState instanceof RTFRandomState rtf)) {
				return false;
			}
			GeneratorContext context = rtf.generatorContext();
			TileCache cache = context == null ? null : context.cache;
			if(cache == null || context.fluvialOverlay() != null) {
				return false;
			}
			int chunkX = SectionPos.blockToSectionCoord(minBlockX);
			int chunkZ = SectionPos.blockToSectionCoord(minBlockZ);
			// Present entries include in-flight tiles: this waits for them without queuing new work.
			if(cache.provideAtChunkIfPresent(chunkX, chunkZ) != null) {
				return false;
			}
			if(FIRST_BYPASS.compareAndSet(false, true)) {
				RTFCommon.LOGGER.info("Structure probe sampled chunk {},{} per column without building ReTerraForged tile {},{} (first such probe; repeats are not logged)",
					chunkX, chunkZ, cache.chunkToTile(chunkX), cache.chunkToTile(chunkZ));
			}
			return true;
		} catch(CancellationException cancelled) {
			// Of a preview that was interrupted, and not of the lookup. The tile path ends it in its own way.
			return false;
		} catch(Exception | LinkageError failure) {
			if(LOOKUP_FAILED.compareAndSet(false, true)) {
				RTFCommon.LOGGER.error("The tile lookup for a structure probe failed. Structure probes use ReTerraForged's original tile path for the rest of this session.", failure);
			}
			return false;
		}
	}
}
