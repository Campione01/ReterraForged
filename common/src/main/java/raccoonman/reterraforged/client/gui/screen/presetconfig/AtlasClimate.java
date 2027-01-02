package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.mojang.serialization.JsonOps;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Route;

/** One editor revision. The two panes share the means without keeping the catalogue or its tables alive. */
final class AtlasClimate {
	private static final double UNIT = Climate.quantizeCoord(1.0F);
	private static final float DRY = -0.75F;
	private final Map<ResourceKey<Biome>, Point> points = new ConcurrentHashMap<>();

	record Point(float temperature, float humidity) {
	}

	private AtlasClimate() {
	}

	static AtlasClimate empty() {
		return new AtlasClimate();
	}

	static AtlasClimate read(BiomeAuditCatalogue catalogue) {
		var climate = empty();
		for (var entry : catalogue.entries()) {
			double t = 0, h = 0, total = 0;
			for (Route route : entry.routes()) {
				// Inherited rows already intersect the replacement limits. Managed cave lists repeat the same table rows.
				boolean placement = switch (route.code()) {
					case "source", "fallback", "region", "injection", "inherited" -> true;
					default -> false;
				};
				if (!placement || !(route.share() > 0) || !Double.isFinite(route.share())) continue;
				// Share includes the region's relative weight and, for a replacement, the fraction of its parent.
				for (Climate.ParameterPoint range : route.ranges()) {
					if (!bounded(range.temperature()) || !bounded(range.humidity())) continue;
					t += midpoint(range.temperature()) * route.share();
					h += midpoint(range.humidity()) * route.share();
					total += route.share();
				}
			}
			if (total > 0) climate.points.put(entry.id(), new Point((float) (t / total), (float) (h / total)));
		}
		return climate;
	}

	private static boolean bounded(Climate.Parameter axis) {
		return axis.min() != Long.MIN_VALUE && axis.max() != Long.MAX_VALUE && axis.min() <= axis.max();
	}

	private static double midpoint(Climate.Parameter axis) {
		return ((double) axis.min() + axis.max()) / (2.0 * UNIT);
	}

	Point point(ResourceKey<Biome> key, Biome biome) {
		Point known = this.points.get(key);
		if (known != null) return known;
		return this.points.computeIfAbsent(key, missing -> new Point(temperature(biome.getBaseTemperature()), humidity(biome)));
	}

	/** The five vanilla temperatures at whole levels of RealTemperature, mapped to the palette's temperature knots. */
	private static float temperature(float base) {
		if (!Float.isFinite(base)) return 0.05F;
		if (base <= 0) return -0.80F;
		if (base < 0.25F) return -0.80F + 0.50F * base / 0.25F;
		if (base < 0.70F) return -0.30F + 0.35F * (base - 0.25F) / 0.45F;
		if (base < 0.95F) return 0.05F + 0.35F * (base - 0.70F) / 0.25F;
		if (base < 2.0F) return 0.40F + 0.40F * (base - 0.95F) / 1.05F;
		return 0.80F;
	}

	/** The client codec exposes downfall. A mod's effects can require registries to encode, in which case humidity stays neutral. */
	private static float humidity(Biome biome) {
		if (!biome.hasPrecipitation()) return DRY;
		try {
			float rain = Biome.NETWORK_CODEC.encodeStart(JsonOps.INSTANCE, biome).result()
				.map(json -> json.getAsJsonObject().get("downfall")).map(value -> value.getAsFloat()).orElse(0.5F);
			return Float.isFinite(rain) ? Math.clamp((rain - 0.5F) * 1.5F, DRY, 0.75F) : 0;
		} catch (RuntimeException | LinkageError unavailable) {
			return 0;
		}
	}
}
