package raccoonman.reterraforged.world.worldgen.structure.locate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationContext;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.test.WovenGame;
import raccoonman.reterraforged.world.worldgen.PresetAquiferFluidPicker;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.structure.StructureProbe;

public class PresetAquiferFluidPickerSearchTest {
	@Test
	void raisedLavaOverDeepSeaNeedsATileOnlyForTheActualCityStart(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, PresetAquiferFluidPickerSearchTest.class, "reterraforged-common.mixins.json");
	}

	public static void main(String[] args) throws Exception {
		try (var world = new StructureLocateWorld(Path.of("world"), false, preset -> {
			preset.world().continent.continentType = ContinentType.SINGLE;
			preset.world().properties.worldHeight = 320;
			preset.world().properties.lavaLevel = 62;
		})) {
			world.bindRandomState();
			var preset = world.context.preset;
			var settings = world.generator.generatorSettings().value();
			assertNull(world.context.fluvialOverlay());
			assertTrue(PresetAquiferFluidPicker.needed(preset));
			assertTrue(PresetAquiferFluidPicker.matches(preset.world().properties, settings.noiseSettings(), settings.seaLevel()));

			var chunk = new ChunkPos(3750, 3844);
			var bed = new Cell();
			world.context.generator.getHeightmap().applyLand(bed, chunk.getMinBlockX(), chunk.getMinBlockZ(), false);
			assertTrue(bed.terrain.isDeepOcean());
			assertTrue(world.context.levels.scale(bed.height) < preset.world().properties.lavaLevel);

			var city = world.structure(BuiltinStructures.ANCIENT_CITY).value();
			var source = world.generator.getBiomeSource();
			var tiles = world.context.cache;
			int before = tiles.changes();
			StructureProbe.enter();
			try {
				var check = new GenerationContext(world.registries, world.generator, source, world.random, world.templates,
					StructureLocateWorld.SEED, chunk, world.level, biome -> true);
				assertTrue(city.findValidGenerationPoint(check).isPresent());
				assertEquals(before, tiles.changes(), "the height probe must not make a terrain tile");
			} finally {
				StructureProbe.exit();
			}

			city.generate(world.registries, world.generator, source, world.random, world.templates,
				StructureLocateWorld.SEED, chunk, 0, world.level, biome -> true);
			assertNotNull(tiles.provideAtChunkIfPresent(chunk.x, chunk.z), "the start needs the finished bed");
		}
	}
}
