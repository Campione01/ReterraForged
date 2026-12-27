package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.ArrayList;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import com.mojang.datafixers.util.Pair;

import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;

/**
 * Where one source puts its biomes.
 *
 * @param modId the mod whose table it is; null where each biome speaks for the mod of its own namespace
 * @param share the part of its mod's own world that has this table, from 0 to 1: less than 1 where the mod has several and a place gets one of them
 */
record BiomeTable(@Nullable String modId, double share, List<Row> rows) {
	static final Climate.Parameter ANY = new Climate.Parameter(Long.MIN_VALUE, Long.MAX_VALUE);
	static final Climate.ParameterPoint ANY_CLIMATE = new Climate.ParameterPoint(ANY, ANY, ANY, ANY, ANY, ANY, 0L);

	/** The rows of a table of the game; a biome without a name has none. */
	static List<Row> rows(Climate.ParameterList<Holder<Biome>> points) {
		List<Row> rows = new ArrayList<>(points.values().size());
		for (Pair<Climate.ParameterPoint, Holder<Biome>> point : points.values()) {
			point.getSecond().unwrapKey().ifPresent(biome -> rows.add(new Row(point.getFirst(), biome)));
		}
		return rows;
	}

	/** @param range in the whole numbers of {@link Climate#quantizeCoord}: 10,000 is 1 */
	record Row(Climate.ParameterPoint range, ResourceKey<Biome> biome) {
		/** The part of this row that lies within limits, or null without one. */
		@Nullable
		Row within(Climate.ParameterPoint limits) {
			Climate.Parameter temperature = within(this.range.temperature(), limits.temperature());
			Climate.Parameter humidity = within(this.range.humidity(), limits.humidity());
			Climate.Parameter continentalness = within(this.range.continentalness(), limits.continentalness());
			Climate.Parameter erosion = within(this.range.erosion(), limits.erosion());
			Climate.Parameter depth = within(this.range.depth(), limits.depth());
			Climate.Parameter weirdness = within(this.range.weirdness(), limits.weirdness());
			if (temperature == null || humidity == null || continentalness == null || erosion == null || depth == null || weirdness == null) {
				return null;
			}
			return new Row(new Climate.ParameterPoint(temperature, humidity, continentalness, erosion, depth, weirdness, this.range.offset()), this.biome);
		}

		@Nullable
		private static Climate.Parameter within(Climate.Parameter range, Climate.Parameter limits) {
			long min = Math.max(range.min(), limits.min());
			long max = Math.min(range.max(), limits.max());
			// A range of one value stays one; a longer one that only touches the limit is gone.
			return min < max || min == max && range.min() == range.max() ? new Climate.Parameter(min, max) : null;
		}
	}
}
