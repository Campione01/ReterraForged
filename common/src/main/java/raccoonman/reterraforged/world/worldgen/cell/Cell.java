package raccoonman.reterraforged.world.worldgen.cell;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.concurrent.Resource;
import raccoonman.reterraforged.concurrent.SimpleResource;
import raccoonman.reterraforged.concurrent.pool.ThreadLocalPool;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.fakewater.FakeWaterBiomeTarget;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;

public class Cell {
    /** Only height and terrain classification are consumed for the coastal profile's original surface. */
    public static final class GeometrySample extends Cell {}

    /** Keeps island shoreline terrain available to the biome sampler. */
    public static final class BiomeSample extends Cell {}

    /** Only the landform survives this point read, so the final dry bluff need not be shaped. */
    public static final class LandformSample extends Cell {}

    /** Scratch for one water plan. A packed tile fills only height, terrain and the planner's fluvial fields. */
    public static final class WaterSample extends Cell {}
    private static final Cell DEFAULTS = new Cell();
    private static final Cell EMPTY = new Cell() {

    	@Override
        public boolean isAbsent() {
            return true;
        }
    };
    private static final ThreadLocalPool<Cell> POOL = new ThreadLocalPool<>(32, Cell::new, Cell::reset);
    public static final ThreadLocal<Resource<Cell>> LOCAL = ThreadLocal.withInitial(() -> {
        return new SimpleResource<>(new Cell(), Cell::reset);
    });
    public float height;
    // Raw negative deep floor, held out of the tile height filters.
    public float seabedHeight;
    // Positive ENHANCED relief on the continental shelf, kept when reshaping the underlying bed.
    public float coastalIslandRelief;
    public float heightErosion;
    public float sediment;
    public float gradient;
    public float regionMoisture;
    public float regionTemperature;
    public float continentId;
    public float continentEdge;
    // The advanced continent selector before the bay remap. Other continent types use continentEdge.
    public float continentEdgeBeforeBay = Float.NaN;
    public float continentDistance;
    public float terrainRegionId;
    public float terrainRegionEdge;
    public float terrainRegionCenterX;
    public float terrainRegionCenterZ;
    public float biomeRegionId;
    public float biomeRegionEdge;
    public float macroBiomeId;
    public float riverMask;
    public int continentX;
    public int continentZ;
    public int continentCellX;
    public int continentCellZ;
    public boolean erosionMask;
    public Terrain terrain;
    public BiomeType biome;
    public float erosion;
    public float weirdness;
    public float temperature;
    public float moisture;
    public FakeWaterBiomeTarget fakeWaterBiome;
    
    @Deprecated(forRemoval = true)
    public float beachNoise;

    // REALISTIC hydrology, written only by a FluvialOverlay. The landform is a FluvialLandform value; the water level is in
    // the units of height (0 = no water surface).
    public byte fluvialLandform;
    public float fluvialWaterLevel;
    public byte fluvialTerraceLevel;
    public boolean fluvialGorgeWall;
    // A creek keeps the gradient of the hillside. Other dressed banks measure down to the water surface.
    public float fluvialBankBaseHeight = Float.NaN;
    public float fluvialBankBaseGradient;
    // A lake cell far enough inside its lake to take the river climate (FluvialMarks.afterClimate).
    public boolean fluvialRiverClimate;
    // New land of a delta, or an arm of it too narrow for the river biome: wetland whatever climate makes of it (FluvialMarks.afterClimate).
    public boolean fluvialWetland;
    // Grain, place, band and strength of a column at a river, see ColumnClass. 0 without a river table.
    public short fluvialClass;
    /** Surface decisions from the owning landmass. A reach is local to this column and is never saved. */
    public static final byte RIVER_SURFACE = 1, MOUTH_WATER = 2, CREEK_SIDE = 4, RIVER_PLANTS = 8, BLUFF = 16;
    public byte fluvialFlags;
    public short fluvialReach;
    /** On wet channels WetBed shares the five dry-bank bits and the top three flag bits. */
    public byte fluvialGrowth;
    // The exact bed and water top of a narrow overlay channel, sampled at its block coordinates.
    // Height retains the baseline terrain used by the coarse density and climate samplers.
    public @Nullable RillPlan.Column fluvialRill;
    public @Nullable BlockFacts.Column fluvialBlock;
    // Land biome of a lake, sampled before its optional river climate is applied.
    public Biome fluvialLakeLandBiome;

