package raccoonman.reterraforged.world.worldgen.cell.terrain.populator;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

public class ArchipelagoPopulator implements CellPopulator {
	private IslandSettings settings;
	private Levels levels;
	private ControlPoints controlPoints;
	
	private Noise sizeNoise;
	private Noise densityNoise;
	private Noise ridgeHeight;
	private Noise hillHeight;
	private Noise volcanoHeight;
	private Noise mountainSelector;
	private Noise volcanoSelector;
	private Noise islandErosion;
	private Noise islandWeirdness;
	private Noise beachErosion;
	private Noise beachWeirdness;
	// ENHANCED only (IslandGenerationMode): fade next to continents, varied beaches, gullied mountains, base detail, mushroom islands.
	private final boolean enhanced;
	private final float coastalJoinEnd;
	private Noise beachVariance;
	private Noise baseTerrainDetail;
	private Noise mountainGullies;
	private Noise mushroomSelector;
	private Noise regionNoise;
	private Noise oceanFloorRidge;
	private Noise oceanFloorVariance;
	private Noise summitPerturb;

	public ArchipelagoPopulator(IslandSettings settings, Levels levels, ControlPoints controlPoints) {
		this(settings, levels, controlPoints, 0);
	}

	private final boolean extendedRelief;

	public ArchipelagoPopulator(IslandSettings settings, Levels levels, ControlPoints controlPoints, long worldSeed) {
		this(settings, levels, controlPoints, worldSeed, false);
	}

	/** ENHANCED salts every noise with the terrain seed; LEGACY ignores the seed. */
	public ArchipelagoPopulator(IslandSettings settings, Levels levels, ControlPoints controlPoints, long worldSeed, boolean extendedRelief) {
		this.extendedRelief = extendedRelief && settings.generationMode == IslandGenerationMode.ENHANCED;
		this.settings = settings.copy();
		this.levels = levels;
		this.controlPoints = controlPoints;
		this.enhanced = settings.generationMode == IslandGenerationMode.ENHANCED;
		this.coastalJoinEnd = Math.max(controlPoints.coast, NoiseUtil.lerp(controlPoints.shallowOcean, controlPoints.inland, 0.5F));
		int salt = IslandGenerationPolicy.seedSalt(settings.generationMode, worldSeed);

		int size = Math.round(settings.islandSize);
		float hScale = Math.max(0.1F, settings.islandHorizontalScale);
		
		Noise sizeN = Noises.simplex(1273 + salt, Math.max(1, Math.round(size * 3.5F / hScale)), 3);
		sizeN = Noises.warpPerlin(sizeN, 1273 + salt, Math.max(1, Math.round(size * 2.0F / hScale)), 2, size * 0.5F / hScale);
		sizeN = Noises.warpPerlin(sizeN, 4830 + salt, Math.max(1, Math.round(size * 0.5F / hScale)), 1, size * 0.3F / hScale);
		if (this.enhanced) {
			// Add finer-scale coves and headlands without changing the historical LEGACY coastline.
			sizeN = Noises.warpPerlin(sizeN, 8932 + salt, Math.max(1, Math.round(size * 0.08F / hScale)), 2, size * 0.15F / hScale);
		}
		sizeN = Noises.clamp(sizeN, 0.0F, 1.0F);
		this.sizeNoise = sizeN;
		
		Noise densityN = Noises.simplex(9735 + salt, 4000, 3);
		densityN = Noises.warpPerlin(densityN, 9735 + salt, 2000, 2, 1000.0F);
		densityN = Noises.clamp(densityN, 0.0F, 1.0F);
		this.densityNoise = densityN;
		
		Noise ridge = Noises.perlinRidge(4829 + salt, Math.max(1, Math.round(size * 1.6F / hScale)), 4, 2.1F, 0.82F);
		ridge = Noises.warpPerlin(ridge, 4830 + salt, Math.max(1, Math.round(size * 0.9F / hScale)), 2, size * 0.35F / hScale);
		ridge = Noises.clamp(ridge, 0.0F, 1.0F);
		this.ridgeHeight = ridge;
		
		Noise hills = Noises.billow(3811 + salt, Math.max(1, Math.round(size * 0.35F / hScale)), 3, 2.25F, 0.55F);
		hills = Noises.warpPerlin(hills, 3812 + salt, Math.max(1, Math.round(size * 0.7F / hScale)), 1, size * 0.2F / hScale);
		hills = Noises.clamp(hills, 0.0F, 1.0F);
		this.hillHeight = hills;
		
		Noise volcano = Noises.perlinRidge(6721 + salt, Math.max(1, Math.round(size * 0.45F / hScale)), 3, 2.4F, 0.9F);
		volcano = Noises.powCurve(volcano, 1.8F);
		volcano = Noises.clamp(volcano, 0.0F, 1.0F);
		this.volcanoHeight = volcano;
		
		this.mountainSelector = Noises.clamp(Noises.simplex(11867 + salt, Math.max(1, Math.round(size * 1.25F / hScale)), 2), 0.0F, 1.0F);
		this.volcanoSelector = Noises.clamp(Noises.simplex(22193 + salt, Math.max(1, Math.round(size * 1.75F / hScale)), 2), 0.0F, 1.0F);
		if (this.enhanced && this.settings.macroDensityPercentage < 1.0F) {
			Noise region = Noises.simplex(1492 + salt, 12000, 2);
			this.regionNoise = Noises.warpPerlin(region, 1492 + salt, 4000, 2, 2000.0F);
		}
		if (this.extendedRelief) {
			this.oceanFloorRidge = Noises.perlinRidge(2718 + salt, Math.max(1, Math.round(size * 0.10F * hScale)), 3, 2.0F, 0.85F);
			this.oceanFloorVariance = Noises.simplex(3141 + salt, Math.max(1, Math.round(size * 2.2F)), 2);
			this.summitPerturb = Noises.simplex(5107 + salt, Math.max(1, Math.round(size * 0.4F * hScale)), 2);
		}
		if (this.enhanced) {
			this.beachVariance = Noises.simplex(5541 + salt, Math.max(1, Math.round(size * 0.15F / hScale)), 2);
			this.baseTerrainDetail = Noises.simplex(7712 + salt, Math.max(1, Math.round(size * 0.1F / hScale)), 3);
			this.mountainGullies = Noises.perlinRidge(9912 + salt, Math.max(1, Math.round(size * 0.06F / hScale)), 3, 2.2F, 0.8F);
			this.mushroomSelector = Noises.worley(31627 + salt, IslandGenerationPolicy.mushroomSelectorScale(settings.islandSize, settings.islandHorizontalScale));
		}

		this.islandErosion = Erosion.LEVEL_4.source();
		this.islandWeirdness = Weirdness.MID_SLICE_NORMAL_DESCENDING.source();
		this.beachErosion = Erosion.LEVEL_4.source();
		this.beachWeirdness = Weirdness.MID_SLICE_NORMAL_DESCENDING.source();
	}

