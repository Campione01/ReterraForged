package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.data.worldgen.preset.PresetNoiseData;
import raccoonman.reterraforged.data.worldgen.preset.PresetTerrainTypeNoise;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.climate.Climate;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.continent.ContinentLerper2;
import raccoonman.reterraforged.world.worldgen.cell.continent.ContinentLerper3;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.HydrologyPolicy;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Blender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.IslandBlender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Populators;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.fakewater.FakeWaterBiomeResolver;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.ArchipelagoPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.OceanPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.RegionalMountainPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.provider.TerrainProvider;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionCrossFade;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionLerper;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionModule;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionSelector;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.FilteredTerrainSampler;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.util.Seed;

public record Heightmap(CellPopulator terrain, CellPopulator region, Continent continent, Climate climate, Levels levels, ControlPoints controlPoints, float terrainFrequency, Noise beachNoise, FakeWaterBiomeResolver fakeWaterBiomeResolver, boolean skipsIslandRivers, float shoreDepth, boolean unclampedSeabed, CoastalProfile coastalProfile, FilteredTerrainSampler filteredTerrain, boolean classifyIslandShore) {

	public Heightmap(CellPopulator terrain, CellPopulator region, Continent continent, Climate climate, Levels levels, ControlPoints controlPoints, float terrainFrequency, Noise beachNoise, FakeWaterBiomeResolver fakeWaterBiomeResolver, boolean skipsIslandRivers, float shoreDepth, boolean unclampedSeabed, CoastalProfile coastalProfile, FilteredTerrainSampler filteredTerrain) {
		this(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise, fakeWaterBiomeResolver, skipsIslandRivers, shoreDepth, unclampedSeabed, coastalProfile, filteredTerrain, false);
	}

	public Heightmap(CellPopulator terrain, CellPopulator region, Continent continent, Climate climate, Levels levels, ControlPoints controlPoints, float terrainFrequency, Noise beachNoise, FakeWaterBiomeResolver fakeWaterBiomeResolver) {
		this(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise, fakeWaterBiomeResolver, false, 0.0F, false, null, null);
	}

	public Heightmap(CellPopulator terrain, CellPopulator region, Continent continent, Climate climate, Levels levels, ControlPoints controlPoints, float terrainFrequency, Noise beachNoise, FakeWaterBiomeResolver fakeWaterBiomeResolver, boolean skipsIslandRivers) {
		this(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise, fakeWaterBiomeResolver, skipsIslandRivers, 0.0F, false, null, null);
	}

	public Heightmap(CellPopulator terrain, CellPopulator region, Continent continent, Climate climate, Levels levels, ControlPoints controlPoints, float terrainFrequency, Noise beachNoise, FakeWaterBiomeResolver fakeWaterBiomeResolver, boolean skipsIslandRivers, float shoreDepth) {
		this(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise, fakeWaterBiomeResolver, skipsIslandRivers, shoreDepth, false, null, null);
	}

	public Heightmap(CellPopulator terrain, CellPopulator region, Continent continent, Climate climate, Levels levels, ControlPoints controlPoints, float terrainFrequency, Noise beachNoise, FakeWaterBiomeResolver fakeWaterBiomeResolver, boolean skipsIslandRivers, float shoreDepth, boolean unclampedSeabed, CoastalProfile coastalProfile) {
		this(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise, fakeWaterBiomeResolver, skipsIslandRivers, shoreDepth, unclampedSeabed, coastalProfile, null);
	}

	public void apply(Cell cell, float x, float z, boolean applyClimate) {
		this.applyTerrainForFilters(cell, x, z);
		// Preserve the island tag for climate; WorldLookup normalizes the final shoreline.
		this.applyRivers(cell, x, z, this.continent.getRivermap(cell));
		this.finishTerrain(cell, x, z);
		this.applyClimate(cell, x, z, applyClimate);
	}
	
	public void applyTerrain(Cell cell, float x, float z) {
		this.applyTerrainForFilters(cell, x, z);
		this.finishTerrain(cell, x, z);
	}

