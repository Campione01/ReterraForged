package raccoonman.reterraforged.world.worldgen.cell.terrain;

import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.OceanPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.noise.module.Erosion.BlendMode;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.util.Seed;

//TODO remove all the seed parameters
public class Populators {
	@Deprecated
	public static final Noise DEFAULT_EROSION = Erosion.LEVEL_4.source();
	@Deprecated
	public static final Noise DEFAULT_WEIRDNESS = Weirdness.MID_SLICE_NORMAL_DESCENDING.source();

	public static CellPopulator makeDeepOcean(@Deprecated int seed, float seaLevel) {
		return makeDeepOcean(seed, seaLevel, WorldSettings.Properties.DEFAULT_OCEAN_DEPTH);
	}
	
	public static CellPopulator makeDeepOcean(@Deprecated int seed, float seaLevel, int oceanDepth) {
		return makeDeepOcean(seed, seaLevel, oceanDepth, 0.0F);
	}

	public static OceanPopulator makeDeepOcean(@Deprecated int seed, float seaLevel, int oceanDepth, float seabedLimit) {
		return makeDeepOcean(seed, seaLevel, oceanDepth, seabedLimit, TerrainDetail.NONE);
	}

	public static OceanPopulator makeDeepOcean(@Deprecated int seed, float seaLevel, int oceanDepth, float seabedLimit, TerrainDetail bands) {
		Noise hills = bands.perlin(++seed, 150, 3);
		hills = Noises.mul(hills, seaLevel * 0.7F);

		Noise hillBias = bands.perlin(++seed, 200, 1);
		hillBias = Noises.mul(hillBias, seaLevel * 0.2F);
		
		hills = Noises.add(hills, hillBias);
		
		Noise canyons = bands.perlin(++seed, 150, 4);
		canyons = Noises.powCurve(canyons, 0.2F);
		canyons = Noises.invert(canyons);
		canyons = Noises.mul(canyons, seaLevel * 0.7F);
		
		Noise canyonBias = bands.perlin(++seed, 170, 1);
		canyonBias = Noises.mul(canyonBias, seaLevel * 0.15F);
		
		canyons = Noises.add(canyons, canyonBias);
		
		Noise selector = Noises.perlin(++seed, 500, 1);
		
		Noise height = Noises.blend(selector, hills, canyons, 0.6F, 0.65F);
		height = bands.warpPerlin(height, ++seed, 50, 2, 50.0F);
		
		float depthScale = Math.max(0, oceanDepth) / (float) WorldSettings.Properties.DEFAULT_OCEAN_DEPTH;
		if (depthScale != 1.0F) {
			height = Noises.add(Noises.mul(height, depthScale), seaLevel * (1.0F - depthScale));
		}
		return new OceanPopulator(TerrainType.DEEP_OCEAN, height, seabedLimit);
	}

	/** Global upper bound for makeDeepOcean. Its clamped noise signals are in [0,1]. */
	public static boolean deepOceanIsSubmerged(float water, int depth) {
		return deepOceanUpper(water, depth) <= water;
	}

	public static float deepOceanUpper(float water, int depth) {
		if (!(water > 0 && water <= 1)) return Float.NaN;
		float high = Math.max(water * 0.7F + water * 0.2F, water * 0.7F + water * 0.15F);
		// Linear blend rounds b-a, then its product by t in [0,1], then the addition.
		float blended = high + 4 * Math.ulp(high);
		float scale = Math.max(0, depth) / (float) WorldSettings.Properties.DEFAULT_OCEAN_DEPTH;
		return Math.max(0, blended * scale + water * (1.0F - scale));
	}
    
	public static CellPopulator makeShallowOcean(Levels levels) {
		 return new OceanPopulator(TerrainType.SHALLOW_OCEAN, Noises.constant(levels.water(-7)));
	}
	
	public static CellPopulator makeCoast(Levels levels) {
		return new OceanPopulator(TerrainType.COAST, Noises.constant(levels.water));
	}
	
    public static TerrainPopulator makeSteppe(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings) {
		return makeSteppe(seed, ground, settings, TerrainDetail.NONE);
	}

