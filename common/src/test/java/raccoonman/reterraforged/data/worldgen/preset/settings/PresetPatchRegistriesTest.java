package raccoonman.reterraforged.data.worldgen.preset.settings;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import com.mojang.serialization.Lifecycle;
import net.minecraft.core.Cloner;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.modifier.BiomeModifiers;

class PresetPatchRegistriesTest {
	@Test
	void onlyRegistriesWithElementCodecsParticipateInThePatch() {
		TestContexts.bootstrapMinecraft();
		var injected = ResourceKey.<String>createRegistryKey(ResourceLocation.withDefaultNamespace("mixed_litter"));
		var thirdParty = ResourceKey.<String>createRegistryKey(ResourceLocation.fromNamespaceAndPath("example", "extra"));
		var biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		var structures = new MappedRegistry<>(Registries.STRUCTURE_SET, Lifecycle.stable());
		var modifiers = new MappedRegistry<>(BiomeModifiers.registryKey(), Lifecycle.stable());
		var stems = new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable());
		var original = new RegistryAccess.ImmutableRegistryAccess(List.of(biomes, structures, modifiers, stems,
			new MappedRegistry<>(injected, Lifecycle.stable()), new MappedRegistry<>(thirdParty, Lifecycle.stable())));
		var source = Preset.patchSource(original, new Cloner.Factory());
		assertSame(biomes, source.registryOrThrow(Registries.BIOME));
		assertSame(structures, source.registryOrThrow(Registries.STRUCTURE_SET));
		assertSame(modifiers, source.registryOrThrow(BiomeModifiers.registryKey()));
		assertSame(stems, source.registryOrThrow(Registries.LEVEL_STEM));
		assertTrue(source.lookup(injected).isEmpty());
		assertTrue(source.lookup(thirdParty).isEmpty());
		assertEquals(4, source.listRegistries().count());
		assertTrue(original.lookup(injected).isPresent());
	}
}
