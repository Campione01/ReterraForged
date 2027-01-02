package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeTrials;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

public class Levels {
    public int worldHeight;
    public float unit;
    public int waterY;
    private int groundY;
    public int groundLevel;
    public int waterLevel;
    public float ground;
    public float water;
    private float elevationRange;
    
	public final boolean coastByWaterLine;
	public final BiomeTrials biomeRules;
	/** The local filter needs the whole pre-composition valley mask, including cuts without a landform. */
	public final boolean protectValleySides;
	public final boolean riverFaceCover;
	public final boolean riverIceEdge;
	public final boolean bankSoilDepth;
	public final boolean barFront;
	public final boolean beachTurf;
	public final boolean coastalColumns;
	public final boolean bankProfiles;
	public final boolean craterFloor;
	public final boolean waterfalls;

	public Levels(Preset preset) {
		this(preset.world().properties.terrainScaler(), preset.world().properties.seaLevel,
			preset.rulesVersion() >= WorldRules.COAST_BY_WATER_LINE, preset.filters().erosion.isPhacelle(), BiomeTrials.of(preset),
			preset.rulesVersion(), preset.rulesVersion() >= WorldRules.BEACH_TURF && !preset.managesBiomes(), preset.waterfallsEnabled());
	}

	public Levels(int height, int seaLevel) {
		this(height, seaLevel, false, false, BiomeTrials.NONE, WorldRules.ORIGINAL, false, false);
	}

	private Levels(int height, int seaLevel, boolean coastByWaterLine, boolean protectValleySides, BiomeTrials biomeRules,
			int rules, boolean beachTurf, boolean waterfalls) {
		this.waterfalls = waterfalls;
		this.beachTurf = beachTurf;
		this.coastalColumns = rules >= WorldRules.COASTAL_COLUMNS;
		this.bankProfiles = rules >= WorldRules.BANK_PROFILES;
		this.craterFloor = rules >= WorldRules.CRATER_FLOOR;
		this.riverFaceCover = rules >= WorldRules.RIVER_FACE_COVER;
		this.riverIceEdge = rules >= WorldRules.RIVER_ICE_EDGE;
		this.bankSoilDepth = rules >= WorldRules.BANK_SOIL_DEPTH;
		this.barFront = rules >= WorldRules.BAR_FRONT;
		this.biomeRules = biomeRules;
		this.protectValleySides = protectValleySides;
		this.coastByWaterLine = coastByWaterLine;
        this.worldHeight = Math.max(1, height);
        this.unit = NoiseUtil.div(1, this.worldHeight);
        this.waterLevel = seaLevel;
        this.groundLevel = this.waterLevel + 1;
        this.waterY = Math.min(this.waterLevel - 1, this.worldHeight);
        this.groundY = Math.min(this.groundLevel - 1, this.worldHeight);
        this.ground = NoiseUtil.div(this.groundY, this.worldHeight);
        this.water = NoiseUtil.div(this.waterY, this.worldHeight);
        this.elevationRange = 1.0F - this.water;
    }
    
    public int scale(float value) {
//        if (value >= 1.0F) {
//            return this.worldHeight - 1;
//        }
        return (int) (value * this.worldHeight);
    }
    
    public float elevation(float value) {
        if (value <= this.water) {
            return 0.0F;
        }
        return (value - this.water) / this.elevationRange;
    }
    
    public float elevation(int y) {
        if (y <= this.waterY) {
            return 0.0F;
        }
        return this.scale(y - this.waterY) / this.elevationRange;
    }
    
    public float scale(int level) {
        return NoiseUtil.div(level, this.worldHeight);
    }
    
    public float water(int amount) {
        return NoiseUtil.div(this.waterY + amount, this.worldHeight);
    }
    
    public float ground(int amount) {
        return NoiseUtil.div(this.groundY + amount, this.worldHeight);
    }
}
