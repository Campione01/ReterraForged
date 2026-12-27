package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.biome.BiomeParameter;
import raccoonman.reterraforged.world.worldgen.biome.Continentalness;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Humidity;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;

/** Finds the land biomes among everything on offer, and for each of them where it belongs. Climate values are those of {@link BiomeTable.Row}. */
final class BiomeHomes {
	private static final long[] TEMPERATURES = edges(Temperature.values());
	private static final long[] HUMIDITIES = edges(Humidity.values());
	private static final int LEVELS = Temperature.values().length;
	private static final LandClimate[] CLIMATES = LandClimate.values();
	/** By {@link LandClimate}: the first humidity level of its rain, and the one after the last. */
	private static final int[][] RAIN = Arrays.stream(CLIMATES).map(climate -> IntStream.range(0, Humidity.values().length)
		.filter(level -> LandClimate.of(climate.temperatureLevel(), level) == climate).toArray()).map(levels -> new int[] {levels[0], levels[levels.length - 1] + 1}).toArray(int[][]::new);
	/** Beyond this lies the sea. */
	private static final long COAST = Climate.quantizeCoord(Continentalness.COAST.min());
	/** Up to this reaches the coast; a biome that never stands further inland is one of the coast. */
	static final long LAND = Climate.quantizeCoord(Continentalness.COAST.max());
	/** Slopes and peaks have at most the first erosion, plains and hills lie between the two, windswept and wet ground beyond. */
	static final long MOUNTAINS = Climate.quantizeCoord(Erosion.LEVEL_2.max());
	private static final long PLAINS = Climate.quantizeCoord(Erosion.LEVEL_4.max());
	/** The share of a biome's own range on plains and hills below which it is made for other ground. */
	private static final double HARDLY_ANY = 0.01;
	/**
	 * How many temperature levels a biome may stand from its real one, the first with room for rounding. The ground of some allows more: on
	 * mountains height brings the cold.
	 */
	private static final double NEAR = 0.6 + 1.0E-6, NEAR_ON_ITS_GROUND = 1.0, WARMER_BELOW_MOUNTAINS = 2.0;
	/** The same for a climate that hardly anybody is at home in: there the biomes beside it come in, see {@link ClimateDraws}. */
	private static final double NEAR_AS_A_GUEST = 1.0;
	/** The narrowest range that counts as one for the levels its mod had in mind, so that a single value still has a weight. */
	private static final double MIN_WIDTH = 100.0, QUANTIZED_ONE = 10000.0;
	/** Standard deviations of the game's climate noises, quantized. Their values crowd around 0, so equally long ranges are not equally common. */
	private static final double TEMPERATURE_DEVIATION = 3685, HUMIDITY_DEVIATION = 2408, CONTINENTALNESS_DEVIATION = 3606, EROSION_DEVIATION = 3084,
		WEIRDNESS_DEVIATION = 3477;
	/** With this factor a logistic curve stands for the normal one. */
	private static final double LOGISTIC = 1.702;
	/** The game's tables end here. Whoever is nearest to the end also gets what lies beyond it. */
	private static final long END = 10000;

	/** From this depth on a place lies under the surface: half way to where the game's caves begin. */
	static final long BELOW_SURFACE = Climate.quantizeCoord(0.1F);

	private static final Set<TagKey<Biome>> UNDERGROUND = Set.of(common("is_cave"), common("is_underground"), common("caves"));
	private static final Set<TagKey<Biome>> WATER_AND_COAST = Set.of(
		BiomeTags.IS_OCEAN, BiomeTags.IS_DEEP_OCEAN, BiomeTags.IS_RIVER, BiomeTags.IS_BEACH,
		common("is_ocean"), common("is_shallow_ocean"), common("is_river"), common("is_beach"), common("is_stony_shores"));
	private static final Comparator<ResourceKey<Biome>> BY_NAME = Comparator.comparing(key -> key.location().toString());
	private static final Comparator<Climate.Parameter> BY_LIMITS = Comparator.comparingLong(Climate.Parameter::min).thenComparingLong(Climate.Parameter::max);
	/** Sums over the rows come out the same however the mods have ordered them. */
	private static final Comparator<Climate.ParameterPoint> BY_RANGE = Comparator.comparing(Climate.ParameterPoint::temperature, BY_LIMITS)
		.thenComparing(Climate.ParameterPoint::humidity, BY_LIMITS).thenComparing(Climate.ParameterPoint::continentalness, BY_LIMITS)
		.thenComparing(Climate.ParameterPoint::erosion, BY_LIMITS).thenComparing(Climate.ParameterPoint::weirdness, BY_LIMITS)
		.thenComparing(Climate.ParameterPoint::depth, BY_LIMITS).thenComparingLong(Climate.ParameterPoint::offset);
	/** Of two rows that are equally near to a place the first one counts, and some mods hand theirs over in another order at every start. */
	private static final Comparator<BiomeTable.Row> BY_ROW = Comparator.comparing(BiomeTable.Row::range, BY_RANGE).thenComparing(BiomeTable.Row::biome, BY_NAME);