	/**
	 * applyTerrain without the shore profile, for callers that read only whether a column is above, at or below the water and
	 * the heights of dry columns. The profile changes only submerged columns and keeps them below the water
	 * (CoastalProfile.apply), so those readings equal applyTerrain's; submerged heights do not.
	 */
	public void applyTerrainAboveWater(Cell cell, float x, float z) {
		this.applySparseTerrainForFilters(cell, x, z);
		this.revealSeabed(cell);
	}

	/** Applies one terrain sample through the same filter equation without filling an unused dense tile. */
	private void applySparseTerrainForFilters(Cell cell, float x, float z) {
		if (this.filteredTerrain == null) {
			this.applyRawTerrainForFilters(cell, x, z);
		} else {
			this.filteredTerrain.applySparse(cell, x, z);
			if (this.classifyIslandShore) IslandGenerationPolicy.classifyShore(cell, this.levels, this.controlPoints);
		}
	}

	/** Applies the same terrain field to a zoomed preview sample without building an unused dense filter tile. */
	public void applyPreviewTerrainForFilters(Cell cell, float x, float z) {
		this.applySparseTerrainForFilters(cell, x, z);
	}

	/** Applies only the deterministic terrain sources before any optional filter. */
	public void applyRawTerrainForFilters(Cell cell, float x, float z) {
		cell.beachNoise = this.beachNoise.compute(x, z, 0);
		this.sampleTerrainHeight(cell, x, z);
	}

	/** Applies the shared Phacelle and smoothing height field at an absolute world coordinate. */
	public void applyTerrainForFilters(Cell cell, float x, float z) {
		if (this.filteredTerrain == null) {
			this.applyRawTerrainForFilters(cell, x, z);
		} else {
			this.filteredTerrain.apply(cell, x, z);
			if (this.classifyIslandShore) IslandGenerationPolicy.classifyShore(cell, this.levels, this.controlPoints);
		}
	}

	/** The original filter inputs, without invoking the shared height field. */
	public void applyRawTerrain(Cell cell, float x, float z) {
		this.applyRawTerrainForFilters(cell, x, z);
		this.finishTerrain(cell, x, z);
	}

	/** Use an unfiltered height, including its shore profile, without sampling the beach biome's noise. */
	public void applyLatticeTerrain(Cell cell, float x, float z) {
		this.applySparseTerrainForFilters(cell, x, z);
		this.finishTerrain(cell, x, z);
	}

	private void sampleTerrainHeight(Cell cell, float x, float z) {
		this.sampleOriginalSurface(cell, x, z);
		if (this.shoreDepth > 0.0F) {
			cell.height = ShoreProfile.deepen(cell.height, this.levels.water, this.shoreDepth);
		}
	}

	void sampleOriginalSurface(Cell cell, float x, float z) {
		cell.terrain = TerrainType.FLATS;
		cell.seabedHeight = 0.0F;
		cell.coastalIslandRelief = 0.0F;
		cell.continentEdgeBeforeBay = Float.NaN;
		this.continent.apply(cell, x, z);
		// Generators without a bay remap supply the raw shelf coordinate here, before any island writes.
		if (this.coastalProfile != null && cell.continentEdge > 0.0F && Float.isNaN(cell.continentEdgeBeforeBay)) {
			cell.continentEdgeBeforeBay = cell.continentEdge;
		}
		this.region.apply(cell, x, z);
		this.terrain.apply(cell, x * this.terrainFrequency, z * this.terrainFrequency);
		if (this.coastalProfile == null) {
			// These inputs belong to the coastal profile only. Preserve the opt-out cell state.
			cell.coastalIslandRelief = 0.0F;
			cell.continentEdgeBeforeBay = Float.NaN;
		}
	}

	public boolean needsTerrainFinish() {
		return this.unclampedSeabed || this.coastalProfile != null;
	}

	/** Expose the retained floor and shape the shoreline before any REALISTIC composition. */
	public void finishTerrain(Cell cell, float x, float z) {
		this.revealSeabed(cell);
		this.shapeShore(cell, x, z);
	}

	/** Finish the floor using the filtered padded grid and screen its coastal work without sampling noise. */
	public boolean finishSeabed(Cell[] cells, int cellCount) {
		boolean coastal = false;
		for (int i = 0; i < cellCount; i++) {
			Cell cell = cells[i];
			this.revealSeabed(cell);
			if (!coastal && this.coastalProfile != null) {
				coastal = CoastalProfile.mayAffect(this.levels, this.controlPoints, cell);
			}
		}
		return coastal;
	}

