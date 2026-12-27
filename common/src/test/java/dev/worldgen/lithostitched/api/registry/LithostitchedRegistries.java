package dev.worldgen.lithostitched.api.registry;

import dev.worldgen.lithostitched.api.worldgen.biomeinjector.BiomeInjector;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.region.Region;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;

/** Stands in for the class of Lithostitched, with the members that RTF reads. The same holds for its neighbours. */
public interface LithostitchedRegistries {
	ResourceKey<Registry<BiomeInjector>> BIOME_INJECTOR = ResourceKey.createRegistryKey(ResourceLocation.parse("lithostitched:biome_injector"));
	ResourceKey<Registry<Region>> REGION = ResourceKey.createRegistryKey(ResourceLocation.parse("lithostitched:region"));
}