	public static TerrainPopulator makeSteppe(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, TerrainDetail bands) {
		TerrainDetail fixed = bands.fixed();
        int scaleH = Math.round(250.0F * settings.horizontalScale);

        Noise erosion = bands.perlin(seed.next(), scaleH * 2, 3, 3.75F);
        erosion = Noises.alpha(erosion, 0.45F);
        
        Noise warpX = bands.perlin(seed.next(), scaleH / 4, 3, 3.0F);
        Noise warpZ = bands.perlin(seed.next(), scaleH / 4, 3, 3.0F);
        
        Noise height = bands.perlin(seed.next(), scaleH, 1);
        height = Noises.mul(height, erosion);
        height = Noises.warp(height, warpX, warpZ, scaleH / 4.0F);
        height = fixed.warpPerlin(height, seed.next(), 256, 1, 200.0F);
        height = Noises.mul(height, 0.08F);
        height = Noises.add(height, -0.02F);
        height = Noises.cache2d(height);
		return TerrainPopulator.make(TerrainType.STEPPE, ground, height, DEFAULT_EROSION, DEFAULT_WEIRDNESS, settings);
    }
    
	private static TerrainPopulator makePlains(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain noiseSettings, TerrainSettings.Terrain scalingSettings, float verticalScale, TerrainDetail bands) {
		TerrainDetail fixed = bands.fixed();
    	int scaleH = Math.round(250.0F * noiseSettings.horizontalScale);
      	
		Noise erosion = bands.perlin(seed.next(), scaleH * 2, 3, 3.75F);
      	erosion = Noises.alpha(erosion, 0.45F);
      	
        Noise warpX = bands.perlin(seed.next(), scaleH / 4, 3, 3.5F);
        Noise warpZ = bands.perlin(seed.next(), scaleH / 4, 3, 3.5F);
      	
        Noise height = bands.perlin(seed.next(), scaleH, 1);
      	height = Noises.mul(height, erosion);
      	height = Noises.warp(height, warpX, warpZ, scaleH / 4.0F);
        height = fixed.warpPerlin(height, seed.next(), 256, 1, 256.0F);
      	height = Noises.mul(height, 0.15F * verticalScale);
      	height = Noises.add(height, -0.02F);
      	height = Noises.cache2d(height);
      	return TerrainPopulator.make(TerrainType.FLATS, ground, height, DEFAULT_EROSION, DEFAULT_WEIRDNESS, scalingSettings);
    }

    public static TerrainPopulator makePlains(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, float verticalScale) {
		return makePlains(seed, ground, settings, verticalScale, TerrainDetail.NONE);
	}

	public static TerrainPopulator makePlains(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, float verticalScale, TerrainDetail bands) {
        return makePlains(seed, ground, settings, settings, verticalScale, bands);
    }
	
	/** A length of a landform's recipe, stretched with the landform. Every length of a recipe takes the same stretch, so the noises and their number stay. */
	private static int blocks(int length, float stretch) {
		return Math.round(length * stretch);
	}

