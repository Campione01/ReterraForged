package raccoonman.reterraforged.world.worldgen.terrablender;

import java.util.List;

import com.google.common.collect.ImmutableList;

import raccoonman.reterraforged.platform.ModLoaderUtil;

public class TBCompat {
	public static final List<String> TERRABLENDER_COMPAT_MIXINS = ImmutableList.of(mixinClass("terrablender.MixinClimateSampler"), mixinClass("terrablender.MixinNoiseChunk"), mixinClass("terrablender.MixinParameterList"), mixinClass("terrablender.MixinTargetPoint"));
	
	/** Below this block height RTF gives cave biomes room, if {@link #hasUndergroundBiomeCompatTarget}. */
	public static final int CAVE_BIOME_COMPAT_Y_MAX = 48;
	// The installed mods never change; resolved on first use because the mod list is not available when this class loads in every environment.
	private static Boolean undergroundBiomeCompatTarget;

	public static boolean isEnabled() {
		return ModLoaderUtil.isLoaded("terrablender");
	}

	public static boolean hasUndergroundBiomeCompatTarget() {
		Boolean target = undergroundBiomeCompatTarget;
		if(target == null) {
			target = ModLoaderUtil.isLoaded("darkerdepths") || ModLoaderUtil.isLoaded("deeperdarker");
			undergroundBiomeCompatTarget = target;
		}
		return target;
	}

	/** Heights below {@link #CAVE_BIOME_COMPAT_Y_MAX} with the same number have the same region in a column. */
	public static int undergroundCompatLayer(int quartY) {
		return quartY >> 2;
	}
	
	public static boolean isTBMixin(String mixinClassName) {
		return TERRABLENDER_COMPAT_MIXINS.contains(mixinClassName);
	}
	
	private static String mixinClass(String className) {
		return "raccoonman.reterraforged.mixin." + className;
	}
}
