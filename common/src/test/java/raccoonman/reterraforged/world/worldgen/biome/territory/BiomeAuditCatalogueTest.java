package raccoonman.reterraforged.world.worldgen.biome.territory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.compat.hooks.OptionalHooks;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Entry;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Kind;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Route;

class BiomeAuditCatalogueTest {
	@Test
	void onlyAClosedSourceExcludesAndReloadReplacesAllTheEvidence() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.CURRENT);
		var disabled = new BiomeSettings.ModSettings();
		disabled.enabled = false;
		preset.biomes().mods.put("pack", disabled);
		ResourceKey<Biome> heath = ResourceKey.create(Registries.BIOME, ResourceLocation.parse("pack:heath"));
		Set<String> base = Set.of("minecraft", "neoforge", RTFCommon.MOD_ID);
		RegistryAccess first = registries(heath, Biomes.PLAINS);
		var audit = BiomeAuditSources.collect(first, preset, null, base);
		var before = audit.catalogue();
		assertEquals(3, before.entries().size(), "two registered biomes plus the separate dimension holder");
		assertEquals(Kind.OTHER_DIMENSION, entry(before, Biomes.NETHER_WASTES).kind());
		assertEquals(List.of(LevelStem.NETHER.location()), entry(before, Biomes.NETHER_WASTES).dimensions());
		assertEquals(Kind.EXCLUDED, entry(before, heath).kind());
		assertEquals("fixed_other_biome", entry(before, heath).reason());
		assertEquals(Kind.CANDIDATE, entry(before, Biomes.PLAINS).kind());
		var pack = BiomeAuditSources.collect(first, preset, null, Set.of("minecraft", "neoforge", RTFCommon.MOD_ID, "later")).catalogue();
		assertEquals(Kind.UNKNOWN, entry(pack, heath).kind());
		assertEquals(Kind.CANDIDATE, entry(pack, Biomes.PLAINS).kind());
		assertEquals(Kind.OTHER_DIMENSION, entry(pack, Biomes.NETHER_WASTES).kind());
		assertEquals("other_dimension", entry(pack, Biomes.NETHER_WASTES).reason());

		var any = Climate.Parameter.span(-1, 1);
		var point = Climate.parameters(any, any, any, any, Climate.Parameter.point(0), any, 0.25F);
		var row = new BiomeTable.Row(point, heath);
		var offers = new BiomeOffers(List.of(row, new BiomeTable.Row(point, Biomes.PLAINS)));
		var region = new BiomeOffers.Region(OptionalHooks.TERRABLENDER, ResourceLocation.parse("region_mod:hills"), 3);
		assertNull(offers.addAll(part -> part.table("region_mod", region, List.of(row)), OptionalHooks.TERRABLENDER, audit));
		assertNull(offers.addAll(part -> {
			part.points(List.of(row));
			part.keep(heath, Biomes.PLAINS, point);
			part.replace("pack", Map.of(heath, 0.25), Biomes.PLAINS, BiomeTable.ANY_CLIMATE);
		}, OptionalHooks.BIOLITH, audit));
		audit.management(preset, BiomeHomes.find(first.registryOrThrow(Registries.BIOME), offers));
		var reinjected = audit.catalogue();
		Entry found = entry(reinjected, heath);
		assertEquals(Kind.UNKNOWN, found.kind());
		assertEquals("server_rules", found.reason());
		assertEquals(Kind.UNKNOWN, entry(reinjected, Biomes.NETHER_WASTES).kind());
		assertEquals("pack", found.provider());
		assertEquals(List.of("region", "injection", "kept", "land_disabled"), found.routes().stream().map(Route::code).toList());
		assertEquals(3, found.routes().getFirst().weight());
		assertEquals(region.name(), found.routes().getFirst().region());
		assertEquals("region_mod", found.routes().getFirst().provider());
		assertEquals(List.of(point), found.routes().get(1).ranges(), "the injection duplicates the original table row");
		assertEquals(Biomes.PLAINS, found.routes().get(2).parent());
		assertTrue(entry(reinjected, Biomes.PLAINS).routes().stream().anyMatch(route -> route.code().equals("inherited")
			&& heath.equals(route.parent()) && route.share() == 0.25 && route.ranges().equals(List.of(point))));
		assertThrows(UnsupportedOperationException.class, () -> found.routes().clear());

		var reloaded = BiomeAuditSources.collect(registries(heath, heath), preset, null, base).catalogue();
		assertEquals("fixed_source", entry(reloaded, heath).reason());
		assertEquals(Kind.EXCLUDED, entry(reloaded, Biomes.PLAINS).kind());
		assertEquals(Kind.EXCLUDED, entry(before, heath).kind());
		assertEquals(Kind.UNKNOWN, entry(reinjected, heath).kind());
		assertThrows(UnsupportedOperationException.class, () -> before.entries().clear());
	}

	private static Entry entry(BiomeAuditCatalogue catalogue, ResourceKey<Biome> key) {
		return catalogue.entries().stream().filter(entry -> entry.id().equals(key)).findFirst().orElseThrow();
	}

	private static RegistryAccess registries(ResourceKey<Biome> heath, ResourceKey<Biome> fixed) {
		var biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		biomes.register(Biomes.PLAINS, biome(), RegistrationInfo.BUILT_IN);
		biomes.register(heath, biome(), RegistrationInfo.BUILT_IN);
		biomes.freeze();
		biomes.bindTags(Map.of(TagKey.create(Registries.BIOME, ResourceLocation.parse("pack:windy")), List.of(biomes.getHolderOrThrow(heath))));
		var other = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		other.register(Biomes.NETHER_WASTES, biome(), RegistrationInfo.BUILT_IN);
		other.freeze();
		var stems = new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable());
		stems.register(LevelStem.OVERWORLD, stem(biomes.getHolderOrThrow(fixed)), RegistrationInfo.BUILT_IN);
		stems.register(LevelStem.NETHER, stem(other.getHolderOrThrow(Biomes.NETHER_WASTES)), RegistrationInfo.BUILT_IN);
		return new RegistryAccess.ImmutableRegistryAccess(List.of(biomes, stems.freeze())).freeze();
	}

	private static LevelStem stem(Holder<Biome> biome) {
		var type = new DimensionType(OptionalLong.empty(), true, false, false, true, 1, true, false, -64, 384, 384,
			BlockTags.INFINIBURN_OVERWORLD, BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0, new DimensionType.MonsterSettings(false, true, ConstantInt.of(0), 0));
		return new LevelStem(Holder.direct(type), new NoiseBasedChunkGenerator(new FixedBiomeSource(biome), Holder.direct(NoiseGeneratorSettings.dummy())));
	}

	private static Biome biome() {
		var effects = new BiomeSpecialEffects.Builder().fogColor(0).waterColor(0).waterFogColor(0).skyColor(0).build();
		return new Biome.BiomeBuilder().hasPrecipitation(true).temperature(0.6F).downfall(0.5F).specialEffects(effects)
			.mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build();
	}
}