	public static TerrainPopulator makePlateau(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, float verticalScale) {
		// The valley also selects the terrace. Extending its octaves can close a through valley.
		float stretch = settings.horizontalScale;

		Noise valley = Noises.perlinRidge(seed.next(), blocks(500, stretch), 1);
		valley = Noises.invert(valley);
		valley = Noises.warpPerlin(valley, seed.next(), blocks(100, stretch), 1, 150.0F * stretch);
		valley = Noises.warpPerlin(valley, seed.next(), blocks(20, stretch), 1, 15.0F * stretch);

		Noise top = Noises.perlinRidge(seed.next(), blocks(150, stretch), 3, 2.45F);
		top = Noises.warpPerlin(top, seed.next(), blocks(300, stretch), 1, 150.0F * stretch);
		top = Noises.warpPerlin(top, seed.next(), blocks(40, stretch), 2, 20.0F * stretch);
		top = Noises.mul(top, 0.15F);
		
		Noise valleyScaler = Noises.clamp(valley, 0.02F, 0.1F);
		valleyScaler = Noises.map(valleyScaler, 0.0F, 1.0F);
		
		top = Noises.mul(top, valleyScaler);
		
		Noise surface = Noises.perlin(seed.next(), blocks(20, stretch), 3);
		surface = Noises.mul(surface, 0.05F);
		surface = Noises.warpPerlin(surface, seed.next(), blocks(40, stretch), 2, 20.0F * stretch);

		Noise cubic = Noises.cubic(seed.next(), blocks(500, stretch), 1);
		cubic = Noises.mul(cubic, 0.6F);
		cubic = Noises.add(cubic, 0.3F);
		
		Noise valleyBase = Noises.mul(valley, cubic);
		valleyBase = Noises.add(valleyBase, top);
		
		Noise height = Noises.terrace(valleyBase, 0.9F, 0.15F, 0.35F, 0.4F, 4);
		height = Noises.add(height, surface);
		height = Noises.mul(height, 0.475F * verticalScale);
		height = Noises.cache2d(height);
		
		Noise weirdness = Noises.clamp(valleyBase, 0.0F, 0.415F);
		weirdness = Noises.map(weirdness, 0.0F, 1.0F);
		weirdness = Noises.map(weirdness, Weirdness.LOW_SLICE_NORMAL_DESCENDING.mid(), -0.42F);
		return TerrainPopulator.make(TerrainType.PLATEAU, ground, height, Erosion.LEVEL_3.source(), weirdness, settings);
	}
	
	public static TerrainPopulator makeHills1(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, float verticalScale) {
		return makeHills1(seed, ground, settings, verticalScale, TerrainDetail.NONE);
	}

	public static TerrainPopulator makeHills1(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, float verticalScale, TerrainDetail bands) {
		float stretch = settings.horizontalScale;

		Noise height = bands.perlin(seed.next(), blocks(200, stretch), 3);

		Noise scaler = bands.billow(seed.next(), blocks(400, stretch), 3);
		scaler = Noises.alpha(scaler, 0.5F);

		height = Noises.mul(height, scaler);
		height = bands.warpPerlin(height, seed.next(), blocks(30, stretch), 3, 20.0F * stretch);
		height = bands.warpPerlin(height, seed.next(), blocks(400, stretch), 3, 200.0F * stretch);
		height = Noises.mul(height, 0.6F * verticalScale);
		height = Noises.cache2d(height);
		return TerrainPopulator.make(TerrainType.HILLS, ground, height, DEFAULT_EROSION, DEFAULT_WEIRDNESS, settings);
	}

	public static TerrainPopulator makeHills2(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, float verticalScale) {
		return makeHills2(seed, ground, settings, verticalScale, TerrainDetail.NONE);
	}

	public static TerrainPopulator makeHills2(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, float verticalScale, TerrainDetail bands) {
		float stretch = settings.horizontalScale;

		Noise height = bands.cubic(seed.next(), blocks(128, stretch), 2);

		Noise scaler1 = bands.perlin(seed.next(), blocks(32, stretch), 4);
		scaler1 = Noises.alpha(scaler1, 0.075F);
		height = Noises.mul(height, scaler1);

		height = bands.warpPerlin(height, seed.next(), blocks(30, stretch), 3, 20.0F * stretch);
		height = bands.warpPerlin(height, seed.next(), blocks(400, stretch), 3, 200.0F * stretch);

		Noise scaler2 = bands.perlinRidge(seed.next(), blocks(512, stretch), 2);
		scaler2 = Noises.alpha(scaler2, 0.8F);
		height = Noises.mul(height, scaler2);
		
		height = Noises.mul(height, 0.55F * verticalScale);
		height = Noises.cache2d(height);
		return TerrainPopulator.make(TerrainType.HILLS, ground, height, DEFAULT_EROSION, DEFAULT_WEIRDNESS, settings);
	}

	public static TerrainPopulator makeDales(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings) {
		return makeDales(seed, ground, settings, TerrainDetail.NONE);
	}

