package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.CancellationException;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.PackedErosion;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileCost;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;

/** One worker owns this placement callback. Ordinary world generation never installs it. */
final class ShoreFilters extends WorldFilters implements TileGenerator.PlacementFilters {
	private final RowCheck rowCheck;

	ShoreFilters(GeneratorContext context) {
		this(context, new RowCheck());
	}

	private ShoreFilters(GeneratorContext context, RowCheck check) {
		super(context, PackedErosion.factory(context, check), check);
		this.rowCheck = check;
	}

	@Override
	public void applyPlacement(Tile tile, Runnable finishTerrain, @Nullable TileCost cost, Runnable checkCancelled) {
		this.rowCheck.callback = checkCancelled;
		try {
			super.apply(tile, true, finishTerrain, cost);
		} finally {
			this.rowCheck.callback = null;
		}
	}

	private static final class RowCheck implements Runnable {
		@Nullable private Runnable callback;

		@Override
		public void run() {
			if (Thread.currentThread().isInterrupted()) throw new CancellationException("Shore erosion interrupted");
			if (this.callback != null) this.callback.run();
		}
	}
}
