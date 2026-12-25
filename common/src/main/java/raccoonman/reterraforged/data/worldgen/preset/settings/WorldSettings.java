package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.world.level.dimension.DimensionType;
import raccoonman.reterraforged.world.worldgen.cell.continent.IslandPopulator;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;

public class WorldSettings {
	public static final Codec<WorldSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Continent.CODEC.fieldOf("continent").forGetter((o) -> o.continent),
		ControlPoints.CODEC.fieldOf("controlPoints").forGetter((o) -> o.controlPoints),
		Properties.CODEC.fieldOf("properties").forGetter((o) -> o.properties)
	).apply(instance, WorldSettings::new));
	
    public Continent continent;
    public ControlPoints controlPoints;
    public Properties properties;
    
    public WorldSettings(Continent continent, ControlPoints controlPoints, Properties properties) {
        this.continent = continent;
        this.controlPoints = controlPoints;
        this.properties = properties;
    }
    
    public WorldSettings copy() {
    	return new WorldSettings(this.continent.copy(), this.controlPoints.copy(), this.properties.copy());
    }
    
    public static class Continent {
    	public static final Codec<Continent> CODEC = RecordCodecBuilder.create(instance -> instance.group(
    		ContinentType.CODEC.fieldOf("continentType").forGetter((o) -> o.continentType),
    		DistanceFunction.CODEC.optionalFieldOf("continentShape", DistanceFunction.EUCLIDEAN).forGetter((o) -> o.continentShape),
    		Codec.INT.fieldOf("continentScale").forGetter((o) -> o.continentScale),
    		Codec.FLOAT.fieldOf("continentJitter").forGetter((o) -> o.continentJitter),
    		Codec.FLOAT.optionalFieldOf("continentSkipping", 0.25F).forGetter((o) -> o.continentSkipping),
    		Codec.FLOAT.optionalFieldOf("continentSizeVariance", 0.25F).forGetter((o) -> o.continentSizeVariance),
    		Codec.INT.optionalFieldOf("continentNoiseOctaves", 5).forGetter((o) -> o.continentNoiseOctaves),
    		Codec.FLOAT.optionalFieldOf("continentNoiseGain", 0.26F).forGetter((o) -> o.continentNoiseGain),
    		Codec.FLOAT.optionalFieldOf("continentNoiseLacunarity", 4.33F).forGetter((o) -> o.continentNoiseLacunarity)
    	).apply(instance, Continent::new));
    	
        public ContinentType continentType;
        public DistanceFunction continentShape;
        public int continentScale;
        public float continentJitter;
        public float continentSkipping;
        public float continentSizeVariance;
        public int continentNoiseOctaves;
        public float continentNoiseGain;
        public float continentNoiseLacunarity;
        
        public Continent(ContinentType continentType, DistanceFunction continentShape, int continentScale, float continentJitter, float continentSkipping, float continentSizeVariance, int continentNoiseOctaves, float continentNoiseGain, float continentNoiseLacunarity) {
            this.continentType = continentType;
            this.continentShape = continentShape;
            this.continentScale = continentScale;
            this.continentJitter = continentJitter;
            this.continentSkipping = continentSkipping;
            this.continentSizeVariance = continentSizeVariance;
            this.continentNoiseOctaves = continentNoiseOctaves;
            this.continentNoiseGain = continentNoiseGain;
            this.continentNoiseLacunarity = continentNoiseLacunarity;
        }
        
        public Continent copy() {
        	return new Continent(this.continentType, this.continentShape, this.continentScale, this.continentJitter, this.continentSkipping, this.continentSizeVariance, this.continentNoiseOctaves, this.continentNoiseGain, this.continentNoiseLacunarity);
        }
    }
    
    public static class ControlPoints {
    	private static final Codec<ControlPoints> BASE_CODEC = RecordCodecBuilder.create(instance -> instance.group(
        	Codec.FLOAT.optionalFieldOf("islandInland", IslandPopulator.DEFAULT_INLAND_POINT).forGetter((ControlPoints o) -> o.islandInland),
        	Codec.FLOAT.optionalFieldOf("islandCoast", IslandPopulator.DEFAULT_COAST_POINT).forGetter((ControlPoints o) -> o.islandCoast),
    		Codec.FLOAT.fieldOf("deepOcean").forGetter((ControlPoints o) -> o.deepOcean),
    		Codec.FLOAT.fieldOf("shallowOcean").forGetter((ControlPoints o) -> o.shallowOcean),
    		Codec.FLOAT.fieldOf("beach").forGetter((ControlPoints o) -> o.beach),
    		Codec.FLOAT.fieldOf("coast").forGetter((ControlPoints o) -> o.coast),
    		Codec.FLOAT.fieldOf("inland").forGetter((ControlPoints o) -> o.inland)
        ).apply(instance, ControlPoints::new));
    	public static final Codec<ControlPoints> CODEC = BASE_CODEC.flatXmap(ControlPoints::validate, ControlPoints::validate);

    	public float islandInland;
    	public float islandCoast;
        public float deepOcean;
        public float shallowOcean;
        public float beach;
        public float coast;
        public float inland;
        
        public ControlPoints(float islandInland, float islandCoast, float deepOcean, float shallowOcean, float beach, float coast, float inland) {
        	this.islandInland = islandInland;
        	this.islandCoast = islandCoast;
            this.deepOcean = deepOcean;
            this.shallowOcean = shallowOcean;
            this.beach = beach;
            this.coast = coast;
            this.inland = inland;
        }
        
        private static DataResult<ControlPoints> validate(ControlPoints points) {
            float[] values = { points.deepOcean, points.shallowOcean, points.beach, points.coast, points.inland };
            for (float value : values) {
                if (!Float.isFinite(value)) {
                    return DataResult.error(() -> "world control points must be finite");
                }
            }
            if (!Float.isFinite(points.islandInland) || !Float.isFinite(points.islandCoast)) {
                return DataResult.error(() -> "island control points must be finite");
            }
            if (!(points.inland > points.deepOcean)) {
                return DataResult.error(() -> "world control points must span a positive range from deepOcean through inland");
            }
            return DataResult.success(points);
        }

        public void requireValid() {
            validate(this).error().ifPresent(error -> {
                throw new IllegalArgumentException(error.message());
            });
        }

        public float coastMarker() {
        	return this.coast + (this.inland - this.coast) / 2.0F;
        }
        
        public ControlPoints copy() {
        	return new ControlPoints(this.islandInland, this.islandCoast, this.deepOcean, this.shallowOcean, this.beach, this.coast, this.inland);
        }
    }
    
    public static class Properties {
    	public static final int DEFAULT_OCEAN_DEPTH = 64;
        private static final SeabedMode DEFAULT_SEABED_MODE = SeabedMode.UNCLAMPED;
        private static final ShoreProfileMode DEFAULT_SHORE_PROFILE = ShoreProfileMode.COASTAL;
    	
    	private static final MapCodec<Properties> FIELDS = RecordCodecBuilder.mapCodec(instance -> instance.group(
    		SpawnType.CODEC.fieldOf("spawnType").forGetter((o) -> o.spawnType),
    		Codec.INT.fieldOf("worldHeight").forGetter((o) -> o.worldHeight),
    		Codec.INT.optionalFieldOf("worldDepth", 64).forGetter((o) -> o.worldDepth),
    		Codec.INT.fieldOf("seaLevel").forGetter((o) -> o.seaLevel),
    		Codec.INT.optionalFieldOf("oceanDepth", DEFAULT_OCEAN_DEPTH).forGetter((o) -> o.oceanDepth),
    		Codec.INT.optionalFieldOf("lavaLevel", -54).forGetter((o) -> o.lavaLevel)
    	).apply(instance, Properties::new));
    	// The spawn coordinates sit outside the group above: the field order of a record codec depends on its arity, and
    	// presets without a selected spawn must keep their exact JSON.
    	private static final MapCodec<Pair<Integer, Integer>> SPAWN = Codec.mapPair(
    		Codec.INT.optionalFieldOf("spawnX", 0),
    		Codec.INT.optionalFieldOf("spawnZ", 0)
    	);
        // Keep the original field order and preserve the depth value even while its profile is inactive.
        private static final MapCodec<Integer> SHORE = Codec.INT.optionalFieldOf("shoreDepth", 0);
    	private static final MapCodec<Properties> BASE_CODEC = Codec.mapPair(Codec.mapPair(FIELDS, SPAWN), SHORE).xmap((pair) -> {
            Properties properties = pair.getFirst().getFirst();
            properties.spawnX = pair.getFirst().getSecond().getFirst();
            properties.spawnZ = pair.getFirst().getSecond().getSecond();
            properties.shoreDepth = pair.getSecond();
            return properties;
        }, (properties) -> Pair.of(Pair.of(properties, Pair.of(properties.spawnX, properties.spawnZ)), properties.shoreDepth));
        private static final MapCodec<SeabedMode> SEABED_MODE = MapCodec.of(
            SeabedMode.CODEC.optionalFieldOf("seabedMode", DEFAULT_SEABED_MODE),
            PresetCodecs.strictOptionalField(SeabedMode.CODEC, "seabedMode", DEFAULT_SEABED_MODE)
        );
        private static final MapCodec<ShoreProfileMode> SHORE_PROFILE = MapCodec.of(
            ShoreProfileMode.CODEC.optionalFieldOf("shoreProfile", DEFAULT_SHORE_PROFILE),
            PresetCodecs.strictOptionalField(ShoreProfileMode.CODEC, "shoreProfile", DEFAULT_SHORE_PROFILE)
        );
        private static final MapCodec<Properties> CODEC_FIELDS = Codec.mapPair(BASE_CODEC, Codec.mapPair(SEABED_MODE, SHORE_PROFILE)).xmap((pair) -> {
            Properties properties = pair.getFirst();
            properties.seabedMode = pair.getSecond().getFirst();
            properties.shoreProfile = pair.getSecond().getSecond();
            return properties;
        }, (properties) -> Pair.of(properties, Pair.of(properties.seabedMode, properties.shoreProfile)));
        public static final Codec<Properties> CODEC = CODEC_FIELDS.codec().flatXmap(Properties::validate, Properties::validate);

        public SpawnType spawnType;
        public int worldHeight;
        public int worldDepth;
        public int seaLevel;
        public int oceanDepth;
        public int lavaLevel;
        public int spawnX;
        public int spawnZ;
        public SeabedMode seabedMode = DEFAULT_SEABED_MODE;
        public ShoreProfileMode shoreProfile = DEFAULT_SHORE_PROFILE;
        // Blocks of shallow water reshaped by the legacy depth profile. Zero disables that remap.
        public int shoreDepth;

        public Properties(SpawnType spawnType, int worldHeight, int worldDepth, int seaLevel, int lavaLevel) {
        	this(spawnType, worldHeight, worldDepth, seaLevel, DEFAULT_OCEAN_DEPTH, lavaLevel);
        }

        public Properties(SpawnType spawnType, int worldHeight, int worldDepth, int seaLevel, int oceanDepth, int lavaLevel) {
        	this(spawnType, worldHeight, worldDepth, seaLevel, oceanDepth, lavaLevel, 0, 0);
        }

        public Properties(SpawnType spawnType, int worldHeight, int worldDepth, int seaLevel, int oceanDepth, int lavaLevel, int spawnX, int spawnZ) {
        	this(spawnType, worldHeight, worldDepth, seaLevel, oceanDepth, lavaLevel, spawnX, spawnZ, 0);
        }

        public Properties(SpawnType spawnType, int worldHeight, int worldDepth, int seaLevel, int oceanDepth, int lavaLevel, int spawnX, int spawnZ, int shoreDepth) {
        	this.spawnType = spawnType;
        	this.worldHeight = worldHeight;
        	this.worldDepth = worldDepth;
        	this.seaLevel = seaLevel;
        	this.oceanDepth = oceanDepth;
        	this.lavaLevel = lavaLevel;
        	this.spawnX = spawnX;
        	this.spawnZ = spawnZ;
        	this.shoreDepth = shoreDepth;
        }

        private static final int OCEAN_MARGIN = 10;

        // In columns shorter than two margins, preserve the floor margin first.
        public int minimumOceanDepth() {
            return Math.min(OCEAN_MARGIN, maximumOceanDepth());
        }

        public int maximumOceanDepth() {
            return maximumOceanDepth(this.worldDepth, this.seaLevel);
        }

        public int effectiveOceanDepth() {
            return Math.clamp(this.oceanDepth, minimumOceanDepth(), maximumOceanDepth());
        }

        /** Ocean-only lava boundary, leaving five blocks below the configured bed. */
        public int effectiveLavaLevel() {
            long level = (long) this.seaLevel - this.effectiveOceanDepth() - 5L;
            return Math.clamp(level, Integer.MIN_VALUE, this.lavaLevel);
        }

        public static int maximumOceanDepth(int worldDepth, int seaLevel) {
            return Math.clamp((long) worldDepth + seaLevel - OCEAN_MARGIN, 0, Integer.MAX_VALUE);
        }

        private static DataResult<Properties> validate(Properties properties) {
            long minY = -(long) properties.worldDepth;
            long maxYExclusive = properties.worldHeight;
            long dimensionHeight = (long) properties.worldDepth + properties.worldHeight;
            if (properties.worldDepth < 0 || properties.worldHeight < DimensionType.MIN_HEIGHT
                || minY < DimensionType.MIN_Y || maxYExclusive > (long) DimensionType.MAX_Y + 1L
                || dimensionHeight < DimensionType.MIN_HEIGHT || dimensionHeight > DimensionType.Y_SIZE
                || dimensionHeight % 16L != 0L || Math.floorMod(minY, 16L) != 0L
                || properties.seaLevel < minY || properties.seaLevel > maxYExclusive) {
                return DataResult.error(() -> "worldDepth, worldHeight, and seaLevel must describe a legal Minecraft dimension: "
                    + "worldDepth=" + properties.worldDepth + ", worldHeight=" + properties.worldHeight
                    + ", seaLevel=" + properties.seaLevel);
            }
            int maximum = properties.maximumOceanDepth();
            if (properties.oceanDepth < 0 || properties.oceanDepth > maximum) {
                return DataResult.error(() -> "oceanDepth must be between 0 and " + maximum
                    + " for worldDepth=" + properties.worldDepth + " and seaLevel=" + properties.seaLevel
                    + ", got " + properties.oceanDepth);
            }
            // The editor may still send a non-negative value below the surface margin.
            // Canonicalize it on both encode and decode without mutating the caller's preset.
            if (properties.oceanDepth < properties.minimumOceanDepth()) {
                Properties bounded = properties.copy();
                bounded.oceanDepth = properties.minimumOceanDepth();
                return DataResult.success(bounded);
            }
            return DataResult.success(properties);
        }

        public Properties copy() {
            Properties copy = new Properties(this.spawnType, this.worldHeight, this.worldDepth, this.seaLevel, this.oceanDepth, this.lavaLevel, this.spawnX, this.spawnZ, this.shoreDepth);
            copy.seabedMode = this.seabedMode;
            copy.shoreProfile = this.shoreProfile;
            return copy;
        }
        
        @Deprecated
        public int terrainScaler() {
        	return Math.min(this.worldHeight, 256);
        }
    }
}
