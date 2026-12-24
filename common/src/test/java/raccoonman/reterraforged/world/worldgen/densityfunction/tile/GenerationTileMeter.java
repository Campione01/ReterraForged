package raccoonman.reterraforged.world.worldgen.densityfunction.tile;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import net.minecraft.world.level.ChunkPos;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;

/** Count actual batch submissions on the unmodified generator, including requests outside WorldLookup. */
public final class GenerationTileMeter extends TileCache {
	private final AtomicInteger submitted = new AtomicInteger();
	private final int batches;
	private final List<ChunkPos> built = new ArrayList<>();

	public GenerationTileMeter(GeneratorContext context, int tileSize, int batchCount) {
		super(tileSize, false, context.generator);
		this.batches = batchCount * batchCount;
		var executor = context.generator.getExecutor();
		context.generator.setExecutor(work -> {
			submitted.incrementAndGet();
			executor.execute(work);
		});
	}

	@Override
	public Tile provide(int tx, int tz) {
		// The fixture runs one chunk at a time, and never queues. A real generation
		// dispatches batchCount squared fill jobs before this synchronous call returns.
		int start = submitted.get();
		Tile result = super.provide(tx, tz);
		int jobs = submitted.get() - start;
		if (jobs != 0) {
			if (jobs != batches) throw new AssertionError("Overlapping or incomplete generation: " + jobs);
			built.add(new ChunkPos(tx, tz));
		}
		return result;
	}

	public int built() {
		return built.size();
	}

	public List<ChunkPos> since(int index) {
		return List.copyOf(built.subList(index, built.size()));
	}

	public int resident() throws Exception {
		return TileCacheFixtures.entries(this);
	}

	/** Only for arranging the next arm, never during the measured interval. */
	public void resetForTrial() throws Exception {
		TileCacheFixtures.cacheOf(this).clear();
		built.clear();
	}
}
