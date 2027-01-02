package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/** Large volcanic massifs have independent controls from the existing regional volcano terrain. */
public class StratovolcanoSettings {
	public static final String KEY = "stratovolcano";
	public static final float MIN_FOOTPRINT_SCALE = 0.25F;
	public static final float MAX_FOOTPRINT_SCALE = 2.5F;
	public static final float MIN_HEIGHT_SCALE = 0.25F;
	public static final float MAX_HEIGHT_SCALE = 2.0F;
	private static final float DEFAULT_CHANCE = 0.11F;
	private static final float DEFAULT_OCEANIC_CHANCE = 0.06F;
	private static final float DEFAULT_ACTIVE_CRATER_CHANCE = 0.25F;
	private static final float DEFAULT_RADIAL_EROSION = 0.75F;
	private static final float DEFAULT_PARASITIC_CONES = 0.70F;
	private static final float DEFAULT_REMNANT_RANGE_CHANCE = 0.65F;
	private static final float DEFAULT_FOOTPRINT_SCALE = 1.0F;
	private static final float DEFAULT_HEIGHT_SCALE = 1.0F;

	private static final Codec<Float> FRACTION = PresetCodecs.finite(0.0F, 1.0F);
	public static final Codec<StratovolcanoSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		PresetCodecs.offByDefault("enabled").forGetter(o -> o.enabled),
		PresetCodecs.omittedAtDefault(FRACTION, "chance", DEFAULT_CHANCE).forGetter(o -> o.chance),
		PresetCodecs.omittedAtDefault(FRACTION, "oceanicChance", DEFAULT_OCEANIC_CHANCE).forGetter(o -> o.oceanicChance),
		PresetCodecs.omittedAtDefault(FRACTION, "activeCraterChance", DEFAULT_ACTIVE_CRATER_CHANCE).forGetter(o -> o.activeCraterChance),
		PresetCodecs.omittedAtDefault(FRACTION, "radialErosion", DEFAULT_RADIAL_EROSION).forGetter(o -> o.radialErosion),
		PresetCodecs.omittedAtDefault(FRACTION, "parasiticCones", DEFAULT_PARASITIC_CONES).forGetter(o -> o.parasiticCones),
		PresetCodecs.omittedAtDefault(FRACTION, "remnantRangeChance", DEFAULT_REMNANT_RANGE_CHANCE).forGetter(o -> o.remnantRangeChance),
		PresetCodecs.omittedAtDefault(PresetCodecs.finite(MIN_FOOTPRINT_SCALE, MAX_FOOTPRINT_SCALE), "footprintScale", DEFAULT_FOOTPRINT_SCALE).forGetter(o -> o.footprintScale),
		PresetCodecs.omittedAtDefault(PresetCodecs.finite(MIN_HEIGHT_SCALE, MAX_HEIGHT_SCALE), "heightScale", DEFAULT_HEIGHT_SCALE).forGetter(o -> o.heightScale)
	).apply(instance, StratovolcanoSettings::new));
	public static final MapCodec<StratovolcanoSettings> FIELD = PresetCodecs.omittedAtDefault(CODEC, KEY,
		StratovolcanoSettings::new, StratovolcanoSettings::absent);

	// An explicitly supplied group can mean off even when every control has its default value.
	private boolean supplied = true;
	public boolean enabled;
	public float chance;
	public float oceanicChance;
	public float activeCraterChance;
	public float radialErosion;
	public float parasiticCones;
	public float remnantRangeChance;
	public float footprintScale;
	public float heightScale;

	public StratovolcanoSettings() {
		this(false, DEFAULT_CHANCE, DEFAULT_OCEANIC_CHANCE, DEFAULT_ACTIVE_CRATER_CHANCE, DEFAULT_RADIAL_EROSION,
			DEFAULT_PARASITIC_CONES, DEFAULT_REMNANT_RANGE_CHANCE, DEFAULT_FOOTPRINT_SCALE, DEFAULT_HEIGHT_SCALE);
		this.supplied = false;
	}

	public StratovolcanoSettings(boolean enabled, float chance, float oceanicChance, float activeCraterChance, float radialErosion,
			float parasiticCones, float remnantRangeChance, float footprintScale, float heightScale) {
		this.enabled = enabled;
		this.chance = chance;
		this.oceanicChance = oceanicChance;
		this.activeCraterChance = activeCraterChance;
		this.radialErosion = radialErosion;
		this.parasiticCones = parasiticCones;
		this.remnantRangeChance = remnantRangeChance;
		this.footprintScale = footprintScale;
		this.heightScale = heightScale;
	}

	public StratovolcanoSettings copy() {
		var copy = new StratovolcanoSettings(this.enabled, this.chance, this.oceanicChance, this.activeCraterChance, this.radialErosion,
			this.parasiticCones, this.remnantRangeChance, this.footprintScale, this.heightScale);
		copy.supplied = this.supplied;
		return copy;
	}

	boolean absent() {
		return !this.supplied && !this.enabled && this.chance == DEFAULT_CHANCE && this.oceanicChance == DEFAULT_OCEANIC_CHANCE
			&& this.activeCraterChance == DEFAULT_ACTIVE_CRATER_CHANCE && this.radialErosion == DEFAULT_RADIAL_EROSION
			&& this.parasiticCones == DEFAULT_PARASITIC_CONES && this.remnantRangeChance == DEFAULT_REMNANT_RANGE_CHANCE
			&& this.footprintScale == DEFAULT_FOOTPRINT_SCALE && this.heightScale == DEFAULT_HEIGHT_SCALE;
	}
}
