package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.zip.CRC32;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeClimate;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Humidity;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeDraw.Member;
import raccoonman.reterraforged.world.worldgen.biome.territory.SurfaceBiomes.Snapshot;

/**
 * Which biome stands on which land. A territory draws three biomes for each climate among those of all mods that are at home there, each by how
 * common it is in its own mod, by the share of that mod and by how near its own temperature is to that of the place ({@link ClimateDraws},
 * {@link BiomeDraw}). Most of the areas inside the territory take the first, some the second or the third; a biome that is rare in its mod is
 * never the first. Ground that some biomes are made for goes to these, as far as they have it in their own mods' worlds; mountains go to them
 * wholly, or for a share of the areas that a setting names. A volcano has a number and a climate of its own, whatever territories it lies in:
 * either all of its land is under one volcanic biome, or it has the biomes of the land around it.
 * <p>
 * The answer follows from the list of biomes, the settings and the numbers asked with, in any order and on any thread. What is kept only
 * saves time, and reading it takes no lock.
 */
final class LandChoice {
	/**
	 * Inland ground up to this height above the sea is wet where the climate is wooded, and stands for the ground of the game's swamps. A
	 * chunk has the height after erosion and smoothing, a question about a single place the one before: at this limit they can differ, as they
	 * do at a beach.
	 */
	private static final float WET_BLOCKS = 3;
	static final long WET_EROSION = Climate.quantizeCoord(Erosion.LEVEL_6.mid());
	static final long WET_WEIRDNESS = Climate.quantizeCoord(Weirdness.LOW_SLICE_VARIANT_ASCENDING.mid());
	/** What a biome made for a ground has of it at least, in {@link LandBiome#MILLIONTHS}. */
	private static final int LEAST_OF_ITS_GROUND = 100;
	/** What a random number is drawn for, so that one draw says nothing about another. */
	private static final long FOR_AREA = 5, FOR_FIRST = 19, FOR_MOUNTAINS = 23, FOR_VOLCANOES = 29, FOR_SECOND = 37, FOR_THIRD = 41;
	private static final double LEAST_LUCK = 1.0E-12;
	private static final long SPREAD = 0x9E3779B97F4A7C15L;
	private static final int HUMIDITY_LEVELS = Humidity.values().length;
	/** Slots for what was asked last. A world has some hundred kinds of place, and few territories are generated at a time. */
	private static final int SITE_BITS = 12, DRAWN_BITS = 10;
	/** How far beyond the outermost limit a value stands for all the others there. */
	private static final long BEYOND = 400;

	private final int mountainUsagePerMille;
	private final int volcanoUsagePerMille;
	private final List<Row> game;
	/** By {@link LandClimate}: the draws of its land, the biomes made for one ground only, and the draw of its volcanoes, null without a volcanic biome. */
	private final ClimateDraws[] anyGround;
	private final List<List<Member>> oneGround;
	private final Set<Holder<Biome>> snowy;
	private final BiomeDraw[] volcanic;
	private final BiomeDraw[] flanks;
	@Nullable private final Holder<Biome> glacier;
	/** Rising limits of all ranges. Between two of them every place is of the same kind. */
	private final long[] continentalness;
	private final long[] erosion;
	private final long[] weirdness;

	/** The draws of the ground that biomes are made for, by everything that they follow from. */
	private final Map<List<Long>, BiomeDraw> made = new ConcurrentHashMap<>();
	private final AtomicReferenceArray<Site> sites = new AtomicReferenceArray<>(1 << SITE_BITS);
	private final AtomicReferenceArray<Drawn> drawn = new AtomicReferenceArray<>(1 << DRAWN_BITS);

