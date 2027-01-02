package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.data.worldgen.preset.PresetNoiseData;
import raccoonman.reterraforged.data.worldgen.preset.PresetTerrainTypeNoise;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.climate.Climate;
import raccoonman.reterraforged.world.worldgen.cell.climate.ClimateModule;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.continent.ContinentLerper2;
import raccoonman.reterraforged.world.worldgen.cell.continent.ContinentLerper3;
import raccoonman.reterraforged.world.worldgen.cell.continent.advanced.AdvancedContinentGenerator;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.HydrologyPolicy;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Blender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.IslandBlender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.MountainFoot;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Populators;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainDetail;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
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
import raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.RegionalPipes;
import raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.VolcanoField;
import raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.VolcanoSettings;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionCrossFade;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionLerper;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionModule;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionSelector;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseGraph;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.util.Seed;

/** @param managedLand the recipes of the land's regions in a world whose biomes RTF manages, null in any other */
public record Heightmap(CellPopulator terrain, CellPopulator region, Continent continent, Climate climate, Levels levels, ControlPoints controlPoints, float terrainFrequency, Noise beachNoise, FakeWaterBiomeResolver fakeWaterBiomeResolver, boolean skipsIslandRivers, float shoreDepth, boolean unclampedSeabed, CoastalProfile coastalProfile, OceanCoverage oceanCoverage, @Nullable RegionSelector managedLand, @Nullable TerrainCeiling ceiling, @Nullable VolcanoField volcanoes, @Nullable RegionalPipes regionalPipes) {

	public Heightmap(CellPopulator terrain, CellPopulator region, Continent continent, Climate climate, Levels levels, ControlPoints controlPoints, float terrainFrequency, Noise beachNoise, FakeWaterBiomeResolver fakeWaterBiomeResolver, boolean skipsIslandRivers, float shoreDepth, boolean unclampedSeabed, CoastalProfile coastalProfile, OceanCoverage oceanCoverage, @Nullable RegionSelector managedLand, @Nullable TerrainCeiling ceiling, @Nullable VolcanoField volcanoes) {
		this(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise, fakeWaterBiomeResolver,
			skipsIslandRivers, shoreDepth, unclampedSeabed, coastalProfile, oceanCoverage, managedLand, ceiling, volcanoes, null);
	}

	public Heightmap(CellPopulator terrain, CellPopulator region, Continent continent, Climate climate, Levels levels, ControlPoints controlPoints, float terrainFrequency, Noise beachNoise, FakeWaterBiomeResolver fakeWaterBiomeResolver, boolean skipsIslandRivers, float shoreDepth, boolean unclampedSeabed, CoastalProfile coastalProfile, OceanCoverage oceanCoverage, @Nullable RegionSelector managedLand, @Nullable TerrainCeiling ceiling) {
		this(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise, fakeWaterBiomeResolver,
			skipsIslandRivers, shoreDepth, unclampedSeabed, coastalProfile, oceanCoverage, managedLand, ceiling, null);
	}

	public Heightmap(CellPopulator terrain, CellPopulator region, Continent continent, Climate climate, Levels levels, ControlPoints controlPoints, float terrainFrequency, Noise beachNoise, FakeWaterBiomeResolver fakeWaterBiomeResolver, boolean skipsIslandRivers, float shoreDepth, boolean unclampedSeabed, CoastalProfile coastalProfile, OceanCoverage oceanCoverage, @Nullable RegionSelector managedLand) {
		this(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise, fakeWaterBiomeResolver,
			skipsIslandRivers, shoreDepth, unclampedSeabed, coastalProfile, oceanCoverage, managedLand, null);
	}

	@FunctionalInterface
	public interface OceanCoverage {
		boolean submerged(int x0, int z0, int x1, int z1);
	}