	/**
	 * Where one table has a biome.
	 *
	 * @param share that of the {@link BiomeTable}
	 */
	private record Placed(double share, List<Climate.ParameterPoint> ranges) {
	}

	private BiomeHomes() {
	}

	static LandBiomes find(Registry<Biome> registry, BiomeOffers offers) {
		List<BiomeTable> tables = offers.tables();
		Map<ResourceKey<Biome>, String> owners = owners(tables);
		Map<ResourceKey<Biome>, List<Climate.ParameterPoint>> everywhere = new HashMap<>();
		Map<ResourceKey<Biome>, List<Placed>> byOwner = new HashMap<>();
		Set<ResourceKey<Biome>> surface = new TreeSet<>(BY_NAME);
		for (BiomeTable table : tables) {
			Map<ResourceKey<Biome>, List<Climate.ParameterPoint>> own = new HashMap<>();
			for (BiomeTable.Row row : table.rows()) {
				Climate.ParameterPoint range = row.range();
				if (!isOnSurface(range)) {
					continue;
				}
				surface.add(row.biome());
				if (range.continentalness().max() <= COAST) {
					continue;
				}
				everywhere.computeIfAbsent(row.biome(), key -> new ArrayList<>()).add(range);
				if (table.modId() == null || table.modId().equals(owners.get(row.biome()))) {
					own.computeIfAbsent(row.biome(), key -> new ArrayList<>()).add(range);
				}
			}
			own.forEach((key, ranges) -> byOwner.computeIfAbsent(key, missing -> new ArrayList<>()).add(new Placed(table.share(), ranges)));
		}
		Map<ResourceKey<Biome>, LandBiome> found = new TreeMap<>(BY_NAME);
		var known = new KnownParts();
		everywhere.forEach((key, ranges) -> {
			if (offers.isRemoved(key) || !isLand(registry, key, ranges)) {
				return;
			}
			List<Placed> placed = byOwner.getOrDefault(key, List.of(new Placed(1, ranges)));
			placed.forEach(table -> table.ranges.sort(BY_RANGE));
			found.put(key, home(registry.getHolderOrThrow(key), key, owners.get(key), placed, known));
		});
		List<LandBiomes.Cave> caves = caves(registry, offers, tables, surface);
		surface.removeIf(key -> found.containsKey(key) || registry.getHolder(key).filter(biome -> UNDERGROUND.stream().noneMatch(biome::is)).isEmpty());
		List<LandBiomes.Kept> kept = offers.kept().stream().filter(placement -> registry.containsKey(placement.biome()) && (placement.target() == null || registry.containsKey(placement.target()))).distinct()
			.sorted(Comparator.comparing(LandBiomes.Kept::biome, BY_NAME).thenComparing(LandBiomes.Kept::target, Comparator.nullsFirst(BY_NAME))
				.thenComparing(LandBiomes.Kept::range, BY_RANGE)).toList();
		return new LandBiomes(List.copyOf(found.values()), VolcanicBiomes.find(registry), game(registry, offers), List.copyOf(surface), kept, caves);
	}

	/**
	 * Whatever the tables put into caves, by a tag of the biome or by the depth of its row.
	 *
	 * @param surface all biomes with a place on the surface. The game has them at the bottom of the world as well, where they are no caves
	 */
	private static List<LandBiomes.Cave> caves(Registry<Biome> registry, BiomeOffers offers, List<BiomeTable> tables, Set<ResourceKey<Biome>> surface) {
		Set<ResourceKey<Biome>> tagged = registry.holders().filter(biome -> UNDERGROUND.stream().anyMatch(biome::is)).map(Holder.Reference::key).collect(Collectors.toSet());
		Map<ResourceKey<Biome>, Set<Climate.ParameterPoint>> caves = new TreeMap<>(BY_NAME);
		for (BiomeTable table : tables) {
			for (BiomeTable.Row row : table.rows()) {
				if (tagged.contains(row.biome()) || row.range().depth().min() > 0 && !surface.contains(row.biome())) {
					caves.computeIfAbsent(row.biome(), key -> new TreeSet<>(BY_RANGE)).add(row.range());
				}
			}
		}
		return caves.entrySet().stream().filter(cave -> registry.containsKey(cave.getKey()) && !offers.isRemoved(cave.getKey()))
			.map(cave -> new LandBiomes.Cave(cave.getKey(), List.copyOf(cave.getValue()))).toList();
	}