	/**
	 * @param mountainUsagePerMille the part of the mountains that the biomes made for mountains get, where a climate has some
	 * @param volcanoUsagePerMille the part of the volcanoes that the volcanic biomes get, in the same way
	 * @param biomes knows every biome of the lists
	 */
	LandChoice(LandBiomes land, BiomeSettings settings, int mountainUsagePerMille, int volcanoUsagePerMille, HolderGetter<Biome> biomes) {
		this.mountainUsagePerMille = mountainUsagePerMille;
		this.volcanoUsagePerMille = volcanoUsagePerMille;
		this.game = land.game().stream().map(row -> new Row(row.range(), row.biome() == null ? null : biomes.getOrThrow(row.biome()), row.land())).toList();
		List<Member> ofAnyGround = members(land.biomes().stream().filter(biome -> biome.grounds().isEmpty()).toList(), settings, biomes);
		List<Member> ofOneGround = members(land.biomes().stream().filter(biome -> !biome.grounds().isEmpty()).toList(), settings, biomes);
		this.snowy = ofOneGround.stream().filter(member -> member.biome().level() == 0).map(Member::holder).collect(Collectors.toUnmodifiableSet());
		List<Member> ofVolcanoes = members(land.volcanic(), settings, biomes);
		LandClimate[] climates = LandClimate.values();
		this.anyGround = Arrays.stream(climates).map(climate -> ClimateDraws.of(climate, mayStandIn(climate, ofAnyGround, settings, member -> true))).toArray(ClimateDraws[]::new);
		this.oneGround = Arrays.stream(climates).map(climate -> mayStandIn(climate, ofOneGround, settings, member -> member.biome().isAtHomeIn(climate))).toList();
		this.volcanic = Arrays.stream(climates).map(climate -> {
			List<Member> members = mayStandIn(climate, ofVolcanoes, settings, member -> member.biome().isAtHomeIn(climate));
			return members.isEmpty() ? null : new BiomeDraw(members, members.stream().mapToDouble(Member::sharePercent).toArray(), 0, null);
		}).toArray(BiomeDraw[]::new);
		// The volcanic catalogue names suitable ground. Only the ordinary entry knows the biome's own temperature.
		this.flanks = new BiomeDraw[climates.length];
		for (LandClimate climate : climates) {
			if (this.volcanic[climate.ordinal()] == null) continue;
			List<Member> allowed = mayStandIn(climate, ofVolcanoes, settings, member -> member.biome().isAtHomeIn(climate)
				&& land.biomes().stream().anyMatch(home -> home.biome().equals(member.biome().biome()) && home.isAtHomeIn(climate)));
			if (!allowed.isEmpty()) this.flanks[climate.ordinal()] = new BiomeDraw(allowed, allowed.stream().mapToDouble(Member::sharePercent).toArray(), 0, null);
		}
		this.glacier = iceBiome(this.game);

		TreeSet<Long> continentalness = new TreeSet<>(), erosion = new TreeSet<>(Set.of(BiomeHomes.MOUNTAINS)), weirdness = new TreeSet<>();
		for (Row row : this.game) {
			add(continentalness, row.range.continentalness());
			add(erosion, row.range.erosion());
			add(weirdness, row.range.weirdness());
		}
		for (LandBiome biome : land.biomes()) {
			for (LandBiome.Ground ground : biome.grounds()) {
				add(continentalness, ground.continentalness());
				add(erosion, ground.erosion());
				add(weirdness, ground.weirdness());
				add(weirdness, new Climate.Parameter(-ground.weirdness().max(), -ground.weirdness().min()));
			}
		}
		this.continentalness = limits(continentalness);
		this.erosion = limits(erosion);
		this.weirdness = limits(weirdness);
	}

	@Nullable
	private static Holder<Biome> iceBiome(List<Row> game) {
		Holder<Biome> slopes = null;
		for (Row row : game) {
			if (!row.land || row.biome == null) continue;
			if (row.biome.is(Biomes.FROZEN_PEAKS)) return row.biome;
			if (row.biome.is(Biomes.SNOWY_SLOPES)) slopes = row.biome;
		}
		return slopes;
	}

	private static List<Member> members(List<LandBiome> biomes, BiomeSettings settings, HolderGetter<Biome> holders) {
		return biomes.stream().map(biome -> new Member(biome, biome.level() / (double) LandBiome.MILLIONTHS, number(biome.biome().location().toString()),
			settingsOf(biome, settings).sharePercent, holders.getOrThrow(biome.biome()))).toList();
	}

	/** Those whose mod may have the climate. */
	private static List<Member> mayStandIn(LandClimate climate, List<Member> members, BiomeSettings settings, Predicate<Member> belongs) {
		return members.stream().filter(member -> {
			BiomeSettings.ModSettings mod = settingsOf(member.biome(), settings);
			return mod.enabled && mod.climates.contains(climate.belt()) && belongs.test(member);
		}).toList();
	}

