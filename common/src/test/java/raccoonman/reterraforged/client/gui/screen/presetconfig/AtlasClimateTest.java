package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MobSpawnSettings;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Entry;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Kind;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Route;

class AtlasClimateTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void leavingAnUnfinishedAtlasCancelsItsWorkBeforeThePaletteReadsAnyRegistry() {
		assertTrue(RenderMode.TEMPERATURE.needsFrame(RenderMode.ATLAS, true));
		assertFalse(RenderMode.TEMPERATURE.needsFrame(RenderMode.ATLAS, false));
		assertFalse(RenderMode.TEMPERATURE.needsFrame(RenderMode.HYPSOMETRIC, true));
		var loader = new BiomeOverviewLoader(registries -> null, Runnable::run, Runnable::run);
		var revision = TestContexts.preset();
		// The empty registry cannot build a palette. Preparing a request must not try.
		var pending = loader.atlas(RegistryAccess.EMPTY, revision).join();
		assertSame(pending, loader.atlas(RegistryAccess.EMPTY, revision).join());
	}

	@Test
	void sharesCountOnceForEachPlacementIncludingTheInheritedIntersections() {
		var key = ResourceKey.create(Registries.BIOME, ResourceLocation.parse("pack:moor"));
		var any = Climate.Parameter.span(-1, 1);
		var cold = Climate.parameters(Climate.Parameter.span(-0.75F, -0.25F), Climate.Parameter.point(0.5F), any, any, any, any, 0);
		var warm = Climate.parameters(Climate.Parameter.point(0.5F), Climate.Parameter.span(-0.5F, 0), any, any, any, any, 0);
		var limits = Climate.parameters(any, any, any, any, any, any, 0);
		var region = ResourceLocation.parse("pack:hills");
		var entry = new Entry(key, "pack", "Pack", Kind.CANDIDATE, "cave", true, List.of(), List.of(), List.of(
			new Route("region", "pack", "terrablender", region, 1, 0.25, null, List.of(cold)),
			new Route("replacement", "pack", "biolith", null, 0, 1, Biomes.PLAINS, List.of(limits)),
			new Route("inherited", "pack", "biolith", region, 3, 0.75, Biomes.PLAINS, List.of(warm)),
			new Route("cave", "pack", "reterraforged", null, 0, 1, null, List.of(cold, warm))));
		var atlas = AtlasClimate.read(new BiomeAuditCatalogue(List.of(entry)));
		assertEquals(new AtlasClimate.Point(0.25F, -0.0625F), atlas.point(key, biome(2, false, 0)));
	}

	@Test
	void missingPlacementUsesTheClientRainfallAndOnlyCachesWithinOneRevision() {
		var key = ResourceKey.create(Registries.BIOME, ResourceLocation.parse("pack:forest"));
		var first = AtlasClimate.empty();
		var wet = first.point(key, biome(0.70F, true, 0.75F));
		assertEquals(new AtlasClimate.Point(0.05F, 0.375F), wet);
		var dry = biome(2, false, 1);
		assertSame(wet, first.point(key, dry));
		assertEquals(new AtlasClimate.Point(0.80F, -0.75F), AtlasClimate.empty().point(key, dry));
		assertEquals(new AtlasClimate.Point(-0.80F, -0.375F), AtlasClimate.empty().point(key, biome(-0.5F, true, 0.25F)));
	}

	private static Biome biome(float temperature, boolean rain, float downfall) {
		var effects = new BiomeSpecialEffects.Builder().fogColor(0).waterColor(0).waterFogColor(0).skyColor(0).build();
		return new Biome.BiomeBuilder().hasPrecipitation(rain).temperature(temperature).downfall(downfall).specialEffects(effects)
			.mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build();
	}
}
