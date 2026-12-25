package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

public record SurfaceSettings(Erosion erosion) {
	public static final float DEFAULT_SCREE_VALUE = 0.55F;
	public static final Codec<SurfaceSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Erosion.CODEC.fieldOf("erosion").forGetter(SurfaceSettings::erosion)
	).apply(instance, SurfaceSettings::new));
	
    public SurfaceSettings copy() {
    	return new SurfaceSettings(this.erosion.copy());
    }
    
    public static class Erosion {
        /** Maps the heightmap's normalized [0, 1] elevation onto the signed terrain signal [-1, 1]. */
        public static float toSignedHeight(float normalizedHeight) {
            return normalizedHeight * 2.0F - 1.0F;
        }

        /** Maps legacy 0..255 height controls into the same signed terrain-height domain. */
        public static float toSignedThreshold(int encodedHeight) {
            return toSignedHeight(encodedHeight / 255.0F);
        }

    	public static final Codec<Erosion> CODEC = RecordCodecBuilder.create(instance -> instance.group(
    		Codec.INT.fieldOf("rockVariance").forGetter((o) -> o.rockVariance),
    		Codec.INT.fieldOf("rockMin").forGetter((o) -> o.rockMin),
    		Codec.INT.fieldOf("dirtVariance").forGetter((o) -> o.dirtVariance),
    		Codec.INT.fieldOf("dirtMin").forGetter((o) -> o.dirtMin),
    		Codec.FLOAT.fieldOf("rockSteepness").forGetter((o) -> o.rockSteepness),
    		Codec.FLOAT.fieldOf("dirtSteepness").forGetter((o) -> o.dirtSteepness),
    		Codec.FLOAT.fieldOf("screeSteepness").forGetter((o) -> o.screeSteepness),
    		Codec.floatRange(0.0F, 1.0F).optionalFieldOf("screeValue", DEFAULT_SCREE_VALUE).forGetter((o) -> o.screeValue)
    	).apply(instance, Erosion::new));
    	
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

        public Erosion(int rockVariance, int rockMin, int dirtVariance, int dirtMin, float rockSteepness, float dirtSteepness, float screeSteepness, float screeValue) {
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
