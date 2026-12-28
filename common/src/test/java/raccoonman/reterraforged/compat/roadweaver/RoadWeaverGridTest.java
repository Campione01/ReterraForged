package raccoonman.reterraforged.compat.roadweaver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

/** A prepared Quick X 42 editor run. Read only, including all points outside the four central tiles. */
class RoadWeaverGridTest {
	@Test
	@EnabledIfEnvironmentVariable(named = "RTF_ROAD_PREVIEW", matches = ".+")
	void waterAndDryReliefAcrossThreeRoadTiles() throws Exception {
		TestContexts.bootstrapMinecraft();
		Path run = Path.of(System.getenv("RTF_ROAD_PREVIEW"));
		var meta = JsonParser.parseString(Files.readString(run.resolve("meta.json"))).getAsJsonObject();
		var file = Path.of(meta.get("preset").getAsString());
		var preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(Files.readString(file))).getOrThrow().forNewWorld();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().fastMode = true;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		preset.fluvialErosion().maximumComputedIslands = 1;
		String manifest = meta.get("manifest").getAsString();
		var key = new ArtifactKey(ArtifactKind.MANIFEST, WorldFluvialManifest.V3.SEMANTIC_VERSION,
			ArtifactFingerprint.parse(manifest.substring(0, manifest.indexOf('.'))));
		// The editor prepared its island before the new-world rules were applied to the preset.
		var editor = new FluvialRepository.Identity(42, ArtifactFingerprint.parse(meta.get("input").getAsString()),
			ArtifactFingerprint.parse(meta.get("settings").getAsString()), meta.get("unitsPerNormalized").getAsInt(),
			meta.get("seaLevel").getAsDouble());
		try (var opened = FluvialRepository.open(run.resolve("product"), key, editor, 96)) {
			var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 3, 4, false, opened.overlay());
			try {
				context.generator.setExecutor(Runnable::run);
				compare(context, 5360, 11248, 4, 161);
				compare(context, 17392, 240, 2, 22);
				compare(context, 29680, 29424, 3, 759);
			} finally {
				context.close();
			}
		}
	}

	private static void compare(GeneratorContext context, int x, int z, int limit, int expectedWet) {
		var grid = RoadWeaverTerrain.sample(context, null, x, z, 36, 36, 8);
		var levels = context.levels;
		var cell = new Cell();
		int wet = 0;
		for (int i = 0; i < 36 * 36; i++) {
			int bx = x + i % 36 * 8, bz = z + i / 36 * 8;
			context.cache.provide(bx >> 7, bz >> 7).read(bx, bz, cell);
			int floor = WaterSurfaceResolver.floorY(cell, levels);
			int top = WaterSurfaceResolver.surfaceY(cell, levels);
			byte kind = RoadWeaverTerrain.DRY;
			if (top > floor) {
				kind = cell.fluvialLandform == FluvialLandform.LAKE ? RoadWeaverTerrain.LAKE : RoadWeaverTerrain.RIVER;
			} else if (floor < levels.waterY) {
				top = levels.waterY;
				kind = RoadWeaverTerrain.SEA;
			}
			String at = bx + ", " + bz;
			assertEquals(kind, grid.kind()[i], at);
			assertEquals(top, grid.waterY()[i], at);
			if (kind == RoadWeaverTerrain.DRY) {
				assertTrue(Math.abs(floor - grid.floorY()[i]) <= limit, at + " expected " + floor + " got " + grid.floorY()[i]);
			} else {
				assertEquals(floor, grid.floorY()[i], at);
				wet++;
			}
		}
		assertEquals(expectedWet, wet);
	}
}