	private static List<LandBiomes.GameRow> game(Registry<Biome> registry, BiomeOffers offers) {
		Map<ResourceKey<Biome>, List<Climate.ParameterPoint>> ranges = new HashMap<>();
		List<BiomeTable.Row> surface = offers.game().stream().filter(row -> isOnSurface(row.range())).sorted(BY_ROW).toList();
		surface.forEach(row -> ranges.computeIfAbsent(row.biome(), key -> new ArrayList<>()).add(row.range()));
		Map<ResourceKey<Biome>, Boolean> land = new HashMap<>();
		ranges.forEach((key, all) -> land.put(key, isLand(registry, key, all)));
		return surface.stream().map(row -> new LandBiomes.GameRow(row.range(), offers.isRemoved(row.biome()) ? null : row.biome(), land.get(row.biome()))).toList();
	}

	private static boolean isOnSurface(Climate.ParameterPoint range) {
		return range.depth().min() <= 0 && range.depth().max() >= 0;
	}

	/** @param ranges where the biome stands on the surface */
	private static boolean isLand(Registry<Biome> registry, ResourceKey<Biome> key, List<Climate.ParameterPoint> ranges) {
		var biome = registry.getHolder(key);
		return biome.isPresent() && WATER_AND_COAST.stream().noneMatch(biome.get()::is) && UNDERGROUND.stream().noneMatch(biome.get()::is)
			&& ranges.stream().anyMatch(range -> range.continentalness().max() > LAND);
	}

	/** The mod of a biome's own namespace, if that mod has it in a table, else the first that has. */
	private static Map<ResourceKey<Biome>, String> owners(List<BiomeTable> tables) {
		Map<ResourceKey<Biome>, String> owners = new HashMap<>();
		for (BiomeTable table : tables) {
			for (BiomeTable.Row row : table.rows()) {
				String named = row.biome().location().getNamespace();
				if (table.modId() == null || table.modId().equals(named)) {
					owners.put(row.biome(), named);
				} else {
					owners.putIfAbsent(row.biome(), table.modId());
				}
			}
		}
		return owners;
	}

	private static LandBiome home(Holder<Biome> biome, ResourceKey<Biome> key, String modId, List<Placed> placed, KnownParts known) {
		List<Climate.ParameterPoint> ranges = placed.stream().flatMap(table -> table.ranges.stream()).toList();
		boolean oneGround = !takesPlains(ranges), open = RealTemperature.isOpen(key);
		double real = RealTemperature.level(biome, key, meanTemperatureLevel(ranges));
		List<LandClimate> homes = homes(ranges, real, oneGround, open);
		int[] plains = new int[CLIMATES.length], highGround = new int[CLIMATES.length];
		if (!oneGround) {
			Cover cover = cover(placed, known);
			for (LandClimate climate : CLIMATES) {
				int at = climate.ordinal(), level = climate.temperatureLevel();
				if (homes.contains(climate)) {
					int rain = open && climate != LandClimate.HOT_AND_DRY && !climate.isWooded() ? at + 1 : at;
					double there = cover.plains[level][rain];
					// One that its mod has at other temperatures only is as common as at the one where it is most common.
					plains[at] = Math.max(millionths(there > 0 ? there : Arrays.stream(cover.plains).mapToDouble(byClimate -> byClimate[at]).max().orElseThrow()), 1);
					highGround[at] = millionths(cover.highGround[level][rain]);
				} else if (Math.abs(level - real) <= NEAR_AS_A_GUEST) {
					plains[at] = millionths(cover.plains[level][at]);
					highGround[at] = millionths(cover.highGround[level][at]);
				}
			}
		}
		return new LandBiome(key, modId, millionths(real), homes, Arrays.stream(plains).boxed().toList(), Arrays.stream(highGround).boxed().toList(),
			oneGround ? grounds(placed, homes, known) : List.of());
	}

