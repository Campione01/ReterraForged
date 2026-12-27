package dev.worldgen.lithostitched.api.event;

import dev.worldgen.lithostitched.impl.event.LithostitchedEvent;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.region.Region;
import net.minecraft.core.HolderSet;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;

public interface AddRegionsEvent {
	LithostitchedEvent<AddRegionsEvent> EVENT = new LithostitchedEvent<>(listeners ->
		(registries, consumer) -> listeners.forEach(listener -> listener.addRegions(registries, consumer)));

	void addRegions(RegistryAccess registries, RegionConsumer consumer);

	interface RegionConsumer {
		void accept(ResourceKey<Region> region, ResourceKey<Level> level, HolderSet<Biome> biomes, int weight);
	}
}
