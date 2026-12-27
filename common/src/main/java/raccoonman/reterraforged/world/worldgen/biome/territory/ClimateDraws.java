package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;

import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeDraw.Member;

/**
 * How the land of one climate is shared out among the biomes of all mods. In the world of its own mod a biome has a part of that land, which
 * says how common it is. All mods together want more than there is, so the most common ones are cut to one height, as low as needed: a common
 * biome gets the same whether its mod is small or large, and a rare one stays as rare as it is.
 *
 * @param leading who can take most of the areas of a territory: whoever is common in its own mod. Null where nobody is there, like the next two
 * @param accents who takes the other areas; mostly those that never lead, to come to their part
 * @param highGround who takes the plateaus and slopes of mountains that no biome is made for
 * @param accentAreas the part of the areas that do not have the leading biome, as large as those that never lead are owed
 */
record ClimateDraws(@Nullable BiomeDraw leading, @Nullable BiomeDraw accents, @Nullable BiomeDraw highGround, double accentAreas) {
	/** The part of the land that the biomes at home in a climate have together, below which those of the climates beside it come in as well. */
	private static final double HARDLY_ANYBODY = 0.25;
	/** Up to this part of the land nobody is cut, however many mods there are. */
	private static final double NEVER_CUT = 0.1;
	/** How common a biome has to be to lead, beside the most common one of its own mod. */
	private static final double LEADS = 0.2;
	private static final double LEAST_ACCENTS = 0.05, MOST_ACCENTS = 0.3;
	/** What those that never lead can have of the accents at most. */
	private static final double MOST_FOR_THE_RARE = 0.75;

	static boolean rare(List<LandBiome> land, Holder<Biome> holder, LandClimate climate) {
		int at = climate.ordinal();
		for (LandBiome biome : land) {
			if (!holder.is(biome.biome())) continue;
			if (!biome.grounds().isEmpty()) {
				return biome.grounds().stream().mapToInt(g -> g.parts().get(at)).max().orElse(0) < NEVER_CUT * LandBiome.MILLIONTHS;
			}
			int largest = 0;
			for (LandBiome other : land) {
				if (biome.modId().equals(other.modId())) largest = Math.max(largest, other.plains().get(at));
			}
			return biome.plains().get(at) < LEADS * largest;
		}
		return false;
	}

	/** @param members the biomes without a ground of their own that may stand in the climate or beside it */
	static ClimateDraws of(LandClimate climate, List<Member> members) {
		int belt = climate.temperatureLevel();
		double[] own = parts(members, climate, LandBiome::plains), high = parts(members, climate, LandBiome::highGround);
		double[] plains = cut(members, own);
		BiomeDraw highGround = sum(high) > 0 ? new BiomeDraw(members, cut(members, high), 0, belt) : sum(own) > 0 ? new BiomeDraw(members, plains, 0, belt) : null;
		if (sum(own) == 0) {
			return new ClimateDraws(null, null, highGround, LEAST_ACCENTS);
		}

		Map<String, Double> commonest = new HashMap<>();
		for (int i = 0; i < own.length; i++) {
			commonest.merge(members.get(i).biome().modId(), own[i], Math::max);
		}
		double[] leading = new double[own.length], rare = new double[own.length];
		for (int i = 0; i < own.length; i++) {
			(own[i] >= LEADS * commonest.get(members.get(i).biome().modId()) ? leading : rare)[i] = plains[i];
		}
		double owed = sum(rare) / sum(plains);
		double areas = Math.clamp(owed, LEAST_ACCENTS, MOST_ACCENTS), forTheRare = Math.min(owed / areas, MOST_FOR_THE_RARE);
		double[] accents = new double[own.length];
		for (int i = 0; i < own.length; i++) {
			accents[i] = rare[i] > 0 ? rare[i] / sum(rare) * forTheRare : leading[i] / sum(leading) * (1 - forTheRare);
		}
		return new ClimateDraws(new BiomeDraw(members, leading, 0, belt), new BiomeDraw(members, accents, 0, belt), highGround, areas);
	}

	/**
	 * The biomes that are made for one kind of ground.
	 *
	 * @param own the part of just this ground that each of them has in its own mod's world
	 * @param wholly whether they have all of it; otherwise what they leave stays with the biomes of any ground
	 */
	static BiomeDraw ofOneGround(LandClimate climate, List<Member> members, double[] own, boolean wholly) {
		double[] parts = cut(members, own);
		// In the snow all of them are cold enough for every place.
		return new BiomeDraw(members, parts, wholly ? 0 : Math.max(1 - sum(parts), 0), climate.belt() == LandClimate.SNOW_OPEN.belt() ? null : climate.temperatureLevel());
	}

	/** In the worlds of their own mods. */
	private static double[] parts(List<Member> members, LandClimate climate, Function<LandBiome, List<Integer>> parts) {
		double[] all = members.stream().mapToDouble(member -> parts.apply(member.biome()).get(climate.ordinal()) / (double) LandBiome.MILLIONTHS).toArray();
		double[] atHome = all.clone();
		for (int i = 0; i < all.length; i++) {
			if (!members.get(i).biome().isAtHomeIn(climate)) {
				atHome[i] = 0;
			}
		}
		return sum(atHome) < HARDLY_ANYBODY ? all : atHome;
	}

	/** Cut to one height, and then as much of each as the share of its mod says. */
	private static double[] cut(List<Member> members, double[] parts) {
		double most = Math.max(ceiling(parts), NEVER_CUT);
		double[] cut = new double[parts.length];
		for (int i = 0; i < parts.length; i++) {
			cut[i] = Math.min(parts[i], most) * members.get(i).sharePercent() / 100;
		}
		return cut;
	}

	/** The height at which the parts have to be cut so that all together are not more than the land; infinite where they fit. */
	private static double ceiling(double[] parts) {
		if (sum(parts) <= 1) {
			return Double.POSITIVE_INFINITY;
		}
		double[] rising = Arrays.stream(parts).filter(part -> part > 0).sorted().toArray();
		double left = 1;
		for (int i = 0; i < rising.length; i++) {
			int higher = rising.length - i;
			if (rising[i] * higher >= left) {
				return left / higher;
			}
			left -= rising[i];
		}
		// They are more than the land by a rounding error only.
		return Double.POSITIVE_INFINITY;
	}

	/** One after the other, so that it is the same to the bit everywhere. */
	static double sum(double[] parts) {
		double sum = 0;
		for (double part : parts) {
			sum += part;
		}
		return sum;
	}
}
