package dev.worldgen.lithostitched.api.event;

import java.util.function.BiConsumer;

import dev.worldgen.lithostitched.api.worldgen.biomeinjector.BiomeInjector;
import dev.worldgen.lithostitched.impl.event.LithostitchedEvent;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;

public interface AddBiomeInjectorsEvent {
	LithostitchedEvent<AddBiomeInjectorsEvent> EVENT = new LithostitchedEvent<>(listeners ->
		(registries, consumer) -> listeners.forEach(listener -> listener.addInjectors(registries, consumer)));

	void addInjectors(RegistryAccess registries, BiConsumer<ResourceLocation, BiomeInjector> consumer);
}
