package raccoonman.reterraforged.data.worldgen.preset.settings;

import java.util.stream.Stream;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import com.mojang.serialization.codecs.RecordCodecBuilder;

public record SurfaceSettings(Erosion erosion) {
	/** Fixed threshold for droplets, default threshold for Phacelle. */
	public static final float DEFAULT_SCREE_VALUE = 0.55F;
	public static final Codec<SurfaceSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Erosion.CODEC.fieldOf("erosion").forGetter(SurfaceSettings::erosion)
	).apply(instance, SurfaceSettings::new));
	
	// A droplet pack may have arbitrary data in the previously ignored screeValue field.
	static MapCodec<SurfaceSettings> presetField(SurfaceSettings fallback) {
		var filters = FilterSettings.CODEC.fieldOf("filters");
		var slope = CODEC.optionalFieldOf("surface", fallback);
		Codec<SurfaceSettings> base = RecordCodecBuilder.create(instance -> instance.group(
			Erosion.BASE.codec().fieldOf("erosion").forGetter(SurfaceSettings::erosion)
		).apply(instance, SurfaceSettings::new));
		var drops = base.optionalFieldOf("surface", fallback);
		return new MapCodec<>() {
			@Override public <T> DataResult<SurfaceSettings> decode(DynamicOps<T> ops, MapLike<T> input) {
				return filters.decode(ops, input).flatMap(f -> (f.erosion.isPhacelle() ? slope : drops).decode(ops, input));
			}

			@Override public <T> RecordBuilder<T> encode(SurfaceSettings value, DynamicOps<T> ops, RecordBuilder<T> prefix) {
				return slope.encode(value, ops, prefix);
			}

			@Override public <T> Stream<T> keys(DynamicOps<T> ops) {
				return slope.keys(ops);
			}
		};
	}

	/** What acts beside this erosion: droplets have the fixed threshold for scree, whatever the preset carries. */
	public SurfaceSettings active(FilterSettings filters) {
		if (filters.erosion.isPhacelle() || this.erosion.screeValue == DEFAULT_SCREE_VALUE) return this;
		var result = copy();
		result.erosion.screeValue = DEFAULT_SCREE_VALUE;
		return result;
	}

    public SurfaceSettings copy() {
    	return new SurfaceSettings(this.erosion.copy());
    }
    
    public static class Erosion {
        // RecordCodecBuilder emits seven and eight fields in different orders. Keep the seven together.
        private static final MapCodec<Erosion> BASE = RecordCodecBuilder.mapCodec(instance -> instance.group(
            Codec.INT.fieldOf("rockVariance").forGetter(o -> o.rockVariance),
            Codec.INT.fieldOf("rockMin").forGetter(o -> o.rockMin),
            Codec.INT.fieldOf("dirtVariance").forGetter(o -> o.dirtVariance),
            Codec.INT.fieldOf("dirtMin").forGetter(o -> o.dirtMin),
            Codec.FLOAT.fieldOf("rockSteepness").forGetter(o -> o.rockSteepness),
            Codec.FLOAT.fieldOf("dirtSteepness").forGetter(o -> o.dirtSteepness),
            Codec.FLOAT.fieldOf("screeSteepness").forGetter(o -> o.screeSteepness)
        ).apply(instance, Erosion::new));

        public static final Codec<Erosion> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            BASE.forGetter((Erosion o) -> o),
            PresetCodecs.omittedAtDefault(Codec.floatRange(0.0F, 1.0F), "screeValue", DEFAULT_SCREE_VALUE).forGetter(o -> o.screeValue)
        ).apply(instance, (base, value) -> {
            base.screeValue = value;
            return base;
        }));
    	
    	public int rockVariance; 
    	public int rockMin;
    	public int dirtVariance;
    	public int dirtMin;
    	public float rockSteepness;
    	public float dirtSteepness;
    	public float screeSteepness;
        public float screeValue;
    	
        public Erosion(int rockVariance, int rockMin, int dirtVariance, int dirtMin, float rockSteepness, float dirtSteepness, float screeSteepness) {
            this(rockVariance, rockMin, dirtVariance, dirtMin, rockSteepness, dirtSteepness, screeSteepness, DEFAULT_SCREE_VALUE);
        }

        private Erosion(int rockVariance, int rockMin, int dirtVariance, int dirtMin, float rockSteepness, float dirtSteepness, float screeSteepness, float screeValue) {
        	this.rockVariance = rockVariance;
        	this.rockMin = rockMin;
        	this.dirtVariance = dirtVariance;
        	this.dirtMin = dirtMin;
        	this.rockSteepness = rockSteepness;
        	this.dirtSteepness = dirtSteepness;
        	this.screeSteepness = screeSteepness;
            this.screeValue = screeValue;
        }
        
        public Erosion copy() {
            return new Erosion(this.rockVariance, this.rockMin, this.dirtVariance, this.dirtMin, this.rockSteepness, this.dirtSteepness, this.screeSteepness, this.screeValue);
        }
    }
}
