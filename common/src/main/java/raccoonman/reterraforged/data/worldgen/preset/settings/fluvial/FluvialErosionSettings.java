package raccoonman.reterraforged.data.worldgen.preset.settings.fluvial;

import java.util.Objects;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;

public final class FluvialErosionSettings {
	public static final FluvialQuality DEFAULT_QUALITY = FluvialQuality.BALANCED;
	public static final int MAXIMUM_COMPUTED_ISLANDS_MIN = 1;
	public static final int MAXIMUM_COMPUTED_ISLANDS_MAX = 5;
	public static final int DEFAULT_MAXIMUM_COMPUTED_ISLANDS = 1;
	public static final double STRENGTH_MIN = 0.5;
	public static final double STRENGTH_MAX = 1.0;
	public static final double DEFAULT_EROSION_STRENGTH = 1.0;
	public static final double VALLEY_WIDTH_MIN = 2.0 / 3.0;
	public static final double VALLEY_WIDTH_MAX = 1.5;
	public static final double DEFAULT_VALLEY_WIDTH = 1.0;
	public static final double LAKE_AMOUNT_MIN = 0.25;
	public static final double LAKE_AMOUNT_MAX = 2.0;
	public static final double DEFAULT_LAKE_AMOUNT = 1.0;
	public static final int DEFAULT_EVOLUTION_SEED = 0;
	public static final int LANDSCAPE_AGE_MIN = 15;
	public static final int LANDSCAPE_AGE_MAX = 60;
	public static final int LANDSCAPE_AGE_STEP = 15;
	public static final int DEFAULT_LANDSCAPE_AGE = 30;
	public static final int SEDIMENT_TICKS_MIN = 50;
	public static final int SEDIMENT_TICKS_MAX = 200;
	public static final int DEFAULT_SEDIMENT_TICKS = 100;
	public static final int MEANDER_TICKS_MIN = 50;
	public static final int MEANDER_TICKS_MAX = 150;
	public static final int DEFAULT_MEANDER_TICKS = 100;
	public static final int HISTORY_TICKS_MIN = 50;
	public static final int HISTORY_TICKS_MAX = 150;
	public static final int DEFAULT_HISTORY_TICKS = 100;
	public static final int DENSITY_TICKS_MIN = 50;
	public static final int DENSITY_TICKS_MAX = 200;
	public static final int DEFAULT_DENSITY_TICKS = 100;
	public static final boolean DEFAULT_FAST_MODE = false;
	public static final boolean DEFAULT_EXPLORE_IN_FULL = false;
	public static final FluvialRunoffProfile DEFAULT_RUNOFF_PROFILE = FluvialRunoffProfile.CLIMATE_REDISTRIBUTED_V1;

	private static final Codec<Integer> LANDSCAPE_AGE_CODEC = FluvialSettingCodecs.intRange(LANDSCAPE_AGE_MIN, LANDSCAPE_AGE_MAX)
		.validate(age -> (age - LANDSCAPE_AGE_MIN) % LANDSCAPE_AGE_STEP == 0
			? DataResult.success(age)
			: DataResult.error(() -> "Expected landscapeAge in steps of " + LANDSCAPE_AGE_STEP + ", got " + age));

	private static final Codec<FluvialRunoffProfile> RUNOFF_PROFILE_CODEC = Codec.STRING.comapFlatMap(name -> switch (name) {
		case "legacy" -> DataResult.success(FluvialRunoffProfile.LEGACY);
		case "climate-redistributed-v1" -> DataResult.success(FluvialRunoffProfile.CLIMATE_REDISTRIBUTED_V1);
		default -> DataResult.error(() -> "Unknown fluvial runoff profile: " + name);
	}, FluvialRunoffProfile::getSerializedName);

