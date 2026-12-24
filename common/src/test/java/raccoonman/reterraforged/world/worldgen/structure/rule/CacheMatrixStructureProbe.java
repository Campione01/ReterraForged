package raccoonman.reterraforged.world.worldgen.structure.rule;

import java.lang.reflect.Method;
import java.util.function.Predicate;

import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

/** Test access to the actual start predicates, without constructing a patched RandomState or generating pieces. */
public final class CacheMatrixStructureProbe {
	private final CellTest rule = StructureRules.cellTest(0.225F, TerrainType.MOUNTAIN_CHAIN, TerrainType.MOUNTAINS_1,
		TerrainType.MOUNTAINS_2, TerrainType.MOUNTAINS_3);
	private final Method treasureBiomes;

	public CacheMatrixStructureProbe() throws ReflectiveOperationException {
		treasureBiomes = Class.forName("raccoonman.reterraforged.mixin.MixinStructure")
			.getDeclaredMethod("reterraforged$treasureBiomes", GeneratorContext.class, RandomState.class, ChunkPos.class, Predicate.class);
		treasureBiomes.setAccessible(true);
	}

	public boolean allowed(GeneratorContext context, int x, int z) {
		return rule.test(context, x, z);
	}

	public boolean clear(GeneratorContext context, int x, int z) {
		Cell start = new Cell();
		context.lookup.applyCell(start.reset(), x, z, false);
		return FluvialStructureClearance.isClear(context.lookup, start, x, z);
	}

	@SuppressWarnings("unchecked")
	public Predicate<Holder<Biome>> treasureBiomes(GeneratorContext context, ChunkPos pos, Predicate<Holder<Biome>> vanilla)
			throws ReflectiveOperationException {
		return (Predicate<Holder<Biome>>) treasureBiomes.invoke(null, context, null, pos, vanilla);
	}
}