	public boolean isEnhanced() {
		return this.enhanced;
	}

	@Override
	public void apply(Cell cell, float x, float z) {
		float coastalWeight = 1.0F;
		if (this.enhanced) {
			coastalWeight = IslandGenerationPolicy.continentFade(this.settings.generationMode, cell.continentEdge,
				this.controlPoints.deepOcean, this.controlPoints.islandCoast, this.coastalJoinEnd);
			if (coastalWeight <= 0.0F) {
				return;
			}
		}
		float sizeValue = this.sizeNoise.compute(x, z, 0);
		float densityValue = this.densityNoise.compute(x, z, 0);
		float densityThreshold = NoiseUtil.clamp(1.0F - this.settings.islandDensity * 0.8F, 0.05F, 0.98F);
		
		float shapeAlpha = smoothStep(0.5F, 1.0F, sizeValue);
		float densityFade = NoiseUtil.clamp((1.0F - densityThreshold) * 0.5F, 0.04F, 0.12F);
		float densityAlpha = smoothStep(densityThreshold, densityThreshold + densityFade, densityValue);
		if (this.enhanced && this.settings.macroDensityPercentage < 1.0F) {
			float threshold = NoiseUtil.lerp(1.05F, -0.25F, this.settings.macroDensityPercentage);
			float region = NoiseUtil.clamp(this.regionNoise.compute(x, z, 0), 0.0F, 1.0F);
			densityAlpha *= smoothStep(threshold, threshold + 0.25F, region);
		}
		float islandAlpha = shapeAlpha * densityAlpha;
		if (cell.seabedHeight < 0.0F && islandAlpha > 0.0F) {
			cell.seabedHeight *= 1.0F - smoothStep(0.0F, 0.001F, islandAlpha * coastalWeight);
		}
		if (islandAlpha <= 0.001F) {
			return;
		}
		
		float beachWidth = NoiseUtil.clamp(this.settings.beachWidth, 0.05F, this.extendedRelief ? 0.50F : 0.45F);
		float beachCoverage = NoiseUtil.clamp(this.settings.beachCoverage, 0.0F, 1.0F);
		float shelfEnd = NoiseUtil.clamp(beachWidth * 0.65F, 0.04F, 0.35F);
		float beachEnd = NoiseUtil.clamp(shelfEnd + beachWidth * (0.5F + beachCoverage * 1.5F), shelfEnd + 0.05F, 0.85F);
		if (this.enhanced) {
			float ebbFlow = this.beachVariance.compute(x, z, 0) * beachWidth * 0.2F;
			beachEnd = NoiseUtil.clamp(beachEnd + ebbFlow, shelfEnd + 0.02F, 0.85F);
		}

		float oceanHeight = cell.height;
		int offshoreDepth = Math.max(2, Math.round(4.0F + this.settings.offshoreDepth * 10.0F));
		float shelfTarget = Math.max(oceanHeight, this.levels.water(-offshoreDepth));
		float shelfAlpha = smoothStep(0.0F, shelfEnd, islandAlpha);
		float shelfHeight = NoiseUtil.lerp(oceanHeight, shelfTarget, shelfAlpha);
		if (this.extendedRelief && islandAlpha < shelfEnd && shelfHeight < this.levels.water) {
			float fade = smoothStep(0.0F, shelfEnd * 0.3F, islandAlpha)
				* (1.0F - smoothStep(shelfEnd * 0.8F, shelfEnd, islandAlpha));
			float strength = NoiseUtil.lerp(1.5F, 6.0F, this.oceanFloorVariance.compute(x, z, 0));
			float ridge = NoiseUtil.clamp(this.oceanFloorRidge.compute(x, z, 0), 0.0F, 1.0F);
			shelfHeight = Math.min(this.levels.water, shelfHeight + ridge * strength * fade * this.levels.unit);
		}
		
		float beachAlpha = smoothStep(shelfEnd, beachEnd, islandAlpha);
		float beachHeight = NoiseUtil.lerp(shelfHeight, this.levels.ground, beachAlpha);
		
		float mountainAlpha = 0.0F, mountainGate = 0.0F, volcanoGate = 0.0F, mountainValue = 0.0F;
		float islandHeight = beachHeight;
		boolean geometry = cell instanceof Cell.GeometrySample;
		if (!geometry || islandAlpha > beachEnd) {
			float mountainStart = NoiseUtil.clamp(beachEnd + 0.08F, 0.22F, 0.9F);
			float mountainEnd = Math.max(mountainStart + 0.08F, 0.72F);
			mountainAlpha = smoothStep(mountainStart, mountainEnd, islandAlpha);
			mountainGate = chanceMask(this.mountainSelector, this.settings.mountainChance, x, z);
			volcanoGate = chanceMask(this.volcanoSelector, this.settings.volcanoChance, x, z);
			float hillValue = this.hillHeight.compute(x, z, 0) * (0.15F + mountainGate * 0.55F);
			float ridgeValue = this.ridgeHeight.compute(x, z, 0) * mountainGate;
			float volcanoValue = this.volcanoHeight.compute(x, z, 0) * volcanoGate;
			mountainValue = NoiseUtil.clamp(hillValue * 0.35F + ridgeValue * 0.5F + volcanoValue * 0.75F, 0.0F, 1.0F);
			if (this.enhanced) {
				float gullies = this.mountainGullies.compute(x, z, 0) * mountainAlpha * 0.35F;
				mountainValue = Math.max(0.0F, mountainValue - gullies);
			}

			float baseHeight = this.settings.islandHeight * (0.015F + this.settings.islandBaseScale * 0.08F);
			float reliefHeight = mountainValue * mountainAlpha * this.settings.islandHeight * this.settings.islandVerticalScale * 0.3F;
			float targetHeight = this.levels.ground + baseHeight + reliefHeight;
			if (this.enhanced) {
				targetHeight += this.baseTerrainDetail.compute(x, z, 0) * this.settings.islandHeight * 0.08F;
			}
			float landAlpha = smoothStep(beachEnd, 1.0F, islandAlpha);
			if (this.extendedRelief && landAlpha > 0.0F) {
				// Shape the existing relief, not the footprint: keep the local volcano and gully masks.
				float summit = smoothStep(0.5F, 0.95F, landAlpha);
				float drift = (this.summitPerturb.compute(x, z, 0) - 0.5F) * 0.42F * summit;
				float dome = NoiseUtil.lerp(0.30F, landAlpha * landAlpha, landAlpha);
				targetHeight += reliefHeight * (dome - 1.0F + drift) * mountainGate;
			}
			islandHeight = NoiseUtil.lerp(beachHeight, targetHeight, landAlpha);
		}
		if (coastalWeight < 1.0F) {
			// Fade the finished relief onto the existing coast. A landform can build a shoulder, but cannot dig one out.
			cell.height = NoiseUtil.lerp(oceanHeight, Math.max(oceanHeight, islandHeight), coastalWeight);
			cell.coastalIslandRelief = cell.height - oceanHeight;
			if (oceanHeight > this.levels.water || cell.height <= this.levels.water) {
				return;
			}
		} else {
			cell.height = islandHeight;
		}
		cell.continentEdge = Math.max(cell.continentEdge, continentEdge(islandAlpha, shelfEnd, beachEnd));
		
		if (islandAlpha < shelfEnd) {
			cell.terrain = TerrainType.SHALLOW_OCEAN;
		} else if (islandAlpha < beachEnd) {
			cell.terrain = TerrainType.ISLAND_BEACH;
		} else if (mountainAlpha > 0.35F && mountainValue > 0.35F && (mountainGate > 0.1F || volcanoGate > 0.2F)) {
			cell.terrain = TerrainType.ISLAND_MOUNTAINS;
		} else {
			cell.terrain = TerrainType.ISLAND;
		}
		if (this.enhanced && IslandGenerationPolicy.isMushroomIsland(this.settings.generationMode, cell.terrain, this.mushroomSelector.compute(x, z, 0), this.settings.mushroomIslandChance)) {
			cell.terrain = TerrainType.MUSHROOM_FIELDS;
		}

		if (this.extendedRelief) {
			IslandGenerationPolicy.classifyShore(cell, this.levels, this.controlPoints);
		}

		if (!geometry && (this.extendedRelief ? cell.height > this.levels.water : islandAlpha >= shelfEnd)) {
			if (cell.terrain == TerrainType.ISLAND_BEACH) {
				cell.erosion = this.beachErosion.compute(x, z, 0);
				cell.weirdness = this.beachWeirdness.compute(x, z, 0);
			} else {
				cell.erosion = this.islandErosion.compute(x, z, 0);
				cell.weirdness = this.islandWeirdness.compute(x, z, 0);
			}
		}
	}
	
