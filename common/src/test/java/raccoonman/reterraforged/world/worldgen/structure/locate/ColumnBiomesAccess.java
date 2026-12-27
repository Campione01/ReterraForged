package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.util.Set;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkGenerator;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;

/** Asks for programs of other packages what a structure search finds in a column. */
public final class ColumnBiomesAccess {
	private ColumnBiomesAccess() {}

	public static Set<Holder<Biome>> at(ChunkGenerator generator, Climate.Sampler sampler, GeneratorContext context, int blockX, int blockZ) {
		try (var search = HydrologySearch.openStructureLocate(null, context.fluvialOverlay(), () -> false)) {
			return new ColumnBiomes(generator, sampler, context).at(blockX, blockZ);
		}
	}
}
