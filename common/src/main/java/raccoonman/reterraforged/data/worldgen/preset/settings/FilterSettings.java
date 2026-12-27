package raccoonman.reterraforged.data.worldgen.preset.settings;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

public class FilterSettings {
	public static final Codec<FilterSettings> CODEC = FilterSettingsCodecs.filters();
	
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
        static final MapCodec<Erosion> DROPLETS = RecordCodecBuilder.mapCodec(instance -> instance.group(
    		Codec.INT.fieldOf("dropletsPerChunk").forGetter((o) -> o.dropletsPerChunk),
    		Codec.INT.fieldOf("dropletLifetime").forGetter((o) -> o.dropletLifetime),
    		Codec.FLOAT.fieldOf("dropletVolume").forGetter((o) -> o.dropletVolume),
    		Codec.FLOAT.fieldOf("dropletVelocity").forGetter((o) -> o.dropletVelocity),
    		Codec.FLOAT.fieldOf("erosionRate").forGetter((o) -> o.erosionRate),
    		Codec.FLOAT.fieldOf("depositeRate").forGetter((o) -> o.depositeRate)
        ).apply(instance, Erosion::new));
        public static final Codec<Erosion> CODEC = FilterSettingsCodecs.erosion(DROPLETS);
    	
    	public int dropletsPerChunk;
        public int dropletLifetime;
        public float dropletVolume;
        public float dropletVelocity;
        public float erosionRate;
        public float depositeRate;
        /** When present, these settings alone define the erosion pass. Null selects droplets. */
        @Nullable
        public Phacelle phacelle;

        public Erosion() {
            this(135, 12, 0.7F, 0.7F, 0.5F, 0.5F);
        }
        
        public Erosion(int dropletsPerChunk, int dropletsLifetime, float dropletVolume, float dropletVelocity, float erosionRate, float depositeRate) {
        	this.dropletsPerChunk = dropletsPerChunk;
        	this.dropletLifetime = dropletsLifetime;
        	this.dropletVolume = dropletVolume;
        	this.dropletVelocity = dropletVelocity;
        	this.erosionRate = erosionRate;
        	this.depositeRate = depositeRate;
        }
        
        public boolean isPhacelle() {
            return this.phacelle != null;
        }

        public Erosion copy() {
            var copy = new Erosion(this.dropletsPerChunk, this.dropletLifetime, this.dropletVolume, this.dropletVelocity, this.erosionRate, this.depositeRate);
            if (this.phacelle != null) copy.phacelle = this.phacelle.copy();
            return copy;
        }
    }

    public static class Phacelle {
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

        public Phacelle() {
            this(0.233F, 81.0F, 0.2F, 8, 0.636F, 0.254F, 1.918F, 0.5F, 0.0F,
                0.529F, 1.559F, 0.760F, 100.0F, 50.0F);
        }

        public Phacelle(float scale, float strengthMultiplier, float gullySharpness, int octaves, float lacunarity, float gain,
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

        public Phacelle copy() {
            return new Phacelle(this.scale, this.strengthMultiplier, this.gullySharpness, this.octaves, this.lacunarity,
                this.gain, this.phacelleScale, this.phacelleOffset, this.phacelleNormalization, this.slopeOnset,
                this.slopeOnsetLength, this.slopeOnsetPower, this.roundingMin, this.roundingMax);
        }
    }
    
    public static class Smoothing {
    	public static final Codec<Smoothing> CODEC = RecordCodecBuilder.create(instance -> instance.group(
    		Codec.INT.fieldOf("iterations").forGetter((o) -> o.iterations),
    		Codec.FLOAT.fieldOf("smoothingRadius").forGetter((o) -> o.smoothingRadius),
    		Codec.FLOAT.fieldOf("smoothingRate").forGetter((o) -> o.smoothingRate)    		
    	).apply(instance, Smoothing::new));
    	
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