	private static BiomeSettings.ModSettings settingsOf(LandBiome biome, BiomeSettings settings) {
		return settings.mods.getOrDefault(biome.modId(), new BiomeSettings.ModSettings());
	}

	private static void add(TreeSet<Long> limits, Climate.Parameter range) {
		limits.add(range.min());
		limits.add(range.max());
	}

	private static long[] limits(TreeSet<Long> limits) {
		return limits.stream().mapToLong(Long::longValue).toArray();
	}

	private record Row(Climate.ParameterPoint range, @Nullable Holder<Biome> biome, boolean land) {
	}

	/**
	 * A kind of place, by climate and ground.
	 *
	 * @param land false for seas, coasts and rivers, which stay with whoever places them without RTF
	 * @param game what the game's own table has there; null without such a table, or where the dimension cannot have that biome
	 * @param draws those of its climate; null where it is no land
	 * @param mountains whether it is a plateau, a slope or a peak
	 * @param made the biomes that are made for this ground; null without one
	 * @param belowSnow whether the land is too low for a snowy mountain specialist in this belt
	 * @param lower the same draw below the snow line, only where height can matter
	 */
	record Site(long kind, boolean land, @Nullable Holder<Biome> game, @Nullable ClimateDraws draws, boolean mountains,
			@Nullable BiomeDraw made, boolean belowSnow, @Nullable Site lower) {
	}

	/** Who came out of a draw. @param biome null for the others, see {@link BiomeDraw#draw} */
	private record Drawn(BiomeDraw draw, int territory, long purpose, int step, @Nullable Holder<Biome> biome) {
	}

	/**
	 * @param point depth is ignored, the place is on the surface
	 * @param blocksAboveSea the height of the land above the level of the sea
	 * @param formation see {@link Formation}
	 */
	Site site(Climate.TargetPoint point, float blocksAboveSea, float formation) {
		return this.site(point, blocksAboveSea, formation, 0.5F);
	}

	Site site(Climate.TargetPoint point, float blocksAboveSea, float formation, float warmth) {
		int temperature = BiomeHomes.temperatureLevel(point.temperature()), humidity = BiomeHomes.humidityLevel(point.humidity());
		Site site = this.site(temperature, humidity, point.continentalness(), point.erosion(), point.weirdness());
		// Only of land: a wide river can lie as low.
		boolean wet = site.land && wetLowland(point, blocksAboveSea, formation);
		if (wet) return this.site(temperature, humidity, point.continentalness(), WET_EROSION, WET_WEIRDNESS);
		if (formation == Formation.CROWN && site.land && !site.mountains) {
			Site high = this.site(temperature, humidity, point.continentalness(), Climate.quantizeCoord(Erosion.LEVEL_1.mid()), point.weirdness());
			if (high.land) site = high;
		}
		return site.lower != null && blocksAboveSea < SnowCaps.line(temperature, warmth) ? site.lower : site;
	}

	static boolean wetLowland(Climate.TargetPoint point, float blocksAboveSea, float formation) {
		return blocksAboveSea > 0 && blocksAboveSea <= WET_BLOCKS && point.continentalness() > BiomeHomes.LAND
			&& isWet(LandClimate.of(BiomeHomes.temperatureLevel(point.temperature()), BiomeHomes.humidityLevel(point.humidity())), formation);
	}

	/**
	 * Low ground. That of an island lies all around it and drains into the sea: only the warm ones have mangroves there. In the snow the new land
	 * of a delta is as dry as the land beside it.
	 */
	private static boolean isWet(LandClimate climate, float formation) {
		return climate.isWooded() && (formation != Formation.ISLAND || climate.belt() == BiomeClimate.WARM) && (formation != Formation.DELTA || climate.belt() != BiomeClimate.SNOW);
	}

