package raccoonman.reterraforged.tags;

import java.util.List;
import java.util.stream.Stream;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;

/**
 * The rocks of the strata, which a preset's data pack writes into {@link RTFBlockTags#ROCK}. Members and order decide the layers, and they
 * belong to the identity of stored landmasses. So every block has its own name here: a tag of others would change with the mods installed.
 */
public final class StrataRocks {
	private static final List<Block> ORE_COMPATIBLE = List.of(Blocks.GRANITE, Blocks.ANDESITE, Blocks.STONE, Blocks.DIORITE);
	private static final List<Block> ALL = Stream.concat(ORE_COMPATIBLE.stream(), Stream.of(Blocks.TUFF, Blocks.CALCITE, Blocks.DEEPSLATE)).toList();

	private StrataRocks() {
	}

	/** The rocks of a world with this preset, never null, in the order of the tag. */
	public static List<Block> of(Preset preset) {
		return preset.rulesVersion() >= WorldRules.SURFACE_SETTINGS && !preset.miscellaneous().oreCompatibleStoneOnly ? ALL : ORE_COMPATIBLE;
	}

	/** {@link #of} as registry names. */
	public static List<String> namesOf(Preset preset) {
		return names(of(preset));
	}

	/** Whether these registry names are what some preset writes, and not the choice of another data pack. */
	public static boolean areOfAPreset(List<String> names) {
		return names.equals(names(ORE_COMPATIBLE)) || names.equals(names(ALL));
	}

	private static List<String> names(List<Block> rocks) {
		return rocks.stream().map(rock -> BuiltInRegistries.BLOCK.getKey(rock).toString()).toList();
	}
}
