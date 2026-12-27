package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseRouter;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.test.WovenGame;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.PresetAquiferFluidPicker;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.densityfunction.AirProof;
import raccoonman.reterraforged.world.worldgen.densityfunction.NoiseRows;

/** The rows of air that the noise step leaves out, in the fill of the game itself. */
class NoiseRowsTest {
	@Test
	void variableLavaUsesTheHighestLevelAcrossColumnsWithoutReadingTheFirstBed() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.CURRENT);
		preset.world().properties.lavaLevel = 200;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 0, 3, 1, 2, null);
		try {
			var fluids = new PresetAquiferFluidPicker(context, Blocks.WATER.defaultBlockState());
			var zero = DensityFunctions.zero();
			var proof = AirProof.of(new NoiseRouter(zero, zero, zero, zero, zero, zero, zero, zero, zero, zero,
				zero, DensityFunctions.constant(-1), zero, zero, zero));
			int rows = NoiseRows.toFill(proof, zero, DensityFunctions.BeardifierMarker.INSTANCE, fluids, 0, 0, -64, 48, 8);
			assertEquals(208, -64 + rows * 8, "first row above the lava and the five blocks of aquifer reach");
		} finally {
			context.close();
		}
	}

	@Test
	void whatAnotherModAddsToTheBeardIsKept(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, NoiseRowsOfModsProbe.class, "reterraforged-common.mixins.json", "reterraforged-other-beard-test.mixins.json");
		var output = Files.readAllLines(folder.resolve("output.txt"));
		output.stream().filter(line -> line.contains("[rows]")).forEach(System.out::println);
		assertEquals(1, output.stream().filter(line -> line.contains("terrain adaptation has been changed: raccoonman.reterraforged.test.othermod.mixin.MixinRoadInTheSky")).count());
	}

	@Test
	void aChunkHasTheSameBlocksWithoutTheAirAboveIt(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, NoiseRowsProbe.class, "reterraforged-common.mixins.json");
		var output = Files.readAllLines(folder.resolve("output.txt"));
		output.stream().filter(line -> line.contains("[rows]")).forEach(System.out::println);
		for (String reason : List.of("unknown fluids ", "hook unavailable in NoiseBasedChunkGenerator.doFill", "hook unavailable in NoiseChunk.fillSlice")) {
			long lines = output.stream().filter(line -> line.contains("the air above the ground included: " + reason)).count();
			assertEquals(NoiseRowsProbe.WORLDS, lines, reason + ": one line a world");
		}
	}
}