	Site site(int temperature, int humidity, long continent, long worn, long weird) {
		int continentalness = interval(this.continentalness, continent);
		int erosion = interval(this.erosion, worn);
		int weirdness = interval(this.weirdness, weird);
		long kind = (((long) temperature * HUMIDITY_LEVELS + humidity) * (this.continentalness.length + 1) + continentalness)
			* (this.erosion.length + 1) + erosion;
		kind = kind * (this.weirdness.length + 1) + weirdness;
		int slot = (int) (kind * SPREAD >>> Long.SIZE - SITE_BITS);
		Site site = this.sites.getAcquire(slot);
		if (site == null || site.kind != kind) {
			// Asked for the middle of its kind, so that it does not matter which place comes first.
			site = this.evaluate(kind, temperature, humidity, middle(this.continentalness, continentalness), middle(this.erosion, erosion), middle(this.weirdness, weirdness));
			this.sites.setRelease(slot, site);
		}
		return site;
	}

	private Site evaluate(long kind, int temperature, int humidity, long continentalness, long erosion, long weirdness) {
		long warmth = Climate.quantizeCoord(Temperature.values()[temperature].mid()), rain = Climate.quantizeCoord(Humidity.values()[humidity].mid());
		Row game = null;
		long nearest = Long.MAX_VALUE;
		for (Row row : this.game) {
			long distance = square(row.range.temperature().distance(warmth)) + square(row.range.humidity().distance(rain))
				+ square(row.range.continentalness().distance(continentalness)) + square(row.range.erosion().distance(erosion))
				+ square(row.range.weirdness().distance(weirdness)) + square(row.range.offset());
			if (distance < nearest) {
				nearest = distance;
				game = row;
			}
		}
		if (game == null || !game.land) {
			return new Site(kind, false, game == null ? null : game.biome, null, false, null, false, null);
		}
		LandClimate climate = LandClimate.of(temperature, humidity);
		ClimateDraws draws = this.anyGround[climate.ordinal()];
		BiomeDraw made = this.madeFor(climate, continentalness, erosion, weirdness);
		boolean mountains = isOnMountains(erosion);
		// Both elevations share the same cache entry, climate search and draws.
		Site lower = mountains && made != null && temperature > 0
			? new Site(kind, true, game.biome, draws, true, made.onlySnow() ? null : made, true, null) : null;
		return new Site(kind, true, game.biome, draws, mountains, made, false, lower);
	}

	private static boolean isOnMountains(long erosion) {
		return erosion < BiomeHomes.MOUNTAINS;
	}

	/** Both banks use the same territory draw, including across an accent boundary. */
	@Nullable
	Holder<Biome> companion(LandClimate climate, float territory, float warmth, long continent, int hollowBelt) {
		int number = Float.floatToIntBits(territory);
		int step = Math.clamp((int) (warmth * BiomeDraw.STEPS), 0, BiomeDraw.STEPS - 1);
		if (hollowBelt >= 0) {
			BiomeDraw wet = this.site(hollowBelt, HUMIDITY_LEVELS - 1, continent, WET_EROSION, WET_WEIRDNESS).made;
			if (wet != null) {
				Holder<Biome> picked = this.drawn(wet, number, FOR_FIRST, step);
				if (picked != null) return picked;
			}
		}
		BiomeDraw leading = this.anyGround[climate.ordinal()].leading();
		return leading == null ? null : this.drawn(leading, number, FOR_FIRST, step);
	}

	void addValleyParts(LandClimate climate, double land, Map<String, Double> parts) {
		addParts(this.anyGround[climate.ordinal()].leading(), land, parts);
	}

	/** The draw of the biomes that are made for this ground; null without one. */
	@Nullable
	private BiomeDraw madeFor(LandClimate climate, long continentalness, long erosion, long weirdness) {
		List<Member> members = new ArrayList<>();
		List<Double> parts = new ArrayList<>();
		List<Long> key = new ArrayList<>(List.of((long) climate.ordinal(), isOnMountains(erosion) ? 1L : 0L));
		for (Member member : this.oneGround.get(climate.ordinal())) {
			long part = partOfGround(member.biome(), climate, continentalness, erosion, weirdness);
			if (part > 0) {
				members.add(member);
				parts.add(part / (double) LandBiome.MILLIONTHS);
				key.addAll(List.of(member.number(), part));
			}
		}
		return members.isEmpty() ? null : this.made.computeIfAbsent(List.copyOf(key),
			missing -> ClimateDraws.ofOneGround(climate, members, parts.stream().mapToDouble(Double::doubleValue).toArray(), isOnMountains(erosion)));
	}