	public static TerrainPopulator makeDales(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, TerrainDetail bands) {
		float stretch = settings.horizontalScale;

		Noise hills1 = bands.billow(seed.next(), blocks(300, stretch), 4, 4.0F, 0.8F);
		hills1 = Noises.powCurve(hills1, 0.5F);
		hills1 = Noises.mul(hills1, 0.75F);
		
		Noise hills2 = bands.billow(seed.next(), blocks(350, stretch), 3, 4.0F, 0.8F);
		hills2 = Noises.pow(hills2, 1.25F);

		Noise selector = Noises.perlin(seed.next(), blocks(400, stretch), 1);
		selector = Noises.clamp(selector, 0.3F, 0.6F);
		selector = Noises.map(selector, 0.0F, 1.0F);
		
		int warpSeed = seed.next();
		
		Noise hillsBlend = Noises.blend(selector, hills1, hills2, 0.4F, 0.75F);
		
		Noise height = hillsBlend;
		height = Noises.pow(height, 1.125F);
		height = bands.warpPerlin(height, warpSeed, blocks(300, stretch), 1, 100.0F * stretch);
		Noise finalHeight = Noises.mul(height, 0.4F);
		finalHeight = Noises.cache2d(finalHeight);
		return TerrainPopulator.make(TerrainType.HILLS, ground, finalHeight, Noises.threshold(selector, Erosion.LEVEL_2.mid(), Erosion.LEVEL_4.mid(), 0.5F), Noises.min(Noises.mul(height, -1.0F), Noises.constant(-0.06F)), settings);
	}

	public static TerrainPopulator makeBadlands(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings) {
		return makeBadlands(seed, ground, settings, TerrainDetail.NONE);
	}

	public static TerrainPopulator makeBadlands(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, TerrainDetail bands) {
		float stretch = settings.horizontalScale;

		Noise mask = Noises.perlin(seed.next(), blocks(270, stretch), 3);
		mask = Noises.clamp(mask, 0.35F, 0.65F);
		mask = Noises.map(mask, 0.0F, 1.0F);

		Noise hills = bands.perlinRidge(seed.next(), blocks(275, stretch), 4);
		hills = bands.warpPerlin(hills, seed.next(), blocks(400, stretch), 2, 100.0F * stretch);
		hills = bands.warpPerlin(hills, seed.next(), blocks(18, stretch), 1, 20.0F * stretch);
		hills = Noises.mul(hills, mask);

		float modulation = 0.4F;
		float alpha = 1.0F - modulation;

		Noise mod1 = bands.warpPerlin(hills, seed.next(), blocks(100, stretch), 1, 50.0F * stretch);
		mod1 = Noises.mul(mod1, modulation);
		
		Noise lowFreq = Noises.steps(hills, 4, 0.6F, 0.7F);
		lowFreq = Noises.mul(lowFreq, alpha);
		lowFreq = Noises.add(lowFreq, mod1);
		
		Noise highFreq = Noises.steps(hills, 10, 0.6F, 0.7F);
		highFreq = Noises.mul(highFreq, alpha);
		highFreq = Noises.add(highFreq, mod1);
		
		Noise detail = Noises.add(lowFreq, highFreq);
		detail = Noises.alpha(detail, 0.5F);
		
		Noise scaler = bands.perlin(seed.next(), blocks(200, stretch), 3);
		scaler = Noises.mul(scaler, modulation);
		
		Noise mod2 = Noises.mul(hills, scaler);
		
		Noise shape = Noises.steps(hills, 4, 0.65F, 0.75F, Interpolation.CURVE3);
		shape = Noises.mul(shape, alpha);
		shape = Noises.add(shape, mod2);
		shape = Noises.mul(shape, alpha);
		
		Noise height = Noises.mul(shape, detail);
		height = Noises.mul(height, 0.55F);
		height = Noises.add(height, 0.025F);
		height = Noises.cache2d(height);
		return TerrainPopulator.make(TerrainType.BADLANDS, ground, height, DEFAULT_EROSION, DEFAULT_WEIRDNESS, settings);
	}
	