	public Heightmap(CellPopulator terrain, CellPopulator region, Continent continent, Climate climate, Levels levels, ControlPoints controlPoints, float terrainFrequency, Noise beachNoise, FakeWaterBiomeResolver fakeWaterBiomeResolver, boolean skipsIslandRivers, float shoreDepth, boolean unclampedSeabed, CoastalProfile coastalProfile, OceanCoverage oceanCoverage) {
		this(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise, fakeWaterBiomeResolver,
			skipsIslandRivers, shoreDepth, unclampedSeabed, coastalProfile, oceanCoverage, null);
	}

	public Heightmap(CellPopulator terrain, CellPopulator region, Continent continent, Climate climate, Levels levels, ControlPoints controlPoints, float terrainFrequency, Noise beachNoise, FakeWaterBiomeResolver fakeWaterBiomeResolver, boolean skipsIslandRivers, float shoreDepth, boolean unclampedSeabed, CoastalProfile coastalProfile) {
		this(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise, fakeWaterBiomeResolver,
			skipsIslandRivers, shoreDepth, unclampedSeabed, coastalProfile, null);
	}

	public Heightmap(CellPopulator terrain, CellPopulator region, Continent continent, Climate climate, Levels levels, ControlPoints controlPoints, float terrainFrequency, Noise beachNoise, FakeWaterBiomeResolver fakeWaterBiomeResolver) {
		this(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise, fakeWaterBiomeResolver, false);
	}

	public Heightmap(CellPopulator terrain, CellPopulator region, Continent continent, Climate climate, Levels levels, ControlPoints controlPoints, float terrainFrequency, Noise beachNoise, FakeWaterBiomeResolver fakeWaterBiomeResolver, boolean skipsIslandRivers) {
		this(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise, fakeWaterBiomeResolver, skipsIslandRivers, 0.0F);
	}

	public Heightmap(CellPopulator terrain, CellPopulator region, Continent continent, Climate climate, Levels levels, ControlPoints controlPoints, float terrainFrequency, Noise beachNoise, FakeWaterBiomeResolver fakeWaterBiomeResolver, boolean skipsIslandRivers, float shoreDepth) {
		this(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise, fakeWaterBiomeResolver, skipsIslandRivers, shoreDepth, false, null);
	}

	public void apply(Cell cell, float x, float z, boolean applyClimate) {
		this.applyTerrainForFilters(cell, x, z);
		// Preserve the island tag for climate; WorldLookup normalizes the final shoreline.
		this.applyRivers(cell, x, z, this.continent.getRivermap(cell));
		this.finishTerrain(cell, x, z);
		this.applyClimate(cell, x, z, applyClimate);
	}

	/** {@link #apply} without RTF's own rivers, lakes and wetlands: the land as an overlay finds it where it owns the place. */
	public void applyLand(Cell cell, float x, float z, boolean applyClimate) {
		this.applyTerrainForFilters(cell, x, z);
		VolcanoPopulator.modifyVolcanoType(cell, this.levels);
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
		this.applyTerrainForFilters(cell, x, z);
		this.revealSeabed(cell);
	}

	/** Reusable scratch for one sampling slot. Coordinates and cells belong to the caller. */
	public TerrainBatch terrainBatch(int capacity) {
		return new TerrainBatch(this, capacity);
	}

	/** The original filter inputs, plus the negative ocean height saved on the cell. */
	public void applyTerrainForFilters(Cell cell, float x, float z) {
		cell.beachNoise = this.beachNoise.compute(x, z, 0);
		this.sampleTerrainHeight(cell, x, z);
	}

	/** Use an unfiltered height, including its shore profile, without sampling the beach biome's noise. */
	public void applyLatticeTerrain(Cell cell, float x, float z) {
		if (this.coastalProfile == null) {
			this.applyTerrain(cell, x, z);
		} else {
			this.sampleTerrainHeight(cell, x, z);
			this.finishTerrain(cell, x, z);
		}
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
		if (this.ceiling != null) cell.height = this.ceiling.apply(cell.height);
		if (this.volcanoes != null) this.volcanoes.apply(cell, x, z);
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
		if (liveCrater(cell, x, z)) return;
        if (!this.skipsIslandRivers || !IslandGenerationPolicy.isIslandTerrain(cell.terrain)) {
            rivermap.apply(cell, x, z);
        }
        VolcanoPopulator.modifyVolcanoType(cell, this.levels);
	}

