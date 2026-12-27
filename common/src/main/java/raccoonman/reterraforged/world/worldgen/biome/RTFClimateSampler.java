package raccoonman.reterraforged.world.worldgen.biome;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.world.worldgen.biome.territory.ManagedClimate;

public interface RTFClimateSampler {
	void setSpawnSearchCenter(BlockPos center);

	BlockPos getSpawnSearchCenter();

	default void setSpawnPenaltyOrigin(BlockPos origin) {
	}

	default BlockPos getSpawnPenaltyOrigin() {
		return BlockPos.ZERO;
	}

	/** REALISTIC with a searched spawn: what moves the found spawn onto the landmass the world's landscape was computed for. */
	default void setSpawnLand(@Nullable SpawnLand land) {
	}

	@Nullable
	default SpawnLand getSpawnLand() {
		return null;
	}

	default void setManagedClimate(@Nullable ManagedClimate climate) {
	}

	/** Set where RTF shares out the land or only keeps the rain of the caves: a biome source that is asked with this sampler then answers by it. */
	@Nullable
	default ManagedClimate getManagedClimate() {
		return null;
	}

	@FunctionalInterface
	interface SpawnLand {
		/** The position to hand to the vanilla spawn placement instead of the found one; the found one when it already lands there. */
		BlockPos settle(BlockPos found);

		/** Runs the climate search whose result {@link #settle} moves. */
		default void search(Runnable search) {
			search.run();
		}
	}
}