	private void revealSeabed(Cell cell) {
		if (cell.seabedHeight < 0.0F && cell.height <= 0.0F && cell.terrain.isDeepOcean()) {
			float edgeDistance = this.controlPoints.deepOcean - cell.continentEdge;
			float weight = edgeDistance >= 0.015F ? 1.0F : CoastalProfile.smooth(0.0F, 0.015F, edgeDistance);
			cell.height = Math.min(cell.height, cell.seabedHeight * weight);
		}
	}

	/** Apply the shore and wet-bed profile after the sea floor has been exposed. */
	public void shapeShore(Cell cell, float x, float z) {
		if (this.coastalProfile != null) {
			this.coastalProfile.apply(this, cell, x, z);
		}
	}
	
	// Every path (direct, tiles, the overlay lookup) carves through here, so the ENHANCED island skip holds in all of them.
	public void applyRivers(Cell cell, float x, float z, Rivermap rivermap) {
        if (!this.skipsIslandRivers || !IslandGenerationPolicy.isIslandTerrain(cell.terrain)) {
            rivermap.apply(cell, x, z);
        }
        VolcanoPopulator.modifyVolcanoType(cell, this.levels);
	}
	
	public void applyClimate(Cell cell, float x, float z, boolean applyClimate) {
		float riverValleyThreshold = 0.675F;
        if(cell.riverMask < riverValleyThreshold && !isIslandTerrain(cell)) {
        	cell.erosion = 0.445F;
        	cell.weirdness = 0.34F;
        }
        
        if(cell.terrain.isRiver()) {
            cell.erosion = -0.05F;
            cell.weirdness = -0.03F;
        }
        
        if(cell.terrain.isLake() && cell.height < this.levels.water) {
            cell.erosion = Erosion.LEVEL_4.mid();
            cell.weirdness = -0.03F;
        }
        if(cell.terrain.isWetland()) {
        	cell.erosion = Erosion.LEVEL_6.mid();
        	cell.weirdness = Weirdness.VALLEY.mid();
        }
        
        this.climate.apply(cell, x, z, applyClimate);
        this.fakeWaterBiomeResolver.apply(cell);

        if(cell.riverMask >= riverValleyThreshold && cell.macroBiomeId > 0.5F) { 
        	cell.weirdness = -cell.weirdness;
        }
	}
	
	private static boolean isIslandTerrain(Cell cell) {
		return cell.terrain == TerrainType.ISLAND || cell.terrain == TerrainType.ISLAND_BEACH || cell.terrain == TerrainType.ISLAND_MOUNTAINS;
	}

