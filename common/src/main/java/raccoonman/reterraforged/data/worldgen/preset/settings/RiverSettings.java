package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

public class RiverSettings {
	private static final MapCodec<Boolean> RILLS_ENABLED = MapCodec.of(
		Codec.BOOL.optionalFieldOf("rillsEnabled", true),
		PresetCodecs.strictOptionalField(Codec.BOOL, "rillsEnabled", true)
	);

	private static final MapCodec<HydrologyMode> HYDROLOGY_MODE = MapCodec.of(
		HydrologyMode.CODEC.optionalFieldOf("hydrologyMode", HydrologyMode.FLAT),
		PresetCodecs.strictOptionalField(HydrologyMode.CODEC, "hydrologyMode", HydrologyMode.FLAT)
	);

	// Preserve the original field group and its JSON field order.
	private static final MapCodec<RiverSettings> BASE_CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.INT.fieldOf("seedOffset").forGetter((o) -> o.seedOffset),
		Codec.INT.fieldOf("riverCount").forGetter((o) -> o.riverCount),
		River.CODEC.fieldOf("mainRivers").forGetter((o) -> o.mainRivers),
		River.CODEC.fieldOf("branchRivers").forGetter((o) -> o.branchRivers),
		Lake.CODEC.fieldOf("lakes").forGetter((o) -> o.lakes),
		Wetland.CODEC.fieldOf("wetlands").forGetter((o) -> o.wetlands)
	).apply(instance, RiverSettings::new));

	public static final Codec<RiverSettings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		BASE_CODEC.forGetter(settings -> settings),
		HYDROLOGY_MODE.forGetter((o) -> o.hydrologyMode),
		RILLS_ENABLED.forGetter((o) -> o.rillsEnabled),
		WaterfallSettings.FIELD.forGetter(o -> o.waterfalls),
		PresetCodecs.offByDefault("flowPushesSwimmers").forGetter(o -> o.flowPushesSwimmers),
		PresetCodecs.offByDefault("quietFlowParticles").forGetter(o -> o.quietFlowParticles)
	).apply(instance, (settings, mode, rillsEnabled, waterfalls, flowPushesSwimmers, quietFlowParticles) -> {
		settings.hydrologyMode = mode;
		settings.rillsEnabled = rillsEnabled;
		settings.waterfalls = waterfalls;
		settings.flowPushesSwimmers = flowPushesSwimmers;
		settings.quietFlowParticles = quietFlowParticles;
		return settings;
	}));
	
    public int seedOffset;
    public int riverCount;
    public River mainRivers;
    public River branchRivers;
    public Lake lakes;
    public Wetland wetlands;
    public HydrologyMode hydrologyMode;
    public boolean rillsEnabled = true;
    public WaterfallSettings waterfalls = new WaterfallSettings();
    public boolean flowPushesSwimmers;
    public boolean quietFlowParticles;
    
    public RiverSettings(int seedOffset, int riverCount, River mainRivers, River branchRivers, Lake lakes, Wetland wetlands) {
        this(seedOffset, riverCount, mainRivers, branchRivers, lakes, wetlands, HydrologyMode.FLAT);
    }

    public RiverSettings(int seedOffset, int riverCount, River mainRivers, River branchRivers, Lake lakes, Wetland wetlands, HydrologyMode hydrologyMode) {
        this.seedOffset = seedOffset;
        this.riverCount = riverCount;
        this.mainRivers = mainRivers;
        this.branchRivers = branchRivers;
        this.lakes = lakes;
        this.wetlands = wetlands;
        this.hydrologyMode = hydrologyMode;
    }
    
    public RiverSettings copy() {
        var copy = new RiverSettings(this.seedOffset, this.riverCount, this.mainRivers.copy(), this.branchRivers.copy(), this.lakes.copy(), this.wetlands.copy(), this.hydrologyMode);
        copy.rillsEnabled = this.rillsEnabled;
        copy.waterfalls = this.waterfalls.copy();
        copy.flowPushesSwimmers = this.flowPushesSwimmers;
        copy.quietFlowParticles = this.quietFlowParticles;
        return copy;
    }

    public static class River {
    	public static final Codec<River> CODEC = RecordCodecBuilder.create(instance -> instance.group(
    		Codec.INT.fieldOf("bedDepth").forGetter((o) -> o.bedDepth),
    		Codec.INT.fieldOf("minBankHeight").forGetter((o) -> o.minBankHeight),
    		Codec.INT.fieldOf("maxBankHeight").forGetter((o) -> o.maxBankHeight),
    		Codec.INT.fieldOf("bankWidth").forGetter((o) -> o.bankWidth),
    		Codec.INT.fieldOf("bedWidth").forGetter((o) -> o.bedWidth),
    		Codec.FLOAT.fieldOf("fade").forGetter((o) -> o.fade)
    	).apply(instance, River::new));
    	
        public int bedDepth;
        public int minBankHeight;
        public int maxBankHeight;
        public int bedWidth;
        public int bankWidth;
        public float fade;
        
        public River(int bedDepth, int minBankHeight, int maxBankHeight, int bankWidth, int bedWidth, float fade) {
            this.bedDepth = bedDepth;
            this.minBankHeight = minBankHeight;
            this.maxBankHeight = maxBankHeight;
            this.bankWidth = bankWidth;
            this.bedWidth = bedWidth;
            this.fade = fade;
        }
        
        public River copy() {
        	return new River(this.bedDepth, this.minBankHeight, this.maxBankHeight, this.bankWidth, this.bedWidth, this.fade);
        }
    }
    
    public static class Lake {
    	public static final Codec<Lake> CODEC = RecordCodecBuilder.create(instance -> instance.group(
    		Codec.FLOAT.fieldOf("chance").forGetter((o) -> o.chance),
    		Codec.FLOAT.fieldOf("minStartDistance").forGetter((o) -> o.minStartDistance),
    		Codec.FLOAT.fieldOf("maxStartDistance").forGetter((o) -> o.maxStartDistance),
    		Codec.INT.fieldOf("depth").forGetter((o) -> o.depth),
    		Codec.INT.fieldOf("sizeMin").forGetter((o) -> o.sizeMin),
    		Codec.INT.fieldOf("sizeMax").forGetter((o) -> o.sizeMax),
    		Codec.INT.fieldOf("minBankHeight").forGetter((o) -> o.minBankHeight),
    		Codec.INT.fieldOf("maxBankHeight").forGetter((o) -> o.maxBankHeight)
    	).apply(instance, Lake::new));

        public float chance;
        public float minStartDistance;
        public float maxStartDistance;
        public int depth;
        public int sizeMin;
        public int sizeMax;
        public int minBankHeight;
        public int maxBankHeight;
        
        public Lake(float chance, float minStartDistance, float maxStartDistance, int depth, int sizeMin, int sizeMax, int minBankHeight, int maxBankHeight) {
        	this.chance = chance;
        	this.minStartDistance = minStartDistance;
        	this.maxStartDistance = maxStartDistance;
        	this.depth = depth;
        	this.sizeMin= sizeMin;
        	this.sizeMax = sizeMax;
        	this.minBankHeight = minBankHeight;
        	this.maxBankHeight = maxBankHeight;
        }
        
        public Lake copy() {
        	return new Lake(this.chance, this.minStartDistance, this.maxStartDistance, this.depth, this.sizeMin, this.sizeMax, this.minBankHeight, this.maxBankHeight);
        }
    }
    
    public static class Wetland {
    	public static final Codec<Wetland> CODEC = RecordCodecBuilder.create(instance -> instance.group(
    		Codec.FLOAT.fieldOf("chance").forGetter((o) -> o.chance),
    		Codec.INT.fieldOf("sizeMin").forGetter((o) -> o.sizeMin),
    		Codec.INT.fieldOf("sizeMax").forGetter((o) -> o.sizeMax)
    	).apply(instance, Wetland::new));
    	
        public float chance;
        public int sizeMin;
        public int sizeMax;
        
        public Wetland(float chance, int sizeMin, int sizeMax) {
        	this.chance = chance;
        	this.sizeMin = sizeMin;
        	this.sizeMax = sizeMax;
        }
        
        public Wetland copy() {
        	return new Wetland(this.chance, this.sizeMin, this.sizeMax);
        }
    }
}