	// TODO only use erosion + ridge combos that respect continentalness
	public static TerrainPopulator makeTorridonian(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings) {
		return makeTorridonian(seed, ground, settings, TerrainDetail.NONE);
	}

	public static TerrainPopulator makeTorridonian(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, TerrainDetail bands) {
		float stretch = settings.horizontalScale;

		Noise plains = bands.perlin(seed.next(), blocks(100, stretch), 3);
		plains = bands.warpPerlin(plains, seed.next(), blocks(300, stretch), 1, 150.0F * stretch);
		plains = bands.warpPerlin(plains, seed.next(), blocks(20, stretch), 1, 40.0F * stretch);
		plains = Noises.mul(plains, 0.15F);

		Noise hills = bands.perlin(seed.next(), blocks(150, stretch), 4);
		hills = bands.warpPerlin(hills, seed.next(), blocks(300, stretch), 1, 200.0F * stretch);
		hills = bands.warpPerlin(hills, seed.next(), blocks(20, stretch), 2, 20.0F * stretch);
		hills = Noises.boost(hills);

		Noise selector = Noises.perlin(seed.next(), blocks(200, stretch), 3);

		Noise modulation = bands.perlin(seed.next(), blocks(120, stretch), 1);
		modulation = Noises.mul(modulation, 0.25F);

		Noise mask = Noises.perlin(seed.next(), blocks(200, stretch), 1);
		mask = Noises.mul(mask, 0.5F);
		mask = Noises.add(mask, 0.5F);
		
		Noise slope = Noises.constant(0.5F);
		
		Noise blend = Noises.blend(selector, plains, hills, 0.6F, 0.6F);
		blend = Noises.advancedTerrace(blend, modulation, mask, slope, 0.0F, 0.3F, 6, 1);
		Noise height = Noises.boost(blend);
		height = Noises.mul(height, 0.5F);
		height = Noises.cache2d(height);

		Noise weirdness = Noises.negative(blend);
		weirdness = Noises.min(weirdness, Noises.constant(Weirdness.LOW_SLICE_NORMAL_DESCENDING.max() - 0.01F));
		
		return TerrainPopulator.make(TerrainType.HILLS, ground, height, Erosion.LEVEL_5.source(), weirdness, settings);
	}

    private static final int MOUNTAINS_H = 610;
    private static final float MOUNTAINS_V = 1.3F;
    private static final int MOUNTAINS3_H = 600;
    private static final float MOUNTAINS3_V = 1.185F;
	private static TerrainPopulator makeMountains(Terrain terrainType, @Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, float horizontalScale, float verticalScale, boolean makeFancy, boolean legacyScaling, float erosionStrength, TerrainDetail bands) {
		bands = bands.mountain();
		TerrainDetail fixed = bands.fixed();
		int scaleH = legacyScaling ? Math.round(410.0F * settings.horizontalScale) : Math.round(MOUNTAINS_H * settings.horizontalScale);

		Noise height = bands.perlinRidge(seed.next(), scaleH, 4, 2.35F, 1.15F);

		Noise scaler = fixed.perlin(seed.next(), 24, 4);
		scaler = Noises.alpha(scaler, 0.075F);
		
		height = Noises.mul(height, scaler);
		height = fixed.warpPerlin(height, seed.next(), 350, 1, 150.0F);
		if(makeFancy) {
			height = makeFancy(seed, height, erosionStrength, bands);
		}
		height = Noises.cache2d(height);
		return TerrainPopulator.make(terrainType, ground, Noises.mul(height, (legacyScaling ? 0.7F : MOUNTAINS_V) * verticalScale), Erosion.LEVEL_1.source(), Noises.min(Noises.mul(height, Noises.constant(-1.0F)), Noises.constant(-0.08F)), settings);
	}
	
	public static TerrainPopulator makeMountains(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, float horizontalScale, float verticalScale, boolean makeFancy, boolean legacyScaling) { 
		return makeMountains(TerrainType.MOUNTAINS_1, seed, ground, settings, horizontalScale, verticalScale, makeFancy, legacyScaling, 0.65F, TerrainDetail.NONE);
	}