	public static Heightmap make(GeneratorContext ctx) {
    	HolderGetter<Noise> noiseLookup = ctx.noiseLookup;
    	
        Preset preset = ctx.preset;
        WorldSettings world = ctx.preset.world();
        ControlPoints controlPoints = world.controlPoints;

        TerrainSettings terrainSettings = preset.terrain();
        TerrainSettings.General general = terrainSettings.general;
        float globalVerticalScale = general.globalVerticalScale;
        
        Seed regionWarp = ctx.seed.offset(8934);
        int regionWarpScale = 400;
        int regionWarpStrength = 200;
        
        RegionConfig regionConfig = new RegionConfig(
        	ctx.seed.root() + 789124,
        	general.terrainRegionSize, 
        	Noises.simplex(regionWarp.next(), regionWarpScale, 1),
        	Noises.simplex(regionWarp.next(), regionWarpScale, 1), 
        	regionWarpStrength
        );
        Levels levels = ctx.levels;
        float terrainFrequency = 1.0F / terrainSettings.general.globalHorizontalScale;
        RegionModule regionModule = new RegionModule(regionConfig);
        CellPopulator region = regionModule;

        Seed mountainSeed = ctx.seed.offset(general.terrainSeedOffset);
        Noise mountainShape = Noises.worleyEdge(mountainSeed.next(), general.legacyMountainScaling ? 1000 : Math.round(1000 * terrainSettings.mountains.horizontalScale * 2.25F), EdgeFunction.DISTANCE_2_ADD, DistanceFunction.EUCLIDEAN);
        mountainShape = Noises.warpPerlin(mountainShape, mountainSeed.next(), 333, 2, 250.0F);
        mountainShape = Noises.curve(mountainShape, Interpolation.CURVE3);
        mountainShape = Noises.clamp(mountainShape, 0.0F, 0.9F);
        mountainShape = Noises.map(mountainShape, 0.0F, 1.0F);

        Noise ground = PresetNoiseData.getNoise(noiseLookup, PresetTerrainTypeNoise.GROUND);
        
        RegionSelector terrainRegions = new RegionSelector(TerrainProvider.generateTerrain(ctx.seed, terrainSettings, regionConfig, levels, noiseLookup));
        CellPopulator terrainRegionBorders = Populators.makeBorder(ctx.seed, ground, terrainSettings.plains, terrainSettings.steppe, globalVerticalScale);
        CellPopulator terrainBlend = new RegionLerper(terrainRegionBorders, terrainRegions);
        RegionCrossFade regionCrossFade = null;
        if (general.crossFadeRegionBorders) {
            regionCrossFade = new RegionCrossFade(regionModule, terrainRegions, terrainBlend);
            region = regionCrossFade::locate;
            terrainBlend = regionCrossFade;
        }
        CellPopulator mountains;
        float mountainVariation = NoiseUtil.clamp(general.regionalMountainVariation, 0.0F, 1.0F);
        if (mountainVariation > 0.0F) {
            TerrainSettings.Terrain mountainSettings = terrainSettings.mountains;
            boolean legacyScaling = general.legacyMountainScaling;
            float chainHorizontalScale = legacyScaling ? 1.0F : mountainSettings.horizontalScale * 2.25F;
            float chainVerticalScale = legacyScaling ? globalVerticalScale : globalVerticalScale * mountainSettings.verticalScale;
            TerrainPopulator center = Populators.makeMountainChain(mountainSeed, ground, mountainSettings, chainHorizontalScale, chainVerticalScale, general.fancyMountains, legacyScaling);

            Seed variantSeed = mountainSeed.offset(719);
            TerrainSettings.Terrain lowSettings = RegionalMountainPopulator.profile(mountainSettings, -mountainVariation);
            float lowHorizontalScale = legacyScaling ? 1.0F : lowSettings.horizontalScale * 2.25F;
            float lowVerticalScale = legacyScaling ? globalVerticalScale : globalVerticalScale * lowSettings.verticalScale;
            TerrainPopulator low = Populators.makeMountainChain(variantSeed, ground, lowSettings, lowHorizontalScale, lowVerticalScale,
                general.fancyMountains, legacyScaling, general.extendedRelief ? 0.65F + 0.20F * mountainVariation : 0.65F);

            TerrainSettings.Terrain highSettings = RegionalMountainPopulator.profile(mountainSettings, mountainVariation);
            float highHorizontalScale = legacyScaling ? 1.0F : highSettings.horizontalScale * 2.25F;
            float highVerticalScale = legacyScaling ? globalVerticalScale : globalVerticalScale * highSettings.verticalScale;
            TerrainPopulator high = Populators.makeMountainChain(variantSeed, ground, highSettings, highHorizontalScale, highVerticalScale,
                general.fancyMountains, legacyScaling, general.extendedRelief ? 0.65F - 0.25F * mountainVariation : 0.65F);
            float mountainMaxHeight = general.extendedRelief ? Float.POSITIVE_INFINITY
                : Math.max(0.0F, world.properties.worldHeight / (float) levels.worldHeight);
            mountains = new RegionalMountainPopulator(new CellPopulator[] { low, center, high }, center, mountainMaxHeight);
        } else {
            mountains = Populators.makeMountainChain(mountainSeed, ground, terrainSettings.mountains, terrainSettings.general.legacyMountainScaling ? 1.0F : terrainSettings.mountains.horizontalScale * 2.25F, terrainSettings.general.legacyMountainScaling ? globalVerticalScale : globalVerticalScale * terrainSettings.mountains.verticalScale, general.fancyMountains, general.legacyMountainScaling);
        }
        Continent continent = world.continent.continentType.create(ctx.seed, ctx);
        Climate climate = Climate.make(continent, ctx);
        CellPopulator land = new Blender(mountainShape, terrainBlend, mountains, 0.3F, 0.8F, 0.575F);
        
        boolean unclampedSeabed = world.properties.seabedMode == SeabedMode.UNCLAMPED;
        float seabedLimit = unclampedSeabed ? levels.scale(-Math.max(0, world.properties.worldDepth)) : 0.0F;
        int oceanDepth = world.properties.effectiveOceanDepth();
        OceanPopulator deepOcean = Populators.makeDeepOcean(ctx.seed.next(), levels.water, oceanDepth, seabedLimit);
        CellPopulator shallowOcean = Populators.makeShallowOcean(ctx.levels);
        CellPopulator coast = Populators.makeCoast(ctx.levels);
        
        //pass coast/ocean spline to makeIslandPopulator instead of deepOcean
//        CellPopulator islandsOceans = new ContinentLerper3(coast, shallowOcean, deepOcean, controlPoints.deepOcean, controlPoints.shallowOcean, controlPoints.coast);
        CellPopulator oceans = new ContinentLerper3(deepOcean, shallowOcean, coast, controlPoints.deepOcean, controlPoints.shallowOcean, controlPoints.coast);
        CellPopulator terrain = new ContinentLerper2(oceans, land, controlPoints.shallowOcean, controlPoints.inland);
        
        IslandSettings islands = ctx.preset.island();
        if (islands.enableArchipelago) {
            // offset() leaves ctx.seed untouched; LEGACY ignores the salt (IslandGenerationPolicy.seedSalt).
			terrain = new IslandBlender(terrain, new ArchipelagoPopulator(islands, ctx.levels, controlPoints,
				ctx.seed.offset(764321).root(), general.extendedRelief), ctx.levels);
        }

        if (regionCrossFade != null) {
            terrain = regionCrossFade.finishWith(terrain);
        }

        if (general.extendedRelief && mountainVariation > 0.0F) {
            terrain = TerrainCeiling.make(world.properties).wrap(terrain);
        }

        Noise beachNoise = Noises.perlin2(ctx.seed.next(), 20, 1);
        beachNoise = Noises.mul(beachNoise, ctx.levels.scale(5));
        FakeWaterBiomeResolver fakeWaterBiomeResolver = new FakeWaterBiomeResolver(ctx.preset.fakeWaterBiomes(), ctx.levels);
        float legacyShoreDepth = world.properties.shoreProfile == ShoreProfileMode.LEGACY_DEPTH
            ? levels.scale(Math.max(0, world.properties.shoreDepth)) : 0.0F;
        CoastalProfile coastalProfile = world.properties.shoreProfile == ShoreProfileMode.COASTAL
            ? new CoastalProfile(deepOcean, terrainFrequency) : null;
        if (coastalProfile != null) {
            CellPopulator locateRegion = region;
            region = (cell, x, z) -> {
                // Below the land blender, neither ocean terrain nor the archipelago reads region fields.
                if (!(cell instanceof Cell.GeometrySample) || !(cell.continentEdge < controlPoints.shallowOcean)) {
                    locateRegion.apply(cell, x, z);
                }
            };
        }
        Heightmap base = new Heightmap(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise,
            fakeWaterBiomeResolver, HydrologyPolicy.skipsIslandRivers(islands), legacyShoreDepth, unclampedSeabed, coastalProfile, null);
        FilteredTerrainSampler filtered = new FilteredTerrainSampler(ctx.preset.filters(), levels, ctx.worldSeed(),
            base::applyRawTerrainForFilters);
        return new Heightmap(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise,
            fakeWaterBiomeResolver, HydrologyPolicy.skipsIslandRivers(islands), legacyShoreDepth, unclampedSeabed, coastalProfile, filtered,
            general.extendedRelief && IslandGenerationPolicy.isEnhanced(islands));
	}
	
	private static CellPopulator makeIslandPopulator(GeneratorContext ctx, ControlPoints controlPoints, CellPopulator oceans) {
        return new IslandPopulator(ctx.levels, oceans, controlPoints.islandCoast, controlPoints.islandInland);
	}
}
