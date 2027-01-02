package raccoonman.reterraforged.world.worldgen;

import com.mojang.serialization.Lifecycle;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import raccoonman.reterraforged.data.worldgen.preset.PresetNoiseData;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/** Real generator contexts on the default preset for offline tests. */
public final class TestContexts {
	/** Bind a historical fixture to the terrain that was used to seal it. */
	public static Preset legacyTerrain(Preset preset, int shoreDepth) {
		var world = preset.world().properties;
		world.seabedMode = SeabedMode.LEGACY_ZERO;
		world.shoreProfile = shoreDepth > 0 ? ShoreProfileMode.LEGACY_DEPTH : ShoreProfileMode.OFF;
		world.shoreDepth = shoreDepth;
		return preset;
	}

	public static final int TILE_SIZE = 3;
	public static final int BATCH_COUNT = 2;

	private TestContexts() {}

	public static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	public static Preset preset() {
		var preset = Presets.makeRTFDefault();
		// Existing synthetic solver and stored-world fixtures pin legacy runoff.
		preset.fluvialErosion().runoffProfile = FluvialRunoffProfile.LEGACY;
		return preset;
	}

	/** This preset in a world of these rules, also of rules above WorldRules.CURRENT that no world has yet. Shares its groups of settings with the preset. */
	public static Preset withRules(Preset preset, int rulesVersion) {
		return new Preset(preset.world(), preset.surface(), preset.caves(), preset.climate(), preset.terrain(), preset.island(), preset.fakeWaterBiomes(), preset.rivers(),
			preset.filters(), preset.structures(), preset.miscellaneous(), preset.fluvialErosion(), preset.overworldTerrainOverrides(), rulesVersion, preset.biomes(), preset.glaciers());
	}

	public static GeneratorContext cached(int seed) {
		Preset preset = preset();
		return GeneratorContext.makeCached(preset, noise(preset), seed, TILE_SIZE, BATCH_COUNT, true);
	}

	public static HolderGetter<Noise> noise(Preset preset) {
		var registry = new MappedRegistry<>(RTFRegistries.NOISE, Lifecycle.stable());
		var lookup = registry.createRegistrationLookup();
		PresetNoiseData.bootstrap(preset, new BootstrapContext<Noise>() {
			@Override
			public Holder.Reference<Noise> register(ResourceKey<Noise> key, Noise noise, Lifecycle lifecycle) {
				return registry.register(key, noise, RegistrationInfo.BUILT_IN);
			}

			@Override
			@SuppressWarnings("unchecked")
			public <T> HolderGetter<T> lookup(ResourceKey<? extends Registry<? extends T>> key) {
				if (!RTFRegistries.NOISE.equals(key)) {
					throw new IllegalArgumentException("Unexpected noise dependency " + key);
				}
				return (HolderGetter<T>) lookup;
			}
		});
		registry.freeze();
		return registry.asLookup();
	}
}