	public boolean liveCrater(Cell cell, float x, float z) {
		return volcanoes != null && cell.erosionMask && (cell.terrain == TerrainType.VOLCANO_PIPE
			|| volcanoes.liveNear(Math.round(x), Math.round(z), 9) != null);
	}
	
	/** Only the chunk's climate pass sees this view. Its river and point queries keep the original map. */
	public Heightmap withClimateBatch(ClimateModule.Batch batch) {
		return new Heightmap(terrain, region, continent, climate.withBatch(batch), levels, controlPoints, terrainFrequency,
			beachNoise, fakeWaterBiomeResolver, skipsIslandRivers, shoreDepth, unclampedSeabed, coastalProfile, oceanCoverage,
			managedLand, ceiling, volcanoes, regionalPipes);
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

	/**
	 * Whether a column lies on a volcano. Its upper flank and the rim of its crater carry the tag of flat land, and near the sea and at a
	 * lake that of the shore; only a world whose biomes RTF manages tells them from other land with these tags.
	 */
	public boolean isVolcano(Cell cell) {
		return cell.terrain.isVolcano() || this.managedLand != null && isTagOfAnyRegion(cell.terrain)
			&& this.managedLand.get(cell.terrainRegionId) instanceof VolcanoPopulator;
	}

	/** Not river, wetland and mountain chain: these are lands of their own, whatever region they cross. */
	private static boolean isTagOfAnyRegion(Terrain terrain) {
		return terrain == TerrainType.FLATS || terrain == TerrainType.COAST || terrain == TerrainType.BEACH || terrain == TerrainType.LAKE;
	}

	private static final int MOUNTAIN_FOOT = 9;

	public static Heightmap make(GeneratorContext ctx) {
    	HolderGetter<Noise> noiseLookup = ctx.noiseLookup;
    	
        Preset preset = ctx.preset;
        WorldSettings world = ctx.preset.world();
        ControlPoints controlPoints = world.controlPoints;

        TerrainSettings terrainSettings = preset.landforms();
        TerrainSettings.General general = terrainSettings.general;
        // Use the editor minimum on the working copy, before the reciprocal and all recipe scales.
        if (preset.rulesVersion() >= WorldRules.SUB_OCTAVE_DETAIL) {
            general.globalHorizontalScale = Math.max(0.01F, general.globalHorizontalScale);
        }
        float horizontal = general.globalHorizontalScale;
        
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
        float terrainFrequency = 1.0F / horizontal;
        RegionModule regionModule = new RegionModule(regionConfig);
        CellPopulator region = regionModule;

        Seed mountainSeed = ctx.seed.offset(general.terrainSeedOffset);
        int siteSeed = mountainSeed.next(), warpSeed = mountainSeed.next();
        int chainScale = general.legacyMountainScaling ? 1000 : Math.round(1000 * terrainSettings.mountains.horizontalScale * 2.25F);

        Noise ground = PresetNoiseData.getNoise(noiseLookup, PresetTerrainTypeNoise.GROUND);
        
        // The chain also reads the authored vertical scale when selecting its noise. Apply the gain only once.
        float gain = WorldHeight.factor(world.properties);
        var chainSettings = terrainSettings.mountains;
        if (gain != 1.0F) {
            terrainSettings.mountains = chainSettings.copy();
            terrainSettings.mountains.verticalScale *= gain;
            terrainSettings.volcano.verticalScale *= gain;
        }
        boolean detail = preset.subOctaveDetailEnabled();
        int rules = preset.rulesVersion();
        var landRecipes = TerrainProvider.generateTerrain(ctx.seed, terrainSettings, regionConfig, levels, noiseLookup,
            rules >= WorldRules.MIXTURE_SCALES, rules >= WorldRules.CENTRED_VOLCANOES
            ? new VolcanoPopulator.Placement(regionModule, horizontal, WorldHeight.ground(world.properties),
                rules >= WorldRules.STRATOVOLCANOES) : null, detail, rules);
        if (rules >= NoiseGraph.WIDE_LATTICES) {
            landRecipes.replaceAll(node -> node instanceof TerrainPopulator t ? bind(t, rules, terrainFrequency) : node);
        }
        var regions = TerrainProvider.mountainRegions(landRecipes, ctx.seed, terrainSettings, ground, detail);
        if (rules >= NoiseGraph.WIDE_LATTICES && !regions.isEmpty()) {
            regions.replaceAll(r -> new RegionalMountainPopulator.Region(bind(r.low(), rules, terrainFrequency),
                r.center(), bind(r.high(), rules, terrainFrequency)));
        }
        RegionSelector terrainRegions = new RegionSelector(landRecipes, regions);
        var border = Populators.makeBorder(ctx.seed, ground, terrainSettings.plains, terrainSettings.steppe,
            general.globalVerticalScale, TerrainDetail.of(detail, horizontal, terrainSettings.plains.horizontalScale));
        var terrainRegionBorders = bind(border, rules, terrainFrequency);
        CellPopulator terrainBlend = new RegionLerper(terrainRegionBorders, terrainRegions);
        RegionCrossFade regionCrossFade = null;
        if (general.crossFadeRegionBorders) {
            regionCrossFade = new RegionCrossFade(regionModule, terrainRegions, terrainBlend);
            region = regionCrossFade.locator();
            terrainBlend = regionCrossFade;
        }
		float variation = NoiseUtil.clamp(general.regionalMountainVariation, 0.0F, 1.0F);
		var bands = TerrainDetail.of(detail, horizontal, chainSettings.horizontalScale);
		var center = bind(chain(mountainSeed, ground, general, chainSettings, gain, 0.65F, bands), rules, terrainFrequency);
		CellPopulator mountains = center;
		TerrainCeiling ceiling = null;
		if (variation > 0.0F) {
			Seed extra = mountainSeed.offset(719);
			var low = chain(extra, ground, general, RegionalMountainPopulator.profile(chainSettings, -variation), gain,
				general.extendedRelief ? 0.65F + 0.20F * variation : 0.65F, bands);
			var high = chain(extra, ground, general, RegionalMountainPopulator.profile(chainSettings, variation), gain,
				general.extendedRelief ? 0.65F - 0.25F * variation : 0.65F, bands);
			if (general.extendedRelief) ceiling = TerrainCeiling.make(world.properties);
			float maximum = ceiling == null ? Math.max(0.0F, WorldHeight.get(world.properties) / (float) levels.worldHeight) : Float.POSITIVE_INFINITY;
			mountains = new RegionalMountainPopulator(new RegionalMountainPopulator.Region(
				bind(low, rules, terrainFrequency), center, bind(high, rules, terrainFrequency)), maximum);
		}
        Continent continent = world.continent.continentType.create(ctx.seed, ctx);
        Climate climate = Climate.make(continent, ctx);
        Blender land = MountainFoot.chain(siteSeed, warpSeed, chainScale, horizontal, rules >= MOUNTAIN_FOOT,
            terrainBlend, mountains);
        
        boolean unclampedSeabed = world.properties.seabedMode == SeabedMode.UNCLAMPED;
        float seabedLimit = unclampedSeabed ? levels.scale(-Math.max(0, world.properties.worldDepth)) : 0.0F;
        int oceanDepth = preset.oceanDepth();
        OceanPopulator deepOcean = Populators.makeDeepOcean(ctx.seed.next(), levels.water, oceanDepth, seabedLimit,
            TerrainDetail.of(detail, horizontal, 1.0F));
        CellPopulator shallowOcean = Populators.makeShallowOcean(ctx.levels);
        CellPopulator coast = Populators.makeCoast(ctx.levels);
        
        //pass coast/ocean spline to makeIslandPopulator instead of deepOcean
//        CellPopulator islandsOceans = new ContinentLerper3(coast, shallowOcean, deepOcean, controlPoints.deepOcean, controlPoints.shallowOcean, controlPoints.coast);
        CellPopulator oceans = new ContinentLerper3(deepOcean, shallowOcean, coast, controlPoints.deepOcean, controlPoints.shallowOcean, controlPoints.coast);
        IslandSettings islands = ctx.preset.island();
        ArchipelagoPopulator archipelago = islands.enableArchipelago
            ? new ArchipelagoPopulator(islands, ctx.levels, controlPoints, ctx.seed.offset(764321).root(),
				rules >= WorldRules.ISLAND_OUTLINE, general.extendedRelief, detail, horizontal, rules) : null;
        CellPopulator terrain = assemble(oceans, land, controlPoints, archipelago, levels, regionCrossFade);

        Noise beachNoise = Noises.perlin2(ctx.seed.next(), 20, 1);
        beachNoise = Noises.mul(beachNoise, ctx.levels.scale(5));
        FakeWaterBiomeResolver fakeWaterBiomeResolver = new FakeWaterBiomeResolver(ctx.preset.fakeWaterBiomes(), ctx.levels);
        float legacyShoreDepth = world.properties.shoreProfile == ShoreProfileMode.LEGACY_DEPTH
            ? levels.scale(Math.max(0, world.properties.shoreDepth)) : 0.0F;
        CoastalProfile coastalProfile = world.properties.shoreProfile == ShoreProfileMode.COASTAL
            ? new CoastalProfile(deepOcean, terrainFrequency) : null;
        if (coastalProfile != null) {
            region = new CoastalRegion(region, controlPoints);
        }
        // Small pipes still exclude lakes when the world has no large volcano field.
        RegionalPipes regionalPipes = rules >= WorldRules.STRATOVOLCANOES && preset.rivers().hydrologyMode == HydrologyMode.REALISTIC
            ? new RegionalPipes(regionModule, terrainRegions, terrainSettings.volcano.horizontalScale) : null;
        final VolcanoField volcanoes;
        if (preset.stratovolcanoEnabled()) {
            // A small change to the foot can reroute an entire lava fan outside
            // the blend. Keep its routing guide on the original regional relief.
            // The erupted surface still rests on the actual ground at each column.
            CellPopulator guide = terrain;
            if (land.mountainFoot() != null) {
                Blender original = new Blender(land.censusControl(), terrainBlend, mountains,
                    land.censusLow(), land.censusHigh(), land.censusMidpoint());
                guide = assemble(oceans, original, controlPoints, archipelago, levels, regionCrossFade);
            }
            var substrate = new Heightmap(guide, region, continent, climate, levels, controlPoints, terrainFrequency,
                beachNoise, fakeWaterBiomeResolver, HydrologyPolicy.skipsIslandRivers(islands), legacyShoreDepth,
                unclampedSeabed, coastalProfile, null, preset.managesBiomes() ? terrainRegions : null, ceiling);
            volcanoes = VolcanoSettings.create(ctx, continent, regionalPipes, substrate::sampleOriginalSurface);
            for (var recipe : landRecipes) {
                if (recipe instanceof VolcanoPopulator cone) cone.preserveSubstrate(volcanoes);
            }
        } else {
            volcanoes = null;
        }
        OceanCoverage oceanCoverage = null;
        if (continent instanceof AdvancedContinentGenerator advanced
                && Populators.deepOceanIsSubmerged(levels.water, oceanDepth)) {
            float water = levels.water, deep = controlPoints.deepOcean, shallow = controlPoints.shallowOcean;
            float upper = Populators.deepOceanUpper(water, oceanDepth);
            float shelf = Math.max(upper, Math.max(0, levels.water(-7))) + 32 * Math.ulp(4 * water);
            boolean wholeShelf = deep < shallow && shelf <= water;
            oceanCoverage = (x0, z0, x1, z1) -> {
                if (volcanoes != null && volcanoes.intersects(x0, z0, x1, z1)) return false;
                if (levels.water != water || controlPoints.deepOcean != deep || controlPoints.shallowOcean != shallow) return false;
                long blocksX = NoiseRange.of(x0, x1 - 1), blocksZ = NoiseRange.of(z0, z1 - 1);
                // Below shallow the ocean lerper uses only the deep floor and the fixed shallow floor.
                // The extra margin covers its rounded Hermite weight and lerp.
                return advanced.belowShelf(blocksX, blocksZ, wholeShelf ? shallow : deep) && (archipelago == null
                    || archipelago.remainsSubmerged(NoiseRange.scale(blocksX, terrainFrequency), NoiseRange.scale(blocksZ, terrainFrequency),
                        wholeShelf ? shelf : upper, water, coastalProfile != null));
            };
            oceanCoverage = new InlandTerrainBounds(oceanCoverage, terrain, region, advanced, levels, controlPoints,
                terrainFrequency, beachNoise, regionModule, terrainRegions, terrainRegionBorders, mountains, land,
                landRecipes, archipelago, coastalProfile, legacyShoreDepth, regionCrossFade, upper, ceiling);
        }
        return new Heightmap(terrain, region, continent, climate, levels, controlPoints, terrainFrequency, beachNoise,
            fakeWaterBiomeResolver, HydrologyPolicy.skipsIslandRivers(islands), legacyShoreDepth, unclampedSeabed, coastalProfile, oceanCoverage,
            preset.managesBiomes() ? terrainRegions : null, ceiling, volcanoes, regionalPipes);
	}
	
    private static CellPopulator assemble(CellPopulator oceans, Blender land, ControlPoints points,
                                          ArchipelagoPopulator archipelago, Levels levels, RegionCrossFade fade) {
        CellPopulator terrain = new ContinentLerper2(oceans, land, points.shallowOcean, points.inland);
        if (archipelago != null) terrain = new IslandBlender(terrain, archipelago, levels);
        return fade == null ? terrain : fade.finishWith(terrain);
    }

	private static TerrainPopulator bind(TerrainPopulator t, int rules, float scale) {
		if (rules < NoiseGraph.WIDE_LATTICES) return t;
		Noise base = NoiseGraph.bind(t.base(), rules, scale);
		Noise height = NoiseGraph.bind(t.height(), rules, scale);
		Noise erosion = NoiseGraph.bind(t.erosion(), rules, scale);
		Noise weirdness = NoiseGraph.bind(t.weirdness(), rules, scale);
		if (base == t.base() && height == t.height() && erosion == t.erosion() && weirdness == t.weirdness()) return t;
		return new TerrainPopulator(t.type(), base, height, erosion, weirdness, t.baseScale(), t.heightScale(), t.weight());
	}

	private static TerrainPopulator chain(Seed seed, Noise ground, TerrainSettings.General general, TerrainSettings.Terrain terrain, float gain, float erosion, TerrainDetail bands) {
		boolean legacy = general.legacyMountainScaling;
		float scale = legacy ? general.globalVerticalScale : general.globalVerticalScale * terrain.verticalScale;
		return Populators.makeMountainChain(seed, ground, terrain, legacy ? 1.0F : terrain.horizontalScale * 2.25F,
			scale * gain, general.fancyMountains, legacy, erosion, bands);
	}

	/** Below the land blender, neither ocean terrain nor the archipelago reads region fields. */
	record CoastalRegion(CellPopulator located, ControlPoints controlPoints) implements CellPopulator {
		@Override
		public void apply(Cell cell, float x, float z) {
			if (this.reads(cell)) this.located.apply(cell, x, z);
		}

		boolean reads(Cell cell) {
			return !(cell instanceof Cell.GeometrySample) || !(cell.continentEdge < this.controlPoints.shallowOcean);
		}
	}

	private static CellPopulator makeIslandPopulator(GeneratorContext ctx, ControlPoints controlPoints, CellPopulator oceans) {
        return new IslandPopulator(ctx.levels, oceans, controlPoints.islandCoast, controlPoints.islandInland);
	}

	private static boolean isIslandTerrain(Cell cell) {
	    return cell.terrain == TerrainType.ISLAND || cell.terrain == TerrainType.ISLAND_BEACH || cell.terrain == TerrainType.ISLAND_MOUNTAINS;
	}
}