	private float continentEdge(float islandAlpha, float shelfEnd, float beachEnd) {
		if (islandAlpha < shelfEnd) {
			float alpha = smoothStep(0.0F, shelfEnd, islandAlpha);
			return NoiseUtil.lerp(this.controlPoints.deepOcean, this.controlPoints.shallowOcean, alpha);
		}
		if (islandAlpha < beachEnd) {
			float alpha = smoothStep(shelfEnd, beachEnd, islandAlpha);
			return NoiseUtil.lerp(this.controlPoints.shallowOcean, this.controlPoints.coast, alpha);
		}
		float alpha = smoothStep(beachEnd, 1.0F, islandAlpha);
		return NoiseUtil.lerp(this.controlPoints.coast, this.controlPoints.inland, alpha);
	}
	
	private static float chanceMask(Noise selector, float chance, float x, float z) {
		chance = NoiseUtil.clamp(chance, 0.0F, 1.0F);
		if (chance <= 0.0F) {
			return 0.0F;
		}
		if (chance >= 1.0F) {
			return 1.0F;
		}
		float threshold = 1.0F - chance;
		return smoothStep(threshold, Math.min(1.0F, threshold + 0.2F), selector.compute(x, z, 0));
	}
	
	private static float smoothStep(float min, float max, float value) {
		if (max <= min) {
			return value >= max ? 1.0F : 0.0F;
		}
		float alpha = NoiseUtil.clamp((value - min) / (max - min), 0.0F, 1.0F);
		return alpha * alpha * (3.0F - 2.0F * alpha);
	}
}
