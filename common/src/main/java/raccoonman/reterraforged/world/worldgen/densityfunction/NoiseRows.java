package raccoonman.reterraforged.world.worldgen.densityfunction;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.world.worldgen.PresetAquiferFluidPicker;

/**
 * How many rows of noise cells of a chunk can hold more than air. The noise step never writes air, so the rows above need not be computed.
 * <p>They begin above the highest column of the ground, where {@link AirProof} shows that no density of the router makes stone; at least
 * {@link AirProof#AQUIFER_REACH_BLOCKS} blocks above the sea, the lava and the surface of the chunk, one of which bounds every water
 * level of its aquifers; and above the last block to which the chunk's own beardifier adds something. That one is asked for every block
 * below {@link StructureBeard#endOf}, which is the top of the world when the reach of a change is unknown. Rivers and lakes come with the surface step and need no room here.
 */
public final class NoiseRows {
	private NoiseRows() {
	}

	/** The noise chunk of a chunk that is filled. */
	public interface Host {
		/**
		 * Called right before its interpolation starts. Until that ends the corners of the noise cells above the result are not computed.
		 *
		 * @param randomState the one this noise chunk was made with
		 * @param rows all rows of the chunk
		 * @return the rows to fill, counted from the bottom; all of them when it is not known what the ones above hold
		 */
		int reterraforged$rowsToFill(RandomState randomState, int rows);

		/**
		 * The method of the game in which our hook turned out to be missing, because another mod has changed it, once the interpolation has ended.
		 * Null when both worked and before that end, so also for a chunk whose noise comes from the disk.
		 */
		@Nullable
		String reterraforged$missingHook();
	}

	/** Reports a missing hook to the log of the world. Called when the surface step of a chunk begins. */
	public static void reportMissingHook(@Nullable AirProof proof, ChunkAccess chunk, NoiseChunk noiseChunk) {
		// Other mods fill chunks of their own in their own ways. Those have not been through the noise step.
		if (proof == null || chunk.isUpgrading() || chunk.getPersistedStatus() != ChunkStatus.NOISE) {
			return;
		}
		String missing = ((Host) noiseChunk).reterraforged$missingHook();
		if (missing != null) {
			proof.reportFullHeight("hook unavailable in " + missing);
		}
	}

	/** Lava below a height and one fluid above it. */
	public record PresetFluids(Aquifer.FluidStatus lava, Aquifer.FluidStatus fluid, int lavaBelowY) implements Aquifer.FluidPicker {
		@Override
		public Aquifer.FluidStatus computeFluid(int x, int y, int z) {
			return y < this.lavaBelowY ? this.lava : this.fluid;
		}
	}

	/**
	 * @param ground {@link CellSampler.Field#HEIGHT} as the density of this chunk reads it
	 * @param beard what structures and mods add to the density of this chunk
	 * @param fluids the picker of the aquifer of this chunk, which has to be the game's own noise based one
	 * @param minX, minZ the first column of the chunk
	 * @param minY the first block of the noise
	 * @return the rows to fill, counted from the bottom, at least one
	 */
	public static int toFill(AirProof proof, DensityFunction ground, DensityFunction beard, Aquifer.FluidPicker fluids,
			int minX, int minZ, int minY, int rows, int rowBlocks) {
		if (!(fluids instanceof PresetAquiferFluidPicker) && !hasTwoLevels(fluids)) {
			proof.reportFullHeight("unknown fluids " + fluids.getClass().getName());
			return rows;
		}
		MutableFunctionContext at = new MutableFunctionContext();
		double lowest = Double.POSITIVE_INFINITY, highest = Double.NEGATIVE_INFINITY;
		for (int z = 0; z < 16; z++) {
			for (int x = 0; x < 16; x++) {
				double height = ground.compute(at.at(minX + x, minY, minZ + z));
				lowest = Math.min(lowest, height);
				highest = Math.max(highest, height);
			}
		}
		// Aquifer centres can lie outside the chunk. The first column alone cannot bound lava on the land beside it.
		var lower = fluids instanceof PresetAquiferFluidPicker columns ? columns.highestLava() : fluids.computeFluid(minX, Integer.MIN_VALUE, minZ);
		var upper = fluids.computeFluid(minX, Integer.MAX_VALUE, minZ);
		int topY = minY + rows * rowBlocks;
		int filled = 1, unproven = rows;
		while (filled < unproven) {
			int row = filled + unproven >>> 1;
			int firstY = minY + row * rowBlocks;
			if (endsBelow(lower, firstY) && endsBelow(upper, firstY)
					&& proof.airFrom(firstY, topY, lowest, highest)) {
				unproven = row;
			} else {
				filled = row + 1;
			}
		}
		if (beard == DensityFunctions.BeardifierMarker.INSTANCE) {
			return filled;
		}
		int firstY = minY + filled * rowBlocks;
		int endY = Math.max(firstY, StructureBeard.endOf(beard, at, minX, minZ, minY, topY));
		return Math.max(filled, highestBeard(beard, at, minX, minZ, firstY, endY, minY, rowBlocks));
	}

	/** The rows up to the last block between firstY and topY to which the beard adds something, 0 without one. */
	private static int highestBeard(DensityFunction beard, MutableFunctionContext at, int minX, int minZ, int firstY, int topY, int minY, int rowBlocks) {
		for (int y = topY - 1; y >= firstY; y--) {
			for (int z = 0; z < 16; z++) {
				for (int x = 0; x < 16; x++) {
					if (!(beard.compute(at.at(minX + x, y, minZ + z)) <= 0.0)) {
						return (y - minY) / rowBlocks + 1;
					}
				}
			}
		}
		return 0;
	}

	/** The game's own picker and ours have one level at the bottom and one from some height on, the same in every column. */
	private static boolean hasTwoLevels(Aquifer.FluidPicker fluids) {
		Class<?> type = fluids.getClass();
		return type == PresetFluids.class || type.isHidden() && type.getNestHost() == NoiseBasedChunkGenerator.class;
	}

	/** The aquifer asks for the fluid far below the world where a column beside a chunk has no surface, and there it has to be one. */
	private static boolean endsBelow(Aquifer.FluidStatus fluid, int firstY) {
		BlockState type = fluid.at(Integer.MIN_VALUE);
		return !type.isAir() && fluid.at(firstY - AirProof.AQUIFER_REACH_BLOCKS).isAir();
	}
}
