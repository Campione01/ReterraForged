package raccoonman.reterraforged.world.worldgen;

import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

/** Asks for programs of other packages what {@code /locate biome} finds. */
public final class BiomeLocateAccess {
	private BiomeLocateAccess() {}

	/** Looks at the column of the origin only. */
	public static BiomeLocate.Answer at(BiomeSource biomes, Climate.Sampler climate, FluvialOverlay overlay, LevelHeightAccessor level, BlockPos origin,
			Holder<Biome> wanted) {
		try (var search = HydrologySearch.openBiomeLocate(null, overlay, () -> false)) {
			return BiomeLocate.nearest(biomes, climate, level, new BiomeLocate.Question(null, origin, Set.of(wanted), 0, 32, 64));
		}
	}
}
