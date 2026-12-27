package raccoonman.reterraforged.world.worldgen;

import org.jetbrains.annotations.Nullable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.DensityFunction;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.AirProof;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

public interface RTFRandomState {
	void initialize(ServerLevel level);

	default void initialize(ServerLevel level, ChunkGenerator generator) {
		this.initialize(level);
	}
	
	@Nullable
	Preset preset();

	@Nullable
	GeneratorContext generatorContext();

	/** The REALISTIC overlay this state's context generates with, for add-ons; null when there is none. */
	@Nullable
	default FluvialOverlay fluvialOverlay() {
		GeneratorContext context = this.generatorContext();
		return context == null ? null : context.fluvialOverlay();
	}

	/**
	 * The biome source of the generator this state was initialized for, to read biomes beyond the chunk being generated (a
	 * WorldGenRegion holds only its own chunks); null before initialize or for a state that does not keep it.
	 */
	@Nullable
	default net.minecraft.world.level.biome.BiomeSource biomeSource() {
		return null;
	}

	/** Shows where the chunks of this state hold only air; null before initialize or when its noise router cannot be read. */
	@Nullable
	default AirProof airProof() {
		return null;
	}

	/** Withdraws the overlay this state registered for add-ons (its level is closing); nothing when it registered none. */
	default void unbindFluvialOverlay() {
	}
	
	/** Releases the generator and any world resources owned by this state. */
	default void closeGeneratorContext() {
		try {
			this.unbindFluvialOverlay();
		} finally {
			GeneratorContext.closeQuietly(this.generatorContext());
		}
	}

	DensityFunction wrap(DensityFunction function);

	Noise seed(Noise noise);
}
