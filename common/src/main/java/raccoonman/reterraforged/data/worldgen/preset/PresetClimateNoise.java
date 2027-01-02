package raccoonman.reterraforged.data.worldgen.preset;

import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.resources.ResourceKey;
import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseGraph;

public class PresetClimateNoise {
	public static final ResourceKey<Noise> BIOME_EDGE_SHAPE = createKey("biome_edge_shape");
	
	public static void bootstrap(Preset preset, BootstrapContext<Noise> ctx) {
		ctx.register(BIOME_EDGE_SHAPE, edge(preset.climate().biomeEdgeShape, preset.rulesVersion()));
	}

	static Noise edge(ClimateSettings.BiomeNoise shape, int rules) {
		// These two constructors allocate the spectrum before the runtime graph can be bound.
		if (rules >= NoiseGraph.WIDE_LATTICES && (shape.octaves < 1 || shape.octaves > 30)
				&& (shape.type == ClimateSettings.BiomeNoise.EdgeType.PERLIN_RIDGE
					|| shape.type == ClimateSettings.BiomeNoise.EdgeType.BILLOW)) {
			shape = shape.copy();
			shape.octaves = Math.clamp(shape.octaves, 1, 30);
		}
		return shape.build(0);
	}

	private static ResourceKey<Noise> createKey(String name) {
		return PresetNoiseData.createKey("climate/" + name);
	}
}
