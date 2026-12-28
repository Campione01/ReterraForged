package raccoonman.reterraforged.world.worldgen.feature;

import java.util.Map;
import java.util.function.BooleanSupplier;

import com.google.common.collect.MapMaker;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

/**
 * What the scree of a world is made of: patches of andesite, tuff, coarse dirt and gravel some dozen blocks wide, and moss over a part of them.
 * What it answers never changes, and any thread may use it.
 */
public final class ScreeMaterials {
	private static final int PATCH_BLOCKS = 40, SHIFT_LENGTH_BLOCKS = 50;
	/** Moss follows the patches of a place this far away at most, so that it has borders of its own. */
	private static final float SHIFT_BLOCKS = 22;
	private static final float RAGGED_EDGE = 0.12F;
	/**
	 * Upper ends of the parts on the noise of the patches. It runs from 0 to 1 but lies near the middle: one seventh of the ground is below the
	 * first of them, one between the first and the second, two between the second and the third, and tuff has the rest.
	 */
	private static final float GRAVEL = 0.345F, COARSE_DIRT = 0.421F, ANDESITE = 0.524F;
	/** One seventh of the ground is above it. */
	private static final float MOSS_ABOVE = 0.655F;
	private static final int EDGE_SALT = 3, MIX_SALT = 4;

	private final Noise patches, shiftX, shiftZ;
	/** A value of its own for each block. */
	private final Noise grain;
	/** The biomes asked so far, and whether moss grows in them. */
	private final Map<Biome, Boolean> mossyBiomes = new MapMaker().weakKeys().makeMap();

	/** Whoever has a {@link GeneratorContext} asks that. @param seed that of the surface settings */
	public ScreeMaterials(int seed) {
		this.patches = Noises.perlin(seed + 7780, PATCH_BLOCKS, 1);
		this.shiftX = Noises.perlin(seed + 1004, SHIFT_LENGTH_BLOCKS, 1);
		this.shiftZ = Noises.perlin(seed + 2015, SHIFT_LENGTH_BLOCKS, 1);
		this.grain = Noises.white(seed, 1);
	}

	/** {@link SurfaceErosion#mossGrows}, which takes some time, once for each biome. */
	boolean mossGrows(Biome biome) {
		return this.mossyBiomes.computeIfAbsent(biome, SurfaceErosion::mossGrows);
	}

	/** @param mossGrows whether the climate lets moss grow, asked where it would lie; if not, gravel and coarse dirt lie mixed in its place */
	BlockState at(int x, int z, BooleanSupplier mossGrows) {
		if (this.isMossy(x, z)) {
			return (mossGrows.getAsBoolean() ? Blocks.MOSS_BLOCK : this.grain.compute(x, z, MIX_SALT) < 0.5F ? Blocks.GRAVEL : Blocks.COARSE_DIRT).defaultBlockState();
		}
		float patch = this.patches.compute(x, z, 0);
		return (patch <= GRAVEL ? Blocks.GRAVEL : patch <= COARSE_DIRT ? Blocks.COARSE_DIRT : patch <= ANDESITE ? Blocks.ANDESITE : Blocks.TUFF).defaultBlockState();
	}

	private boolean isMossy(int x, int z) {
		float shiftedX = x + this.shiftX.compute(x, z, 0) * SHIFT_BLOCKS, shiftedZ = z + this.shiftZ.compute(x, z, 0) * SHIFT_BLOCKS;
		return this.patches.compute(shiftedX, shiftedZ, 0) + (this.grain.compute(x, z, EDGE_SALT) - 0.5F) * RAGGED_EDGE > MOSS_ABOVE;
	}
}
