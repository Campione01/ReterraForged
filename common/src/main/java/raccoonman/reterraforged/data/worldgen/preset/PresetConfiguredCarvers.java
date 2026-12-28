package raccoonman.reterraforged.data.worldgen.preset;

import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.data.worldgen.Carvers;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.ConstantFloat;
import net.minecraft.util.valueproviders.FloatProvider;
import net.minecraft.util.valueproviders.TrapezoidFloat;
import net.minecraft.util.valueproviders.UniformFloat;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.carver.CanyonCarverConfiguration;
import net.minecraft.world.level.levelgen.carver.CarverDebugSettings;
import net.minecraft.world.level.levelgen.carver.CaveCarverConfiguration;
import net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;
import net.minecraft.world.level.levelgen.carver.WorldCarver;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.world.level.levelgen.heightproviders.UniformHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.CaveSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.CaveSettings.CompatibilityMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.Properties;
import raccoonman.reterraforged.platform.ModLoaderUtil;
import raccoonman.reterraforged.world.worldgen.floatproviders.LegacyCanyonYScale;
import raccoonman.reterraforged.world.worldgen.heightproviders.LegacyCarverHeight;

public class PresetConfiguredCarvers {
	/** Where caves and deep caves begin at the lowest. */
	private static final int BLOCKS_ABOVE_FLOOR = 8;

	//TODO make lava level configurable
	public static void bootstrap(Preset preset, BootstrapContext<ConfiguredWorldCarver<?>> ctx) {
		CaveSettings caveSettings = preset.caves();
		if(preserveVanillaCarvers(caveSettings.compatibilityMode)) {
			return;
		}
        HolderGetter<Block> blocks = ctx.lookup(Registries.BLOCK);
        
		ctx.register(Carvers.CAVE, WorldCarver.CAVE.configured(new CaveCarverConfiguration(caveSettings.caveCarverProbability, modifiedCaveY(caveSettings, preset.world().properties), modifiedCaveYScale(caveSettings), VerticalAnchor.aboveBottom(8), CarverDebugSettings.of(false, Blocks.CRIMSON_BUTTON.defaultBlockState()), blocks.getOrThrow(BlockTags.OVERWORLD_CARVER_REPLACEABLES), modifiedCaveHorizontalRadiusMultiplier(caveSettings), modifiedCaveVerticalRadiusMultiplier(caveSettings), modifiedCaveFloorLevel(caveSettings))));
		ctx.register(Carvers.CAVE_EXTRA_UNDERGROUND, WorldCarver.CAVE.configured(new CaveCarverConfiguration(modifiedDeepCaveProbability(caveSettings), fromTheFloor(deepCaveRange(preset.world().properties)), UniformFloat.of(0.1F, 0.9F), VerticalAnchor.aboveBottom(8), CarverDebugSettings.of(false, Blocks.OAK_BUTTON.defaultBlockState()), blocks.getOrThrow(BlockTags.OVERWORLD_CARVER_REPLACEABLES), UniformFloat.of(0.7F, 1.4F), UniformFloat.of(0.8F, 1.3F), UniformFloat.of(-1.0F, -0.4F))));
		ctx.register(Carvers.CANYON, WorldCarver.CANYON.configured(new CanyonCarverConfiguration(caveSettings.ravineCarverProbability, modifiedRavineY(caveSettings, preset.world().properties), ConstantFloat.of(3.0F), VerticalAnchor.aboveBottom(8), CarverDebugSettings.of(false, Blocks.WARPED_BUTTON.defaultBlockState()), blocks.getOrThrow(BlockTags.OVERWORLD_CARVER_REPLACEABLES), modifiedRavineYScale(caveSettings), new CanyonCarverConfiguration.CanyonShapeConfiguration(UniformFloat.of(0.75F, 1.0F), TrapezoidFloat.of(0.0F, 6.0F, 2.0F), 3, UniformFloat.of(0.75F, 1.0F), 1.0F, 0.0F))));
	}

