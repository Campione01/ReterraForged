package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

public class IslandSettings {
	public static final float DEFAULT_MUSHROOM_ISLAND_CHANCE = 0.05F;
	private static final IslandGenerationMode DEFAULT_GENERATION_MODE = IslandGenerationMode.ENHANCED;

	// Write only non-default values. In particular, a saved LEGACY selection must be explicit.
	private static final MapCodec<Float> MUSHROOM_ISLAND_CHANCE = MapCodec.of(
		Codec.floatRange(0.0F, 1.0F).optionalFieldOf("mushroomIslandChance", DEFAULT_MUSHROOM_ISLAND_CHANCE),
		PresetCodecs.strictOptionalField(Codec.floatRange(0.0F, 1.0F), "mushroomIslandChance", DEFAULT_MUSHROOM_ISLAND_CHANCE)
	);
	private static final MapCodec<IslandGenerationMode> GENERATION_MODE = MapCodec.of(
		IslandGenerationMode.CODEC.optionalFieldOf("generationMode", DEFAULT_GENERATION_MODE),
		PresetCodecs.strictOptionalField(IslandGenerationMode.CODEC, "generationMode", DEFAULT_GENERATION_MODE)
	);

	// Preserve the original field group and its JSON field order.
	private static final MapCodec<IslandSettings> BASE_CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.BOOL.fieldOf("enableArchipelago").forGetter((o) -> o.enableArchipelago),
		Codec.FLOAT.fieldOf("islandDensity").forGetter((o) -> o.islandDensity),
		Codec.FLOAT.fieldOf("islandSize").forGetter((o) -> o.islandSize),
		Codec.FLOAT.fieldOf("islandHeight").forGetter((o) -> o.islandHeight),
		Codec.FLOAT.fieldOf("islandBaseScale").forGetter((o) -> o.islandBaseScale),
		Codec.FLOAT.fieldOf("islandVerticalScale").forGetter((o) -> o.islandVerticalScale),
		Codec.FLOAT.fieldOf("islandHorizontalScale").forGetter((o) -> o.islandHorizontalScale),
		Codec.FLOAT.fieldOf("mountainChance").forGetter((o) -> o.mountainChance),
		Codec.FLOAT.fieldOf("volcanoChance").forGetter((o) -> o.volcanoChance),
		Codec.FLOAT.fieldOf("offshoreDepth").forGetter((o) -> o.offshoreDepth),
		Codec.FLOAT.fieldOf("beachWidth").forGetter((o) -> o.beachWidth),
		Codec.FLOAT.fieldOf("beachCoverage").forGetter((o) -> o.beachCoverage)
	).apply(instance, IslandSettings::new));

	public static final Codec<IslandSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		BASE_CODEC.forGetter(settings -> settings),
		MUSHROOM_ISLAND_CHANCE.forGetter((o) -> o.mushroomIslandChance),
		GENERATION_MODE.forGetter((o) -> o.generationMode),
		MapCodec.of(Codec.floatRange(0.0F, 1.0F).optionalFieldOf("macroDensityPercentage", 1.0F),
			PresetCodecs.strictOptionalField(Codec.floatRange(0.0F, 1.0F), "macroDensityPercentage", 1.0F))
			.forGetter((IslandSettings o) -> o.macroDensityPercentage)
	).apply(instance, (settings, mushroomIslandChance, generationMode, macroDensityPercentage) -> {
		settings.macroDensityPercentage = macroDensityPercentage;
		settings.mushroomIslandChance = mushroomIslandChance;
		settings.generationMode = generationMode;
		return settings;
	}));

	public boolean enableArchipelago;
	/** ENHANCED only. Full coverage preserves the existing distribution when the key is absent. */
	public float macroDensityPercentage = 1.0F;
	public float islandDensity;
	public float islandSize;
	public float islandHeight;
	public float islandBaseScale;
	public float islandVerticalScale;
	public float islandHorizontalScale;
	public float mountainChance;
	public float volcanoChance;
	public float offshoreDepth;
	public float beachWidth;
	public float beachCoverage;
	/** ENHANCED only: about this share of island-sized patches turns its island interiors into mushroom fields. */
	public float mushroomIslandChance;
	public IslandGenerationMode generationMode;

	public IslandSettings(boolean enableArchipelago, float islandDensity, float islandSize, float islandHeight, float islandBaseScale, float islandVerticalScale, float islandHorizontalScale, float mountainChance, float volcanoChance, float offshoreDepth, float beachWidth, float beachCoverage) {
		this(enableArchipelago, islandDensity, islandSize, islandHeight, islandBaseScale, islandVerticalScale, islandHorizontalScale, mountainChance, volcanoChance, offshoreDepth, beachWidth, beachCoverage, DEFAULT_MUSHROOM_ISLAND_CHANCE, DEFAULT_GENERATION_MODE);
	}

	public IslandSettings(boolean enableArchipelago, float islandDensity, float islandSize, float islandHeight, float islandBaseScale, float islandVerticalScale, float islandHorizontalScale, float mountainChance, float volcanoChance, float offshoreDepth, float beachWidth, float beachCoverage, IslandGenerationMode generationMode) {
		this(enableArchipelago, islandDensity, islandSize, islandHeight, islandBaseScale, islandVerticalScale, islandHorizontalScale, mountainChance, volcanoChance, offshoreDepth, beachWidth, beachCoverage, DEFAULT_MUSHROOM_ISLAND_CHANCE, generationMode);
	}

	public IslandSettings(boolean enableArchipelago, float islandDensity, float islandSize, float islandHeight, float islandBaseScale, float islandVerticalScale, float islandHorizontalScale, float mountainChance, float volcanoChance, float offshoreDepth, float beachWidth, float beachCoverage, float mushroomIslandChance, IslandGenerationMode generationMode) {
		this.enableArchipelago = enableArchipelago;
		this.islandDensity = islandDensity;
		this.islandSize = islandSize;
		this.islandHeight = islandHeight;
		this.islandBaseScale = islandBaseScale;
		this.islandVerticalScale = islandVerticalScale;
		this.islandHorizontalScale = islandHorizontalScale;
		this.mountainChance = mountainChance;
		this.volcanoChance = volcanoChance;
		this.offshoreDepth = offshoreDepth;
		this.beachWidth = beachWidth;
		this.beachCoverage = beachCoverage;
		this.mushroomIslandChance = mushroomIslandChance;
		this.generationMode = generationMode;
	}

	public IslandSettings copy() {
		IslandSettings copy = new IslandSettings(this.enableArchipelago, this.islandDensity, this.islandSize, this.islandHeight, this.islandBaseScale, this.islandVerticalScale, this.islandHorizontalScale, this.mountainChance, this.volcanoChance, this.offshoreDepth, this.beachWidth, this.beachCoverage, this.mushroomIslandChance, this.generationMode);
		copy.macroDensityPercentage = this.macroDensityPercentage;
		return copy;
	}
	
	public static IslandSettings makeDefault() {
		return new IslandSettings(false, 0.5F, 200.0F, 0.5F, 0.3F, 1.0F, 1.0F, 0.3F, 0.1F, 0.5F, 0.15F, 0.3F);
	}
}
