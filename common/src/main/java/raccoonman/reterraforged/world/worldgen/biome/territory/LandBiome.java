package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.List;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;

/**
 * A biome of the land: where it belongs, and how common it is in a world of its own mod alone. All numbers are whole, in {@link #MILLIONTHS}.
 *
 * @param modId the mod whose biome it is
 * @param level its own temperature on the scale of the temperature levels: 0 is snow, four whole ones are desert
 * @param homes the climates where it is at home, in their order; never none
 * @param plains by the ordinal of {@link LandClimate}: the part of the climate's plains and hills that it has in its own mod's world. Never 0 where
 *     it is at home, and not always 0 in other climates within one level of its own temperature; all 0 for a biome with {@code grounds}
 * @param highGround the same for the plateaus and slopes of mountains; 0 wherever its mod never puts it up there
 * @param grounds the only ground it is made for, any one of them; empty for a biome that takes the plains as well
 */
public record LandBiome(ResourceKey<Biome> biome, String modId, int level, List<LandClimate> homes, List<Integer> plains, List<Integer> highGround, List<Ground> grounds) {
	/** One whole. */
	public static final int MILLIONTHS = 1_000_000;

	public boolean isAtHomeIn(LandClimate climate) {
		return this.homes.contains(climate);
	}

	/**
	 * A kind of ground, such as peaks or wet lowland, in the whole numbers of {@link Climate#quantizeCoord}: 10,000 is 1.
	 *
	 * @param weirdness for either sign: it only tells apart the two variants of the same ground
	 * @param parts by the ordinal of {@link LandClimate}: the part of just this ground that the biome has there in its own mod's world, half of it
	 *     for each of the two variants; 0 where it is not at home
	 */
	public record Ground(Climate.Parameter continentalness, Climate.Parameter erosion, Climate.Parameter weirdness, List<Integer> parts) {
	}
}