	public static TerrainPopulator[] mountainProfiles(Seed seed, Noise ground, TerrainSettings.Terrain settings, float scale, boolean fancy, boolean legacy, float erosion) {
		return mountainProfiles(seed, ground, settings, scale, fancy, legacy, erosion, TerrainDetail.NONE);
	}

	public static TerrainPopulator[] mountainProfiles(Seed seed, Noise ground, TerrainSettings.Terrain settings, float scale, boolean fancy, boolean legacy, float erosion, TerrainDetail bands) {
		return new TerrainPopulator[] {
			makeMountains(TerrainType.MOUNTAINS_1, seed, ground, settings, 1.0F, scale, fancy, legacy, erosion, bands),
			makeMountains2(seed, ground, settings, scale, fancy, legacy, erosion, bands),
			makeMountains3(seed, ground, settings, scale, fancy, legacy, erosion, bands)
		};
	}
	
	public static TerrainPopulator makeMountainChain(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, float horizontalScale, float verticalScale, boolean makeFancy, boolean legacyScaling) { 
		return makeMountainChain(seed, ground, settings, horizontalScale, verticalScale, makeFancy, legacyScaling, 0.65F);
	}

	public static TerrainPopulator makeMountainChain(Seed seed, Noise ground, TerrainSettings.Terrain settings, float horizontalScale, float verticalScale, boolean makeFancy, boolean legacyScaling, float erosionStrength) {
		return makeMountainChain(seed, ground, settings, horizontalScale, verticalScale, makeFancy, legacyScaling, erosionStrength, TerrainDetail.NONE);
	}

	public static TerrainPopulator makeMountainChain(Seed seed, Noise ground, TerrainSettings.Terrain settings, float horizontalScale, float verticalScale, boolean makeFancy, boolean legacyScaling, float erosionStrength, TerrainDetail bands) {
		return makeMountains(TerrainType.MOUNTAIN_CHAIN, seed, ground, settings, legacyScaling ? horizontalScale : horizontalScale * 2.25F, verticalScale, makeFancy, legacyScaling, erosionStrength, bands);
	}
	
	public static TerrainPopulator makeMountains2(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, float verticalScale, boolean makeFancy, boolean legacyScaling) {
		return makeMountains2(seed, ground, settings, verticalScale, makeFancy, legacyScaling, 0.65F, TerrainDetail.NONE);
	}

	private static TerrainPopulator makeMountains2(Seed seed, Noise ground, TerrainSettings.Terrain settings, float verticalScale, boolean makeFancy, boolean legacyScaling, float erosionStrength, TerrainDetail bands) {
		bands = bands.mountain();
		TerrainDetail fixed = bands.fixed();
		Noise cell = Noises.worleyEdge(seed.next(), legacyScaling ? 360 : Math.round(360 * settings.horizontalScale), EdgeFunction.DISTANCE_2, DistanceFunction.EUCLIDEAN);
		cell = Noises.mul(cell, 1.2F);
		cell = Noises.clamp(cell, 0.0F, 1.0F);
		cell = fixed.warpPerlin(cell, seed.next(), 200, 2, 100.0F);
		
		Noise blur = fixed.perlin(seed.next(), 10, 1);
		blur = Noises.alpha(blur, 0.025F);
		
		Noise surface = fixed.perlinRidge(seed.next(), 125, 4);
		surface = Noises.alpha(surface, 0.37F);
		
		Noise height = Noises.clamp(cell, 0.0F, 1.0F);
		height = Noises.mul(height, blur);
		height = Noises.mul(height, surface);
		height = Noises.pow(height, 1.1F);
		if(makeFancy) { 
			height = makeFancy(seed, height, erosionStrength, bands);
		}
		height = Noises.cache2d(height);
		return TerrainPopulator.make(TerrainType.MOUNTAINS_2, ground, Noises.mul(height, 0.645F * verticalScale), Erosion.LEVEL_2.source(), Noises.min(Noises.mul(height, Noises.constant(-1.0F)), Noises.constant(-0.08F)), settings);
	}
	