	/** The part of this ground that a biome has in its own mod's world, in {@link LandBiome#MILLIONTHS}; 0 where it is not made for it. */
	private static long partOfGround(LandBiome biome, LandClimate climate, long continentalness, long erosion, long weirdness) {
		long halves = 0;
		boolean isMadeForIt = false;
		for (LandBiome.Ground ground : biome.grounds()) {
			if (contains(ground.continentalness(), continentalness) && contains(ground.erosion(), erosion)) {
				int signs = (contains(ground.weirdness(), weirdness) ? 1 : 0) + (contains(ground.weirdness(), -weirdness) ? 1 : 0);
				isMadeForIt |= signs > 0;
				halves += (long) signs * ground.parts().get(climate.ordinal());
			}
		}
		return isMadeForIt ? Math.max((halves + 1) / 2, LEAST_OF_ITS_GROUND) : 0;
	}

	private static boolean contains(Climate.Parameter range, long value) {
		return range.min() <= value && value <= range.max();
	}

	/**
	 * What each mod can expect of one kind of land: the part it has there over many territories and areas, as {@link #biome} gives them out. The
	 * numbers are those of a place, as in {@link Climate#quantizeCoord}.
	 *
	 * @param land how much of it there is; the parts are of this
	 * @param parts where they are added, by mod id. What nobody may have goes to the game
	 */
	void addParts(LandClimate climate, long continentalness, long erosion, long weirdness, double land, Map<String, Double> parts) {
		boolean mountains = isOnMountains(erosion);
		BiomeDraw made = this.madeFor(climate, continentalness, erosion, weirdness);
		double usage = made == null ? 0 : mountains ? (double) this.mountainUsagePerMille / Snapshot.PER_MILLE : 1;
		double left = land * (1 - usage) + (made == null ? 0 : made.addParts(land * usage, parts));
		ClimateDraws draws = this.anyGround[climate.ordinal()];
		if (mountains) {
			addParts(draws.highGround(), left, parts);
		} else {
			addParts(draws.leading(), left * (1 - draws.accentAreas()), parts);
			addParts(draws.accents(), left * draws.accentAreas(), parts);
		}
	}

	/**
	 * The same for the volcanoes with this climate at their middle.
	 *
	 * @return how much of their land goes to no volcanic biome, but to those of the land around
	 */
	double addVolcanicParts(LandClimate climate, double land, Map<String, Double> parts) {
		BiomeDraw volcanic = this.volcanic[climate.ordinal()];
		if (volcanic == null) {
			return land;
		}
		double usage = (double) this.volcanoUsagePerMille / Snapshot.PER_MILLE;
		return land * (1 - usage) + volcanic.addParts(land * usage, parts);
	}

	private static void addParts(@Nullable BiomeDraw draw, double land, Map<String, Double> parts) {
		if (draw == null) {
			parts.merge(ResourceLocation.DEFAULT_NAMESPACE, land, Double::sum);
		} else {
			draw.addParts(land, parts);
		}
	}

	/**
	 * @param site a place on land
	 * @param territory the number of its territory, a cell's {@code macroBiomeId}
	 * @param area the number of the area inside it, a cell's {@code biomeRegionId}
	 * @param formation see {@link Formation}
	 * @param warmth how far the place lies from the cold end of its belt to the warm one, from 0 to 1
	 * @return the game's own biome where no mod may have one; null where the dimension does not have that either
	 */
	@Nullable
	Holder<Biome> biome(Site site, float territory, float area, float formation, float warmth) {
		if (formation == Formation.GLACIER && this.glacier != null) return this.glacier;
		if (Formation.isVolcano(formation)) {
			BiomeDraw volcanic = this.volcanic[Formation.climate(formation).ordinal()];
			int volcano = Float.floatToIntBits(formation);
			if (volcanic != null && draw(volcano, FOR_VOLCANOES) * Snapshot.PER_MILLE < this.volcanoUsagePerMille) {
				return this.drawn(volcanic, volcano, FOR_FIRST, 0);
			}
		}
		int number = Float.floatToIntBits(territory), part = Float.floatToIntBits(area);
		int step = Math.clamp((int) (warmth * BiomeDraw.STEPS), 0, BiomeDraw.STEPS - 1);
		double draw = draw(part, FOR_AREA), accents = site.draws.accentAreas();
		long place = draw < accents / 3 ? FOR_THIRD : draw < accents ? FOR_SECOND : FOR_FIRST;
		if (site.made != null && (!site.mountains || draw(part, FOR_MOUNTAINS) * Snapshot.PER_MILLE < this.mountainUsagePerMille)) {
			Holder<Biome> made = this.drawn(site.made, number, place, step);
			if (made != null && !(site.belowSnow && this.snowy.contains(made))) {
				return made;
			}
		}
		BiomeDraw anyone = site.mountains ? site.draws.highGround() : place == FOR_FIRST ? site.draws.leading() : site.draws.accents();
		return anyone == null ? site.game : this.drawn(anyone, number, place, step);
	}