	private static boolean preserveVanillaCarvers(CompatibilityMode mode) {
		return switch(mode) {
		case AUTO -> isUndergroundBiomeCompatLoaded();
		case RTF -> false;
		case VANILLA -> true;
		};
	}

	private static boolean isUndergroundBiomeCompatLoaded() {
		return ModLoaderUtil.isLoaded("darkerdepths") || ModLoaderUtil.isLoaded("deeperdarker");
	}

	private static HeightProvider modifiedCaveY(CaveSettings caveSettings, Properties properties) {
		return caveSettings.legacyCarverDistribution ? LegacyCarverHeight.of(0, 8, 120) : fromTheFloor(caveRange(properties));
	}

	private static HeightProvider uniformHeight(CarverYRange range) {
		return UniformHeight.of(VerticalAnchor.absolute(range.minInclusive()), VerticalAnchor.absolute(range.maxInclusive()));
	}

	/** The lower end counts from the floor of the dimension that is carved: those of other mods have these carvers too, and floors of their own. */
	private static HeightProvider fromTheFloor(CarverYRange range) {
		return UniformHeight.of(VerticalAnchor.aboveBottom(BLOCKS_ABOVE_FLOOR), VerticalAnchor.absolute(range.maxInclusive()));
	}

	static CarverYRange caveRange(Properties properties) {
		return boundedRange(properties, (long) BLOCKS_ABOVE_FLOOR - properties.worldDepth, 180L);
	}

	static CarverYRange deepCaveRange(Properties properties) {
		return boundedRange(properties, (long) BLOCKS_ABOVE_FLOOR - properties.worldDepth, 47L);
	}

	static CarverYRange ravineRange(Properties properties) {
		return boundedRange(properties, 10L, 67L);
	}

	private static CarverYRange boundedRange(Properties properties, long requestedMin, long requestedMax) {
		long dimensionMin = -(long) properties.worldDepth;
		long dimensionMax = WorldHeight.get(properties) - 1L;
		long min = Math.clamp(requestedMin, dimensionMin, dimensionMax);
		long max = Math.clamp(requestedMax, min, dimensionMax);
		return new CarverYRange((int) min, (int) max);
	}

	static record CarverYRange(int minInclusive, int maxInclusive) {}
	
	private static FloatProvider modifiedCaveYScale(CaveSettings caveSettings) {
		return caveSettings.legacyCarverDistribution ? ConstantFloat.of(0.5F) : UniformFloat.of(0.1F, 0.9F);
	}
	
	private static FloatProvider modifiedCaveFloorLevel(CaveSettings caveSettings) {
		return caveSettings.legacyCarverDistribution ? ConstantFloat.of(-0.7F) : UniformFloat.of(-1.0F, -0.4F);
	}
	
	private static FloatProvider modifiedCaveHorizontalRadiusMultiplier(CaveSettings caveSettings) {
		return caveSettings.legacyCarverDistribution ? ConstantFloat.of(1.0F) : UniformFloat.of(0.7F, 1.4F);
	}
	
	private static FloatProvider modifiedCaveVerticalRadiusMultiplier(CaveSettings caveSettings) {
		return caveSettings.legacyCarverDistribution ? ConstantFloat.of(1.0F) : UniformFloat.of(0.8F, 1.3F);
	}
	
	private static float modifiedDeepCaveProbability(CaveSettings caveSettings) {
		return caveSettings.legacyCarverDistribution ? 0.0F : caveSettings.deepCaveCarverProbability;
	}
	
	private static HeightProvider modifiedRavineY(CaveSettings caveSettings, Properties properties) {
		return caveSettings.legacyCarverDistribution ? LegacyCarverHeight.of(20, 8, 40) : uniformHeight(ravineRange(properties));
	}
	
	private static FloatProvider modifiedRavineYScale(CaveSettings caveSettings) {
		return caveSettings.legacyCarverDistribution ? new LegacyCanyonYScale() : UniformFloat.of(-0.125F, 0.125F);
	}
}