    public Cell() {
        this.regionMoisture = 0.5F;
        this.regionTemperature = 0.5F;
        this.biomeRegionEdge = 1.0F;
        this.riverMask = 1.0F;
        this.erosionMask = false;
        this.terrain = TerrainType.NONE;
        this.biome = BiomeType.GRASSLAND;
        this.fakeWaterBiome = FakeWaterBiomeTarget.NONE;
    }
    
    public void copyFrom(Cell other) {
        this.height = other.height;
        this.seabedHeight = other.seabedHeight;
        this.coastalIslandRelief = other.coastalIslandRelief;
        this.heightErosion = other.heightErosion;
        this.sediment = other.sediment;
        this.gradient = other.gradient;
        this.regionMoisture = other.regionMoisture;
        this.regionTemperature = other.regionTemperature;
        this.continentId = other.continentId;
        this.continentEdge = other.continentEdge;
        this.continentEdgeBeforeBay = other.continentEdgeBeforeBay;
        this.continentDistance = other.continentDistance;
        this.terrainRegionId = other.terrainRegionId;
        this.terrainRegionEdge = other.terrainRegionEdge;
        this.terrainRegionCenterX = other.terrainRegionCenterX;
        this.terrainRegionCenterZ = other.terrainRegionCenterZ;
        this.biomeRegionId = other.biomeRegionId;
        this.biomeRegionEdge = other.biomeRegionEdge;
        this.macroBiomeId = other.macroBiomeId;
        this.riverMask = other.riverMask;
        this.continentX = other.continentX;
        this.continentZ = other.continentZ;
        this.continentCellX = other.continentCellX;
        this.continentCellZ = other.continentCellZ;
        this.erosionMask = other.erosionMask;
        this.terrain = other.terrain;
        this.biome = other.biome;
        this.erosion = other.erosion;
        this.weirdness = other.weirdness;
        this.temperature = other.temperature;
        this.moisture = other.moisture;
        this.fakeWaterBiome = other.fakeWaterBiome;
        this.beachNoise = other.beachNoise;
        this.fluvialLandform = other.fluvialLandform;
        this.fluvialWaterLevel = other.fluvialWaterLevel;
        this.fluvialTerraceLevel = other.fluvialTerraceLevel;
        this.fluvialGorgeWall = other.fluvialGorgeWall;
        this.fluvialBankBaseHeight = other.fluvialBankBaseHeight;
        this.fluvialBankBaseGradient = other.fluvialBankBaseGradient;
        this.fluvialRiverClimate = other.fluvialRiverClimate;
        this.fluvialWetland = other.fluvialWetland;
        this.fluvialClass = other.fluvialClass;
        this.fluvialFlags = other.fluvialFlags;
        this.fluvialReach = other.fluvialReach;
        this.fluvialGrowth = other.fluvialGrowth;
        this.fluvialRill = other.fluvialRill;
        this.fluvialBlock = other.fluvialBlock;
        this.fluvialLakeLandBiome = other.fluvialLakeLandBiome;
    }

    public boolean fluvialSurface() {
        return (this.fluvialFlags & RIVER_SURFACE) != 0;
    }

    public boolean fluvialPlants() {
        return (this.fluvialFlags & RIVER_PLANTS) != 0;
    }

    public boolean fluvialMouthWater() {
        return (this.fluvialFlags & MOUTH_WATER) != 0;
    }

    public Cell reset() {
        this.copyFrom(Cell.DEFAULTS);
        return this;
    }

    @Deprecated(forRemoval = true)
    public boolean isAbsent() {
        return false;
    }

    @Deprecated(forRemoval = true)
    public static Cell empty() {
        return Cell.EMPTY;
    }

    public static Resource<Cell> getResource() {
        Resource<Cell> resource = Cell.LOCAL.get();
        if (resource.isOpen()) {
            return Cell.POOL.get();
        }
        return resource;
    }
    
    public interface Visitor {
        void visit(Cell cell, int x, int z);
    }
}
