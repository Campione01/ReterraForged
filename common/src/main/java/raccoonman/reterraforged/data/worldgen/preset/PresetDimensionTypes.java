package raccoonman.reterraforged.data.worldgen.preset;

import java.util.OptionalLong;

import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.UniformInt;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;

public final class PresetDimensionTypes {
	public static final ResourceKey<DimensionType> OVERWORLD = BuiltinDimensionTypes.OVERWORLD;

	public static void bootstrap(Preset preset, BootstrapContext<DimensionType> ctx) {
		WorldSettings worldSettings = preset.world();
		WorldSettings.Properties properties = worldSettings.properties;
		int worldDepth = properties.worldDepth;
		int totalHeight = WorldHeight.span(properties);
		
		ctx.register(OVERWORLD, new DimensionType(OptionalLong.empty(), true, false, false, true, 1.0, true, false,
			-worldDepth, totalHeight, totalHeight, BlockTags.INFINIBURN_OVERWORLD, BuiltinDimensionTypes.OVERWORLD_EFFECTS,
			0.0f, new DimensionType.MonsterSettings(false, true, UniformInt.of(0, 7), 0)));
	}
}
