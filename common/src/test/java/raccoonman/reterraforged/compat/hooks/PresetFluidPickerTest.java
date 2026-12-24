package raccoonman.reterraforged.compat.hooks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.Method;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.Properties;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class PresetFluidPickerTest {
	private static Method select;
	private static Method vanilla;

	@BeforeAll
	static void bootstrap() throws ReflectiveOperationException {
		TestContexts.bootstrapMinecraft();
		select = Class.forName("raccoonman.reterraforged.mixin.MixinNoiseChunk").getDeclaredMethod("reterraforged$presetFluidPicker",
			Aquifer.FluidPicker.class, NoiseSettings.class, NoiseGeneratorSettings.class, Properties.class);
		select.setAccessible(true);
		vanilla = NoiseBasedChunkGenerator.class.getDeclaredMethod("createFluidPicker", NoiseGeneratorSettings.class);
		vanilla.setAccessible(true);
	}

	@Test
	void builtInsKeepTheExactVanillaPicker() throws ReflectiveOperationException {
		for (var preset : List.of(Presets.makeRTFDefault(), Presets.makeLegacyDefault(), Presets.makeLegacyVanillaish(),
				Presets.makeLegacyBeautiful(), Presets.makeLegacyLite(), Presets.makeLegacyHugeBiomes())) {
			var props = preset.world().properties;
			assertEquals(-54, props.lavaLevel);
			var shape = NoiseSettings.create(-props.worldDepth, props.worldDepth + props.worldHeight, 1, 2);
			var settings = settings(shape, props.seaLevel);
			var original = (Aquifer.FluidPicker) vanilla.invoke(null, settings);
			assertSame(original, picker(original, shape, settings, props));
		}
	}

	@Test
	void customLavaLevelUsesTheFullVerticalSpanAndTheConfiguredFluid() throws ReflectiveOperationException {
		var props = Presets.makeRTFDefault().world().properties;
		props.worldDepth = 96;
		props.lavaLevel = -29;
		var shape = NoiseSettings.create(-96, 480, 1, 2);
		var settings = settings(shape, props.seaLevel);
		var original = (Aquifer.FluidPicker) vanilla.invoke(null, settings);
		var selected = picker(original, shape, settings, props);
		assertSame(settings.defaultFluid(), original.computeFluid(0, -30, 0).at(-30));
		var lava = selected.computeFluid(0, -30, 0);
		assertSame(Blocks.LAVA.defaultBlockState(), lava.at(-30));
		assertSame(Blocks.AIR.defaultBlockState(), lava.at(-29));
		var water = selected.computeFluid(0, -29, 0);
		assertSame(settings.defaultFluid(), water.at(-29));
		assertSame(Blocks.AIR.defaultBlockState(), water.at(props.seaLevel));
	}

	@Test
	void mismatchedFloorHeightOrSeaLevelKeepsTheSuppliedPicker() throws ReflectiveOperationException {
		var props = Presets.makeRTFDefault().world().properties;
		props.lavaLevel = -32;
		var shape = NoiseSettings.create(-64, 448, 1, 2);
		var settings = settings(shape, props.seaLevel);
		var original = (Aquifer.FluidPicker) vanilla.invoke(null, settings);
		assertSame(original, picker(original, NoiseSettings.create(-48, 448, 1, 2), settings, props));
		assertSame(original, picker(original, NoiseSettings.create(-64, 384, 1, 2), settings, props));
		assertSame(original, picker(original, shape, settings(shape, props.seaLevel + 1), props));
	}

	private static Aquifer.FluidPicker picker(Aquifer.FluidPicker original, NoiseSettings shape,
			NoiseGeneratorSettings settings, Properties props) throws ReflectiveOperationException {
		return (Aquifer.FluidPicker) select.invoke(null, original, shape, settings, props);
	}

	private static NoiseGeneratorSettings settings(NoiseSettings shape, int seaLevel) {
		var dummy = NoiseGeneratorSettings.dummy();
		return new NoiseGeneratorSettings(shape, dummy.defaultBlock(), Blocks.WATER.defaultBlockState(), dummy.noiseRouter(),
			dummy.surfaceRule(), dummy.spawnTarget(), seaLevel, false, true, false, false);
	}
}