    public static TerrainPopulator makeMountains3(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain settings, float verticalScale, boolean makeFancy, boolean legacyScaling) {
		return makeMountains3(seed, ground, settings, verticalScale, makeFancy, legacyScaling, 0.65F, TerrainDetail.NONE);
	}

	private static TerrainPopulator makeMountains3(Seed seed, Noise ground, TerrainSettings.Terrain settings, float verticalScale, boolean makeFancy, boolean legacyScaling, float erosionStrength, TerrainDetail bands) {
		bands = bands.mountain();
		TerrainDetail fixed = bands.fixed();
    	Noise cell = Noises.worleyEdge(seed.next(), legacyScaling ? 400 : Math.round(MOUNTAINS3_H * settings.horizontalScale), EdgeFunction.DISTANCE_2, DistanceFunction.EUCLIDEAN);
    	cell = Noises.mul(cell, 1.2F);
    	cell = Noises.clamp(cell, 0.0F, 1.0F);
        cell = fixed.warpPerlin(cell, seed.next(), 200, 2, 100.0F);

        Noise blur = fixed.perlin(seed.next(), 10, 1);
    	blur = Noises.alpha(blur, 0.025F);
    	
        Noise surface = fixed.perlinRidge(seed.next(), 125, 4);
    	surface = Noises.alpha(surface, 0.37F);
    	
    	Noise mountains = Noises.clamp(cell, 0.0F, 1.0F);
    	mountains = Noises.mul(mountains, blur);
    	mountains = Noises.mul(mountains, surface);
    	mountains = Noises.pow(mountains, 1.1F);
    	
        Noise modulation = fixed.perlin(seed.next(), 50, 1);
    	modulation = Noises.mul(modulation, 0.5F);
    	
        Noise mask = fixed.perlin(seed.next(), 100, 1);
    	mask = Noises.clamp(mask, 0.5F, 0.95F);
    	mask = Noises.map(mask, 0.0F, 1.0F);
    	
    	Noise slope = Noises.constant(0.45F);
    	
    	Noise height = Noises.advancedTerrace(mountains, modulation, mask, slope, 0.20000000298023224F, 0.44999998807907104F, 24, 1);
    	if(makeFancy) {
			height = makeFancy(seed, height, erosionStrength, bands);
    	}
		height = Noises.cache2d(height);
		return TerrainPopulator.make(TerrainType.MOUNTAINS_3, ground, Noises.mul(height, (legacyScaling ? 0.645F : MOUNTAINS3_V) * verticalScale), Erosion.LEVEL_1.source(), Noises.min(Noises.mul(height, Noises.constant(-1.0F)), Noises.constant(-0.08F)), settings);
    }
    
	public static Noise makeFancy(@Deprecated Seed seed, Noise input) {
		return makeFancy(seed, input, 0.65F, TerrainDetail.NONE);
	}

	private static Noise makeFancy(Seed seed, Noise input, float erosionStrength, TerrainDetail bands) {
		TerrainDetail fixed = bands.fixed();
		Domain domain = Domains.direction(
			fixed.perlin(seed.next(), 10, 1),
			Noises.constant(2.0F)
		);
		input = Noises.cacheErosionInput(input);
		Noise erosion = Noises.erosion(input, seed.next(), bands.erosionPasses(), erosionStrength, 128.0F, 0.15F, 3.1F, 0.8F, BlendMode.CONSTANT);
		erosion = Noises.warp(erosion, domain);
		return erosion;
	}
	
	public static TerrainPopulator makeBorder(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain plainsSettings, TerrainSettings.Terrain steppeSettings, float verticalScale) {
		return makeBorder(seed, ground, plainsSettings, steppeSettings, verticalScale, TerrainDetail.NONE);
	}

	public static TerrainPopulator makeBorder(@Deprecated Seed seed, Noise ground, TerrainSettings.Terrain plainsSettings, TerrainSettings.Terrain steppeSettings, float verticalScale, TerrainDetail bands) {
		return makePlains(seed, ground, plainsSettings, steppeSettings, verticalScale, bands);
	}
}
