package raccoonman.reterraforged.world.worldgen.biome;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;

public interface RTFClimateSampler {
	/** Only a bound server sampler has a stable world identity. */
	default void bindSampleLookup(@Nullable raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup lookup) {}

	@Nullable
	default raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup sampleLookup() { return null; }

	default void bindUndergroundBiomes(@Nullable UndergroundBiomeBanding banding) {}

	@Nullable
	default UndergroundBiomeBanding undergroundBiomes() { return null; }

	/** Derived samplers share biome rules, not the global sampler's point-cache identity. */
	static void copyUndergroundBiomes(Object source, Object target) {
		if (source instanceof RTFClimateSampler from && target instanceof RTFClimateSampler to) {
			to.bindUndergroundBiomes(from.undergroundBiomes());
		}
	}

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
