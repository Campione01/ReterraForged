package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.data.worldgen.preset.PresetDimensionTypes;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.terrablender.TBCompat;
import terrablender.api.RegionType;
import terrablender.util.LevelUtils;
import terrablender.worldgen.IExtendedParameterList;

/** Loaded only with TerraBlender. Deep climate points use its seeded region even above the compatibility layers. */
final class AuditBiomeTable {
	private AuditBiomeTable() {}

	@SuppressWarnings("unchecked")
	static BiomeResolver seeded(RegistryAccess registries, Preset preset, Climate.ParameterList<Holder<Biome>> base, long seed) {
		var table = new Climate.ParameterList<>(base.values());
		var type = registries.registryOrThrow(Registries.DIMENSION_TYPE).getHolderOrThrow(PresetDimensionTypes.OVERWORLD);
		if (LevelUtils.getRegionTypeForDimension(type) != RegionType.OVERWORLD) {
			return (x, y, z, sampler) -> table.findValue(sampler.sample(x, y, z));
		}
		var regions = (IExtendedParameterList<Holder<Biome>>) (Object) table;
		regions.initializeForTerraBlender(TBCompat.hasUndergroundBiomeCompatTarget() ? withPreset(registries, preset) : registries, RegionType.OVERWORLD, seed);
		return (x, y, z, sampler) -> regions.findValuePositional(sampler.sample(x, y, z), x, y, z);
	}

	/** The game's table reads the cave compatibility mode of the created world. The screen's registries predate that world. */
	private static RegistryAccess withPreset(RegistryAccess registries, Preset preset) {
		var settings = new MappedRegistry<>(RTFRegistries.PRESET, Lifecycle.stable());
		settings.register(Preset.KEY, preset, RegistrationInfo.BUILT_IN);
		var all = new ArrayList<Registry<?>>();
		all.add(settings.freeze());
		registries.registries().filter(entry -> !entry.key().equals(RTFRegistries.PRESET)).forEach(entry -> all.add(entry.value()));
		return new RegistryAccess.ImmutableRegistryAccess(all).freeze();
	}
}