	private static int millionths(double value) {
		return (int) Math.round(value * LandBiome.MILLIONTHS);
	}

	/** @param open see {@link RealTemperature#isOpen} */
	private static List<LandClimate> homes(List<Climate.ParameterPoint> ranges, double real, boolean oneGround, boolean open) {
		boolean onMountains = oneGround && ranges.stream().anyMatch(range -> range.erosion().max() <= MOUNTAINS);
		int[] seen = seenHumidityLevels(ranges);
		int[] kept = new int[LEVELS];
		int allSeen = 0;
		boolean belongs = false;
		for (int level = 0; level < LEVELS; level++) {
			double warmer = level - real;
			boolean near = Math.abs(warmer) <= NEAR;
			boolean nearOnItsGround = oneGround && Math.abs(warmer) <= NEAR_ON_ITS_GROUND || onMountains && warmer >= 0 && warmer <= WARMER_BELOW_MOUNTAINS;
			allSeen |= seen[level];
			if (near || nearOnItsGround) {
				kept[level] = seen[level];
			}
			belongs |= seen[level] != 0 && (near || onMountains && nearOnItsGround);
		}
		if (!belongs) {
			// Its mod has it only where it does not belong: it moves to its real temperature and keeps its rain.
			Arrays.fill(kept, 0);
			kept[nearestLevel(real, seen)] = allSeen;
		}
		int climates = climates(kept);
		return Arrays.stream(CLIMATES).filter(climate -> open && climate != LandClimate.HOT_AND_DRY
			? !climate.isWooded() && (climates & 0b11 << climate.ordinal()) != 0 : (climates & 1 << climate.ordinal()) != 0).toList();
	}

	/**
	 * How much land a biome has in the game's own climate, by the temperature level and then by the {@link LandClimate} whose rain counts: 1 is all
	 * of just this land.
	 */
	private record Cover(double[][] plains, double[][] highGround) {
	}

	private static Cover cover(List<Placed> placed, KnownParts known) {
		var cover = new Cover(new double[LEVELS][CLIMATES.length], new double[LEVELS][CLIMATES.length]);
		for (Placed table : placed) {
			for (Climate.ParameterPoint range : table.ranges) {
				double inland = table.share * known.inland(range), plains = inland * known.plains(range), highGround = inland * known.highGround(range);
				if (plains == 0 && highGround == 0) {
					continue;
				}
				double[] rain = known.rain(range), warmth = known.warmth(range);
				for (int level = 0; level < LEVELS; level++) {
					for (int climate = 0; warmth[level] > 0 && climate < rain.length; climate++) {
						cover.plains[level][climate] += plains * warmth[level] * rain[climate];
						cover.highGround[level][climate] += highGround * warmth[level] * rain[climate];
					}
				}
			}
		}
		return cover;
	}

	/** Which parts of the axes the ranges take, each worked out once: tens of thousands of rows share a few ranges. */
	private static final class KnownParts {
		private final Map<Climate.Parameter, double[]> warmth = new HashMap<>(), rain = new HashMap<>(), erosion = new HashMap<>();
		private final Map<Climate.Parameter, Double> continentalness = new HashMap<>(), weirdness = new HashMap<>();

		/** By temperature level: the part of its warmth that lies in the range. */
		private double[] warmth(Climate.ParameterPoint range) {
			return this.warmth.computeIfAbsent(range.temperature(), warmth -> IntStream.range(0, LEVELS)
				.mapToDouble(level -> part(warmth, TEMPERATURES[level], TEMPERATURES[level + 1], TEMPERATURE_DEVIATION)).toArray());
		}

		/** By {@link LandClimate}: the part of its rain that lies in the range. */
		private double[] rain(Climate.ParameterPoint range) {
			return this.rain.computeIfAbsent(range.humidity(), rain -> Arrays.stream(RAIN)
				.mapToDouble(levels -> part(rain, HUMIDITIES[levels[0]], HUMIDITIES[levels[1]], HUMIDITY_DEVIATION)).toArray());
		}

		private double plains(Climate.ParameterPoint range) {
			return this.erosion(range)[0];
		}

		private double highGround(Climate.ParameterPoint range) {
			return this.erosion(range)[1];
		}