	// Keep the arity and field order of the released record when the exploration choice is absent.
	private static final MapCodec<FluvialErosionSettings> BASE_CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		FluvialSettingCodecs.existingField(FluvialQuality.CODEC, "quality", DEFAULT_QUALITY).forGetter(settings -> settings.quality),
		FluvialSettingCodecs.existingField(FluvialSettingCodecs.intRange(MAXIMUM_COMPUTED_ISLANDS_MIN, MAXIMUM_COMPUTED_ISLANDS_MAX),
			"maximumComputedIslands", DEFAULT_MAXIMUM_COMPUTED_ISLANDS).forGetter(settings -> settings.maximumComputedIslands),
		FluvialSettingCodecs.existingField(FluvialSettingCodecs.doubleRange(STRENGTH_MIN, STRENGTH_MAX),
			"erosionStrength", DEFAULT_EROSION_STRENGTH).forGetter(settings -> settings.erosionStrength),
		FluvialSettingCodecs.existingField(FluvialSettingCodecs.doubleRange(VALLEY_WIDTH_MIN, VALLEY_WIDTH_MAX),
			"valleyWidth", DEFAULT_VALLEY_WIDTH).forGetter(settings -> settings.valleyWidth),
		FluvialSettingCodecs.existingField(FluvialSettingCodecs.doubleRange(LAKE_AMOUNT_MIN, LAKE_AMOUNT_MAX),
			"lakeAmount", DEFAULT_LAKE_AMOUNT).forGetter(settings -> settings.lakeAmount),
		FluvialSettingCodecs.existingField(FluvialSettingCodecs.EXACT_INT, "evolutionSeed", DEFAULT_EVOLUTION_SEED)
			.forGetter(settings -> settings.evolutionSeed),
		LANDSCAPE_AGE_CODEC.optionalFieldOf("landscapeAge", DEFAULT_LANDSCAPE_AGE).forGetter(settings -> settings.landscapeAge),
		FluvialSettingCodecs.intRange(SEDIMENT_TICKS_MIN, SEDIMENT_TICKS_MAX)
			.optionalFieldOf("sedimentTicks", DEFAULT_SEDIMENT_TICKS).forGetter(settings -> settings.sedimentTicks),
		FluvialSettingCodecs.intRange(MEANDER_TICKS_MIN, MEANDER_TICKS_MAX)
			.optionalFieldOf("meanderTicks", DEFAULT_MEANDER_TICKS).forGetter(settings -> settings.meanderTicks),
		FluvialSettingCodecs.intRange(HISTORY_TICKS_MIN, HISTORY_TICKS_MAX)
			.optionalFieldOf("historyTicks", DEFAULT_HISTORY_TICKS).forGetter(settings -> settings.historyTicks),
		FluvialSettingCodecs.intRange(DENSITY_TICKS_MIN, DENSITY_TICKS_MAX)
			.optionalFieldOf("densityTicks", DEFAULT_DENSITY_TICKS).forGetter(settings -> settings.densityTicks),
		FluvialWorldPolicy.CODEC.optionalFieldOf("worldPolicy", FluvialWorldPolicy.FOLLOWS_EXPLORATION)
			.forGetter(settings -> settings.worldPolicy),
		FluvialSettingCodecs.BOOLEAN.optionalFieldOf("fastMode", DEFAULT_FAST_MODE).forGetter(settings -> settings.fastMode),
		RUNOFF_PROFILE_CODEC.optionalFieldOf("runoffProfile", DEFAULT_RUNOFF_PROFILE)
			.forGetter(settings -> settings.runoffProfile)
	).apply(instance, FluvialErosionSettings::new));

	// Older development builds wrote prefetchExactHeights. Accept it only while decoding.
	public static final Codec<FluvialErosionSettings> CODEC = FluvialSettingCodecs.strictMap(Codec.mapPair(BASE_CODEC,
		FluvialSettingCodecs.BOOLEAN.optionalFieldOf("exploreInFull", DEFAULT_EXPLORE_IN_FULL)
	).xmap(pair -> {
		var settings = pair.getFirst();
		settings.exploreInFull = pair.getSecond();
		return settings;
	}, settings -> Pair.of(settings, settings.exploreInFull)), "prefetchExactHeights");

	public FluvialQuality quality;
	public int maximumComputedIslands;
	public double erosionStrength;
	public double valleyWidth;
	public double lakeAmount;
	public int evolutionSeed;
	public int landscapeAge;
	public int sedimentTicks;
	public int meanderTicks;
	public int historyTicks;
	public int densityTicks;
	public FluvialWorldPolicy worldPolicy;
	public boolean fastMode;
	/** Initial choice for future landmasses only. Prepared islands use fastMode. */
	public boolean exploreInFull = DEFAULT_EXPLORE_IN_FULL;
	public FluvialRunoffProfile runoffProfile;

	public FluvialErosionSettings(FluvialQuality quality, int maximumComputedIslands, double erosionStrength,
		double valleyWidth, double lakeAmount, int evolutionSeed) {
		this(quality, maximumComputedIslands, erosionStrength, valleyWidth, lakeAmount, evolutionSeed,
			FluvialWorldPolicy.FOLLOWS_EXPLORATION);
	}

	public FluvialErosionSettings(FluvialQuality quality, int maximumComputedIslands, double erosionStrength,
		double valleyWidth, double lakeAmount, int evolutionSeed, FluvialWorldPolicy worldPolicy) {
		this(quality, maximumComputedIslands, erosionStrength, valleyWidth, lakeAmount, evolutionSeed,
			DEFAULT_LANDSCAPE_AGE, DEFAULT_SEDIMENT_TICKS, DEFAULT_MEANDER_TICKS, DEFAULT_HISTORY_TICKS, DEFAULT_DENSITY_TICKS,
			worldPolicy);
	}

	public FluvialErosionSettings(FluvialQuality quality, int maximumComputedIslands, double erosionStrength,
		double valleyWidth, double lakeAmount, int evolutionSeed, int landscapeAge, int sedimentTicks, int meanderTicks,
		int historyTicks, int densityTicks) {
		this(quality, maximumComputedIslands, erosionStrength, valleyWidth, lakeAmount, evolutionSeed,
			landscapeAge, sedimentTicks, meanderTicks, historyTicks, densityTicks, FluvialWorldPolicy.FOLLOWS_EXPLORATION);
	}

	public FluvialErosionSettings(FluvialQuality quality, int maximumComputedIslands, double erosionStrength,
		double valleyWidth, double lakeAmount, int evolutionSeed, int landscapeAge, int sedimentTicks, int meanderTicks,
		int historyTicks, int densityTicks, FluvialWorldPolicy worldPolicy) {
		this(quality, maximumComputedIslands, erosionStrength, valleyWidth, lakeAmount, evolutionSeed,
			landscapeAge, sedimentTicks, meanderTicks, historyTicks, densityTicks, worldPolicy, DEFAULT_RUNOFF_PROFILE);
	}

	public FluvialErosionSettings(FluvialQuality quality, int maximumComputedIslands, double erosionStrength,
		double valleyWidth, double lakeAmount, int evolutionSeed, int landscapeAge, int sedimentTicks, int meanderTicks,
		int historyTicks, int densityTicks, FluvialWorldPolicy worldPolicy, FluvialRunoffProfile runoffProfile) {
		this(quality, maximumComputedIslands, erosionStrength, valleyWidth, lakeAmount, evolutionSeed,
			landscapeAge, sedimentTicks, meanderTicks, historyTicks, densityTicks, worldPolicy, DEFAULT_FAST_MODE, runoffProfile);
	}

	private FluvialErosionSettings(FluvialQuality quality, int maximumComputedIslands, double erosionStrength,
		double valleyWidth, double lakeAmount, int evolutionSeed, int landscapeAge, int sedimentTicks, int meanderTicks,
		int historyTicks, int densityTicks, FluvialWorldPolicy worldPolicy, boolean fastMode, FluvialRunoffProfile runoffProfile) {
		this.quality = quality;
		this.maximumComputedIslands = maximumComputedIslands;
		this.erosionStrength = erosionStrength;
		this.valleyWidth = valleyWidth;
		this.lakeAmount = lakeAmount;
		this.evolutionSeed = evolutionSeed;
		this.landscapeAge = landscapeAge;
		this.sedimentTicks = sedimentTicks;
		this.meanderTicks = meanderTicks;
		this.historyTicks = historyTicks;
		this.densityTicks = densityTicks;
		this.worldPolicy = Objects.requireNonNull(worldPolicy);
		this.fastMode = fastMode;
		this.runoffProfile = Objects.requireNonNull(runoffProfile, "runoffProfile");
	}

	public static FluvialErosionSettings makeDefault() {
		return new FluvialErosionSettings(DEFAULT_QUALITY, DEFAULT_MAXIMUM_COMPUTED_ISLANDS, DEFAULT_EROSION_STRENGTH,
			DEFAULT_VALLEY_WIDTH, DEFAULT_LAKE_AMOUNT, DEFAULT_EVOLUTION_SEED);
	}

	public FluvialErosionSettings copy() {
		var copy = new FluvialErosionSettings(this.quality, this.maximumComputedIslands, this.erosionStrength, this.valleyWidth,
			this.lakeAmount, this.evolutionSeed, this.landscapeAge, this.sedimentTicks, this.meanderTicks,
			this.historyTicks, this.densityTicks, this.worldPolicy, this.fastMode, this.runoffProfile);
		copy.exploreInFull = this.exploreInFull;
		return copy;
	}

	public int effectiveMaximumComputedIslands(ContinentType continentType) {
		return continentType == ContinentType.SINGLE ? 1 : this.maximumComputedIslands;
	}
}