	/** The lottery belongs to the vent. Eligibility belongs to this patch of the flank. */
	@Nullable
	Holder<Biome> special(float formation, Climate.TargetPoint point) {
		if (!Formation.flank(formation)) return null;
		int vent = Float.floatToRawIntBits(formation);
		if (draw(vent, FOR_VOLCANOES) * Snapshot.PER_MILLE >= this.volcanoUsagePerMille) return null;
		LandClimate climate = LandClimate.of(BiomeHomes.temperatureLevel(point.temperature()), BiomeHomes.humidityLevel(point.humidity()));
		BiomeDraw allowed = this.flanks[climate.ordinal()];
		return allowed == null ? null : this.drawn(allowed, vent, FOR_FIRST, 0);
	}

	/** {@link BiomeDraw#draw}, kept for the next one who asks. */
	@Nullable
	private Holder<Biome> drawn(BiomeDraw draw, int territory, long purpose, int step) {
		long key = (territory * SPREAD ^ System.identityHashCode(draw)) * SPREAD ^ purpose * BiomeDraw.STEPS + step;
		int slot = (int) (key * SPREAD >>> Long.SIZE - DRAWN_BITS);
		Drawn drawn = this.drawn.getAcquire(slot);
		if (drawn == null || drawn.draw != draw || drawn.territory != territory || drawn.purpose != purpose || drawn.step != step) {
			drawn = new Drawn(draw, territory, purpose, step, draw.draw(territory, purpose, step));
			this.drawn.setRelease(slot, drawn);
		}
		return drawn.biome;
	}

	/** Whoever waits least is drawn; that comes about as often as its weight says. */
	static double waiting(int territory, long number, long purpose, double weight) {
		return -StrictMath.log(Math.max(random(territory, number, purpose), LEAST_LUCK)) / weight;
	}

	/** How many of the rising limits a value has reached. */
	private static int interval(long[] limits, long value) {
		int found = Arrays.binarySearch(limits, value);
		return found < 0 ? -found - 1 : found + 1;
	}

	private static long middle(long[] limits, int interval) {
		if (limits.length == 0) {
			return 0;
		}
		if (interval == 0) {
			return limits[0] - BEYOND;
		}
		return interval == limits.length ? limits[interval - 1] + BEYOND : Math.floorDiv(limits[interval - 1] + limits[interval], 2);
	}

	private static long square(long value) {
		return value * value;
	}

	private static long number(String name) {
		CRC32 sum = new CRC32();
		sum.update(name.getBytes(StandardCharsets.UTF_8));
		return sum.getValue();
	}

	/** From 0 to 1, for a territory or an area. */
	private static double draw(int number, long purpose) {
		return fraction(mixed(mixed(SPREAD, number), purpose));
	}

	/** From 0 to 1, the same for the same three numbers on every machine. */
	private static double random(long first, long second, long third) {
		return fraction(mixed(mixed(mixed(SPREAD, first), second), third));
	}

	static long mixed(long hash, long value) {
		hash = (value ^ hash) * 0xBF58476D1CE4E5B9L;
		return hash ^ hash >>> 29;
	}

	/** From 0 to 1, of a number that {@link #mixed} gave. */
	static double fraction(long hash) {
		hash *= 0x94D049BB133111EBL;
		return ((hash ^ hash >>> 32) >>> 11) * 0x1.0p-53;
	}
}
