package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

public class FilterSettings {
	public static final Codec<FilterSettings> CODEC = FilterSettingsCodecs.strictMap("filters", RecordCodecBuilder.mapCodec(instance -> instance.group(
		Erosion.CODEC.fieldOf("erosion").forGetter((o) -> o.erosion),
		Smoothing.CODEC.fieldOf("smoothing").forGetter((o) -> o.smoothing)
	).apply(instance, FilterSettings::new)));

	public Erosion erosion;
	public Smoothing smoothing;

	public FilterSettings(Erosion erosion, Smoothing smoothing) {
		this.erosion = erosion;
		this.smoothing = smoothing;
	}

	public FilterSettings copy() {
		return new FilterSettings(this.erosion.copy(), this.smoothing.copy());
	}

	public static class Erosion {
		public static final Codec<Erosion> CODEC = FilterSettingsCodecs.strictMap("erosion", RecordCodecBuilder.mapCodec(instance -> instance.group(
			FilterSettingsCodecs.finiteFloatRange(0.01F, 4.0F).fieldOf("scale").forGetter((o) -> o.scale),
			FilterSettingsCodecs.finiteFloatRange(0.001F, 200.0F).fieldOf("strengthMultiplier").forGetter((o) -> o.strengthMultiplier),
			FilterSettingsCodecs.finiteFloatRange(0.001F, 1.0F).fieldOf("gullySharpness").forGetter((o) -> o.gullySharpness),
			FilterSettingsCodecs.exactIntRange(1, 8).fieldOf("octaves").forGetter((o) -> o.octaves),
			FilterSettingsCodecs.finiteFloatRange(0.01F, 5.0F).fieldOf("lacunarity").forGetter((o) -> o.lacunarity),
			FilterSettingsCodecs.finiteFloatRange(0.01F, 1.0F).fieldOf("gain").forGetter((o) -> o.gain),
			FilterSettingsCodecs.finiteFloatRange(0.01F, 5.0F).fieldOf("phacelleScale").forGetter((o) -> o.phacelleScale),
			FilterSettingsCodecs.finiteFloatRange(0.0F, 1.0F).fieldOf("phacelleOffset").forGetter((o) -> o.phacelleOffset),
			FilterSettingsCodecs.finiteFloatRange(0.0F, 1.0F).fieldOf("phacelleNormalization").forGetter((o) -> o.phacelleNormalization),
			FilterSettingsCodecs.finiteFloatRange(0.1F, 5.0F).fieldOf("slopeOnset").forGetter((o) -> o.slopeOnset),
			FilterSettingsCodecs.finiteFloatRange(0.0F, 5.0F).fieldOf("slopeOnsetLength").forGetter((o) -> o.slopeOnsetLength),
			FilterSettingsCodecs.finiteFloatRange(0.01F, 5.0F).fieldOf("slopeOnsetPower").forGetter((o) -> o.slopeOnsetPower),
			FilterSettingsCodecs.finiteFloatRange(0.01F, 200.0F).fieldOf("roundingMin").forGetter((o) -> o.roundingMin),
			FilterSettingsCodecs.finiteFloatRange(0.01F, 200.0F).fieldOf("roundingMax").forGetter((o) -> o.roundingMax)
		).apply(instance, Erosion::new)));

		public float scale;
		public float strengthMultiplier;
		public float gullySharpness;
		public int octaves;
		public float lacunarity;
		public float gain;
		public float phacelleScale;
		public float phacelleOffset;
		public float phacelleNormalization;
		public float slopeOnset;
		public float slopeOnsetLength;
		public float slopeOnsetPower;
		public float roundingMin;
		public float roundingMax;

		public Erosion() {
			this(0.233F, 81.0F, 0.2F, 8, 0.636F, 0.254F, 1.918F, 0.5F, 0.0F,
				0.529F, 1.559F, 0.760F, 100.0F, 50.0F);
		}

		public Erosion(float scale, float strengthMultiplier, float gullySharpness, int octaves, float lacunarity, float gain,
			float phacelleScale, float phacelleOffset, float phacelleNormalization, float slopeOnset, float slopeOnsetLength,
			float slopeOnsetPower, float roundingMin, float roundingMax) {
			this.scale = scale;
			this.strengthMultiplier = strengthMultiplier;
			this.gullySharpness = gullySharpness;
			this.octaves = octaves;
			this.lacunarity = lacunarity;
			this.gain = gain;
			this.phacelleScale = phacelleScale;
			this.phacelleOffset = phacelleOffset;
			this.phacelleNormalization = phacelleNormalization;
			this.slopeOnset = slopeOnset;
			this.slopeOnsetLength = slopeOnsetLength;
			this.slopeOnsetPower = slopeOnsetPower;
			this.roundingMin = roundingMin;
			this.roundingMax = roundingMax;
		}

		public Erosion copy() {
			return new Erosion(this.scale, this.strengthMultiplier, this.gullySharpness, this.octaves, this.lacunarity,
				this.gain, this.phacelleScale, this.phacelleOffset, this.phacelleNormalization, this.slopeOnset,
				this.slopeOnsetLength, this.slopeOnsetPower, this.roundingMin, this.roundingMax);
		}
	}

	public static class Smoothing {
		public static final Codec<Smoothing> CODEC = FilterSettingsCodecs.strictMap("smoothing", RecordCodecBuilder.mapCodec(instance -> instance.group(
			FilterSettingsCodecs.exactIntRange(0, 5).fieldOf("iterations").forGetter((o) -> o.iterations),
			FilterSettingsCodecs.finiteFloatRange(0.0F, 5.0F).fieldOf("smoothingRadius").forGetter((o) -> o.smoothingRadius),
			FilterSettingsCodecs.finiteFloatRange(0.0F, 1.0F).fieldOf("smoothingRate").forGetter((o) -> o.smoothingRate)
		).apply(instance, Smoothing::new)));

		public int iterations;
		public float smoothingRadius;
		public float smoothingRate;

		public Smoothing(int iterations, float smoothingRadius, float smoothingRate) {
			this.iterations = iterations;
			this.smoothingRadius = smoothingRadius;
			this.smoothingRate = smoothingRate;
		}

		public Smoothing copy() {
			return new Smoothing(this.iterations, this.smoothingRadius, this.smoothingRate);
		}
	}
}
