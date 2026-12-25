package raccoonman.reterraforged.world.worldgen.structure.rule;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.levelgen.structure.Structure;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;

/**
 * #149: keeps village structure starts out of REALISTIC channels and lakes so a village does not interrupt a narrow river or
 * a lake shore. This is deliberately narrower than the legacy structure rules:
 * <ul>
 * <li>only structures in the {@code minecraft:village} structure tag are checked, so swamp huts and every other structure keep
 * their vanilla verdict (the old global scan in MixinStructure also applied the legacy cutoff to swamp huts);</li>
 * <li>only a REALISTIC overlay with an RTF generator context is checked; with REALISTIC off or outside an RTF world nothing
 * is sampled and the vanilla result is returned unchanged;</li>
 * <li>every block in the {@link #RADIUS}-block square around the start is tested rather than a 4-block grid, so a one-block
 * narrow stream or a lake shore between former grid samples is still found, including across chunk boundaries;</li>
 * <li>only freshwater {@link FluvialLandform#CHANNEL} and {@link FluvialLandform#LAKE} refuse a start. Ocean
 * ({@link FluvialLandform#SEA}), floodplains, walls, banks and dry landforms are accepted.</li>
 * </ul>
 */
public final class VillageFluvialClearance {
	public static final int RADIUS = FluvialStructureClearance.RADIUS;

	private VillageFluvialClearance() {
	}

	/**
	 * Hook entry: true keeps the generation point unchanged. Non-RTF random states and REALISTIC-off contexts return true before
	 * touching any registry or terrain lookup.
	 */
	public static boolean allows(Structure structure, Structure.GenerationContext context, BlockPos position) {
		if (structure == null || context == null || position == null) {
			return true;
		}
		if (!((Object) context.randomState() instanceof RTFRandomState randomState)) {
			return true;
		}
		return allows(structure, context.registryAccess(), randomState.generatorContext(), position);
	}

	static boolean allows(Structure structure, @Nullable RegistryAccess registries, @Nullable GeneratorContext generatorContext, BlockPos position) {
		if (position == null || generatorContext == null || generatorContext.fluvialOverlay() == null || generatorContext.lookup == null) {
			return true;
		}
		if (!isVillage(registries, structure)) {
			return true;
		}
		return isClear(generatorContext.lookup, position.getX(), position.getZ());
	}

	static boolean isVillage(@Nullable RegistryAccess registries, @Nullable Structure structure) {
		if (registries == null || structure == null) {
			return false;
		}
		var lookup = registries.lookup(Registries.STRUCTURE);
		if (lookup.isEmpty()) {
			return false;
		}
		var village = lookup.get().get(StructureTags.VILLAGE);
		return village.isPresent() && village.get().stream().anyMatch(holder -> holder.value() == structure);
	}

	static boolean isClear(WorldLookup lookup, int x, int z) {
		Cell sample = new Cell();
		if (holdsWater(lookup, sample, x, z)) {
			return false;
		}
		for (int dz = -RADIUS; dz <= RADIUS; dz++) {
			for (int dx = -RADIUS; dx <= RADIUS; dx++) {
				if ((dx != 0 || dz != 0) && holdsWater(lookup, sample, x + dx, z + dz)) {
					return false;
				}
			}
		}
		return true;
	}

	private static boolean holdsWater(WorldLookup lookup, Cell sample, int x, int z) {
		lookup.applyCell(sample.reset(), x, z, false);
		return FluvialLandform.holdsWater(sample.fluvialLandform);
	}
}