		private double[] erosion(Climate.ParameterPoint range) {
			return this.erosion.computeIfAbsent(range.erosion(), erosion -> new double[] {part(erosion, MOUNTAINS, PLAINS, EROSION_DEVIATION), part(erosion, -END, MOUNTAINS, EROSION_DEVIATION)});
		}

		private double inland(Climate.ParameterPoint range) {
			return this.continentalness.computeIfAbsent(range.continentalness(), inland -> part(inland, LAND, END, CONTINENTALNESS_DEVIATION))
				* this.weirdness.computeIfAbsent(range.weirdness(), weirdness -> part(weirdness, -END, END, WEIRDNESS_DEVIATION));
		}
	}

	/** Which part of the values that the game's noise has between two limits lies in a range. */
	private static double part(Climate.Parameter range, long low, long high, double deviation) {
		double missing = Math.max(MIN_WIDTH - (range.max() - range.min()), 0) / 2;
		double from = Math.max(range.min() - missing, low), to = Math.min(range.max() + missing, high);
		return from >= to ? 0 : (below(to, deviation) - below(from, deviation)) / (below(high, deviation) - below(low, deviation));
	}

	private static double below(double value, double deviation) {
		if (value <= -END) {
			return 0;
		}
		return value >= END ? 1 : 1 / (1 + StrictMath.exp(-LOGISTIC * value / deviation));
	}

	private static boolean takesPlains(List<Climate.ParameterPoint> ranges) {
		double plains = 0, all = 0;
		for (Climate.ParameterPoint range : ranges) {
			Climate.Parameter erosion = range.erosion();
			double size = (double) Math.max(range.continentalness().max() - Math.max(range.continentalness().min(), LAND), 1)
				* width(range.weirdness()) * Integer.bitCount(levels(range.temperature(), TEMPERATURES));
			all += size * width(erosion);
			long from = Math.max(erosion.min(), MOUNTAINS), to = Math.min(erosion.max(), PLAINS);
			if (from < to || from == to && erosion.min() == erosion.max()) {
				plains += size * Math.max(to - from, 1);
			}
		}
		return plains >= HARDLY_ANY * all;
	}

	private static double width(Climate.Parameter range) {
		return Math.max(range.max() - range.min(), 1);
	}

	private static double meanTemperatureLevel(List<Climate.ParameterPoint> ranges) {
		double sum = 0, weights = 0;
		for (Climate.ParameterPoint range : ranges) {
			double weight = weight(range.continentalness()) * weight(range.erosion()) * weight(range.weirdness()) * weight(range.humidity());
			int levels = levels(range.temperature(), TEMPERATURES);
			for (int level = 0; level < LEVELS; level++) {
				if ((levels & 1 << level) != 0) {
					sum += weight * level;
					weights += weight;
				}
			}
		}
		return sum / weights;
	}

	private static double weight(Climate.Parameter range) {
		return Math.max(range.max() - range.min(), MIN_WIDTH) / QUANTIZED_ONE;
	}

	/** By temperature level: one bit for each humidity level that the ranges reach there. */
	private static int[] seenHumidityLevels(List<Climate.ParameterPoint> ranges) {
		int[] seen = new int[LEVELS];
		for (Climate.ParameterPoint range : ranges) {
			int temperatures = levels(range.temperature(), TEMPERATURES), humidities = levels(range.humidity(), HUMIDITIES);
			for (int level = 0; level < LEVELS; level++) {
				if ((temperatures & 1 << level) != 0) {
					seen[level] |= humidities;
				}
			}
		}
		return seen;
	}

	/** Of two levels as near to the real temperature, the one nearer to where its mod has the biome. */
	private static int nearestLevel(double real, int[] seen) {
		double sum = 0;
		int count = 0;
		for (int level = 0; level < LEVELS; level++) {
			if (seen[level] != 0) {
				sum += level;
				count++;
			}
		}
		double registered = sum / count, best = Double.MAX_VALUE;
		int nearest = 0;
		for (int level = 0; level < LEVELS; level++) {
			double distance = Math.abs(level - real) + 0.01 * Math.abs(level - registered);
			if (distance < best) {
				best = distance;
				nearest = level;
			}
		}
		return nearest;
	}

