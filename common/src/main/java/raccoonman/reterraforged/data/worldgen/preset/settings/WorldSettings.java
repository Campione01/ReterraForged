package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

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
    	public static final Codec<ControlPoints> CODEC = RecordCodecBuilder.create(instance -> instance.group(
        	Codec.FLOAT.optionalFieldOf("islandInland", IslandPopulator.DEFAULT_INLAND_POINT).forGetter((o) -> o.islandInland),
        	Codec.FLOAT.optionalFieldOf("islandCoast", IslandPopulator.DEFAULT_COAST_POINT).forGetter((o) -> o.islandCoast),
    		Codec.FLOAT.fieldOf("deepOcean").forGetter((o) -> o.deepOcean),
    		Codec.FLOAT.fieldOf("shallowOcean").forGetter((o) -> o.shallowOcean),
    		Codec.FLOAT.fieldOf("beach").forGetter((o) -> o.beach),
    		Codec.FLOAT.fieldOf("coast").forGetter((o) -> o.coast),
    		Codec.FLOAT.fieldOf("inland").forGetter((o) -> o.inland)
        ).apply(instance, ControlPoints::new));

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
        
        /** The least way from the shallow ocean to the coast. Without one the heights between them are no numbers. */
        public static final float LEAST_SHORE = 0.001F;

        /** Gives points that leave no way from the shallow ocean to the coast the least one, in their order. Other points stay as they are. */
        public void keepShore() {
            if (this.coast > this.shallowOcean && this.inland > this.shallowOcean) return;
            this.coast = Math.clamp(Math.max(this.coast, this.shallowOcean + LEAST_SHORE), LEAST_SHORE, 1.0F);
            this.shallowOcean = Math.min(this.shallowOcean, this.coast - LEAST_SHORE);
            this.deepOcean = Math.min(this.deepOcean, this.shallowOcean);
            this.beach = Math.clamp(this.beach, this.shallowOcean, this.coast);
            this.inland = Math.max(this.inland, this.coast);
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
        private static final MapCodec<Properties> GROUND = Codec.mapPair(BASE_CODEC, Codec.mapPair(SEABED_MODE, SHORE_PROFILE)).xmap((pair) -> {
            Properties properties = pair.getFirst();
            properties.seabedMode = pair.getSecond().getFirst();
            properties.shoreProfile = pair.getSecond().getSecond();
            return properties;
        }, (properties) -> Pair.of(properties, Pair.of(properties.seabedMode, properties.shoreProfile)));
        private static final MapCodec<Pair<Integer, Integer>> HEIGHTS = Codec.mapPair(
            PresetCodecs.omittedAtDefault(WorldHeight.SECTIONS, WorldHeight.AIR_SECTIONS, 0),
            PresetCodecs.omittedAtDefault(WorldHeight.REFERENCE_HEIGHT, WorldHeight.REFERENCE, 0));
        public static final Codec<Properties> CODEC = Codec.mapPair(GROUND, HEIGHTS).xmap(pair -> {
                Properties properties = pair.getFirst();
                properties.airSections = pair.getSecond().getFirst();
                properties.heightReference = pair.getSecond().getSecond();
                return properties;
            }, properties -> Pair.of(properties, Pair.of(properties.airSections, properties.heightReference))).codec().validate(WorldHeight::validate);

        public SpawnType spawnType;
        public int worldHeight;
        public int airSections;
        public int heightReference;
        // The preset owns the recipes. Only a new-world edit consults them to size the air.
        transient TerrainSettings heightTerrain;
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

		/** The deepest sea ends this many blocks above the floor of the world. */
		private static final int OCEAN_MARGIN = 10;

		/** The greatest depth of the sea this world has room for, in blocks. */
		public int maximumOceanDepth() {
			return Math.clamp((long) this.worldDepth + this.seaLevel - OCEAN_MARGIN, 0, Integer.MAX_VALUE);
		}

		/** The depth of the sea in blocks as far as the world has room for it. Only a world with {@link WorldRules#OCEAN_DEPTH} is made with it. */
		public int effectiveOceanDepth() {
			return Math.clamp(this.oceanDepth, 0, this.maximumOceanDepth());
		}

		public int effectiveLavaLevel() {
			long level = (long) this.seaLevel - this.effectiveOceanDepth() - 5L;
			return Math.clamp(level, Integer.MIN_VALUE, this.lavaLevel);
		}

        public Properties copy() {
            Properties copy = new Properties(this.spawnType, this.worldHeight, this.worldDepth, this.seaLevel, this.oceanDepth, this.lavaLevel, this.spawnX, this.spawnZ, this.shoreDepth);
            copy.seabedMode = this.seabedMode;
            copy.airSections = this.airSections;
            copy.heightReference = this.heightReference;
            copy.heightTerrain = this.heightTerrain;
            copy.shoreProfile = this.shoreProfile;
            return copy;
        }
        
        @Deprecated
        public int terrainScaler() {
			return Math.min(WorldHeight.reference(this), WorldHeight.TERRAIN_UNITS);
        }
    }
}
