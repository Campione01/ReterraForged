package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.Map;
import java.util.stream.DoubleStream;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;

/**
 * Where a biome belongs between snow and desert, on the scale of the temperature levels from 0 to 4. Three voices say it: the base
 * temperature that the game snows and melts by, the tags, and the levels its mod registered it for. The middle one counts, so that a
 * single odd number does not carry a biome into the wrong climate.
 */
final class RealTemperature {
	/** The few biomes for which the voices miss what the biome shows. */
	private static final Map<ResourceLocation, Named> NAMED = NamedBiomes.read("real-temperatures.json",
		entry -> new Named(entry.has("level") ? entry.get("level").getAsDouble() : null, entry.has("open") && entry.get("open").getAsBoolean()));
	/** The game's own limit between snow and rain at sea level. */
	private static final float SNOW_BELOW = 0.15F;
	private static final double[] BASE_TEMPERATURES = {-0.5, 0.0, 0.15, 0.25, 0.5, 0.7, 0.85, 0.95, 1.2, 2.0};
	private static final double[] LEVEL_OF_BASE = {0.0, 0.0, 0.4, 1.0, 1.5, 2.0, 2.2, 3.0, 3.2, 4.0};
	private static final Map<TagKey<Biome>, Double> LEVEL_OF_TAG = Map.of(
		tag("c", "is_snowy"), 0.0,
		tag("c", "is_icy"), 0.0,
		tag("c", "is_cold"), 1.0,
		tag("minecraft", "is_taiga"), 1.0,
		tag("c", "is_temperate"), 2.0,
		tag("minecraft", "is_jungle"), 3.0,
		tag("c", "is_hot"), 3.5,
		tag("minecraft", "is_savanna"), 3.5,
		tag("c", "is_desert"), 4.0,
		tag("minecraft", "is_badlands"), 4.0);

	private RealTemperature() {
	}

	/**
	 * @param level null where the voices are right
	 * @param open whether it is open land although its mod gives it the rain of forests
	 */
	private record Named(@Nullable Double level, boolean open) {
	}

	/** Whether a biome is open land whatever rain its mod gives it. */
	static boolean isOpen(ResourceKey<Biome> key) {
		Named named = NAMED.get(key.location());
		return named != null && named.open;
	}

	/** @param registered the mean of the temperature levels that the biome's own mod registered it for */
	static double level(Holder<Biome> biome, ResourceKey<Biome> key, double registered) {
		Named named = NAMED.get(key.location());
		if (named != null && named.level != null) {
			return named.level;
		}
		float base = biome.value().getBaseTemperature();
		if (biome.value().hasPrecipitation() && base < SNOW_BELOW) {
			return 0.0;
		}
		double byBase = levelOfBase(base);
		double[] tagged = LEVEL_OF_TAG.entrySet().stream().filter(entry -> biome.is(entry.getKey())).mapToDouble(Map.Entry::getValue).toArray();
		if (tagged.length == 0) {
			return (byBase + registered) / 2.0;
		}
		// The levels of the tags are halves and wholes, whose sum is the same in any order.
		double byTags = DoubleStream.of(tagged).sum() / tagged.length;
		return Math.max(Math.min(byBase, registered), Math.min(Math.max(byBase, registered), byTags));
	}

	private static double levelOfBase(double base) {
		int last = BASE_TEMPERATURES.length - 1;
		if (base <= BASE_TEMPERATURES[0]) {
			return LEVEL_OF_BASE[0];
		}
		for (int i = 1; i <= last; i++) {
			if (base < BASE_TEMPERATURES[i]) {
				double part = (base - BASE_TEMPERATURES[i - 1]) / (BASE_TEMPERATURES[i] - BASE_TEMPERATURES[i - 1]);
				return LEVEL_OF_BASE[i - 1] + part * (LEVEL_OF_BASE[i] - LEVEL_OF_BASE[i - 1]);
			}
		}
		return LEVEL_OF_BASE[last];
	}

	private static TagKey<Biome> tag(String namespace, String path) {
		return TagKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath(namespace, path));
	}
}