	/** A climate counts when at least half of the humidity levels the biome has at that temperature lie in it, or most of the climate's own. */
	private static int climates(int[] kept) {
		int climates = 0;
		for (int temperature = 0; temperature < LEVELS; temperature++) {
			int seen = Integer.bitCount(kept[temperature]);
			if (seen == 0) {
				continue;
			}
			int[] own = new int[LandClimate.values().length], possible = new int[LandClimate.values().length];
			for (int humidity = 0; humidity < Humidity.values().length; humidity++) {
				int climate = LandClimate.of(temperature, humidity).ordinal();
				possible[climate]++;
				own[climate] += kept[temperature] >> humidity & 1;
			}
			for (int climate = 0; climate < own.length; climate++) {
				if (own[climate] > 0 && (2 * own[climate] >= seen || 2 * own[climate] > possible[climate])) {
					climates |= 1 << climate;
				}
			}
		}
		return climates;
	}

	private static List<LandBiome.Ground> grounds(List<Placed> placed, List<LandClimate> homes, KnownParts known) {
		record Kind(Climate.Parameter continentalness, Climate.Parameter erosion, Climate.Parameter weirdness) { }
		Map<Kind, double[]> grounds = new TreeMap<>(Comparator.comparing(Kind::continentalness, BY_LIMITS).thenComparing(Kind::erosion, BY_LIMITS)
			.thenComparing(Kind::weirdness, BY_LIMITS));
		for (Placed table : placed) {
			Set<LandClimate> there = table.ranges.stream().flatMap(range -> homes.stream().filter(climate -> there(climate, known.warmth(range), known.rain(range)) > 0))
				.collect(Collectors.toSet());
			for (Climate.ParameterPoint range : table.ranges) {
				double[] rain = known.rain(range), warmth = known.warmth(range);
				double[] parts = grounds.computeIfAbsent(new Kind(widened(range.continentalness()), widened(range.erosion()), widened(range.weirdness())), kind -> new double[CLIMATES.length]);
				for (LandClimate climate : homes) {
					// A table that has it at other temperatures only counts as at the one where it has it most.
					parts[climate.ordinal()] += table.share * (there.contains(climate) ? there(climate, warmth, rain)
						: Arrays.stream(warmth).max().orElseThrow() * rain[climate.ordinal()]);
				}
			}
		}
		return grounds.entrySet().stream().map(ground -> new LandBiome.Ground(ground.getKey().continentalness, ground.getKey().erosion, ground.getKey().weirdness,
			Arrays.stream(ground.getValue()).mapToInt(BiomeHomes::millionths).boxed().toList())).toList();
	}

	private static double there(LandClimate climate, double[] warmth, double[] rain) {
		return warmth[climate.temperatureLevel()] * rain[climate.ordinal()];
	}

	/** A single value gets its neighbours, because {@link LandChoice} judges a place by the middle between two limits, which lies on none of them. */
	private static Climate.Parameter widened(Climate.Parameter range) {
		return range.min() < range.max() ? range : new Climate.Parameter(range.min() - 1, range.max() + 1);
	}

	/** The ordinal of the {@link Temperature} that a value lies in. */
	static int temperatureLevel(long temperature) {
		return level(temperature, TEMPERATURES);
	}

	/** The ordinal of the {@link Humidity} that a value lies in. */
	static int humidityLevel(long humidity) {
		return level(humidity, HUMIDITIES);
	}

	/** What lies beyond the outermost levels counts for them. */
	private static int level(long value, long[] edges) {
		int level = 0;
		while (level < edges.length - 2 && value >= edges[level + 1]) {
			level++;
		}
		return level;
	}

	/** One bit for each level that a range reaches into; a single value lies in one. */
	private static int levels(Climate.Parameter range, long[] edges) {
		int last = edges.length - 2;
		long min = Math.clamp(range.min(), edges[0], edges[last + 1]), max = Math.clamp(range.max(), edges[0], edges[last + 1]);
		if (min == max) {
			return 1 << level(min, edges);
		}
		int levels = 0;
		for (int level = 0; level <= last; level++) {
			if (edges[level] < max && edges[level + 1] > min) {
				levels |= 1 << level;
			}
		}
		return levels;
	}

	/** The lower edge of each level, and the upper one of the last. */
	private static long[] edges(BiomeParameter... levels) {
		long[] edges = new long[levels.length + 1];
		for (int level = 0; level < levels.length; level++) {
			edges[level] = Climate.quantizeCoord(levels[level].min());
		}
		edges[levels.length] = Climate.quantizeCoord(levels[levels.length - 1].max());
		return edges;
	}

	private static TagKey<Biome> common(String path) {
		return TagKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("c", path));
	}
}
