package raccoonman.reterraforged.world.worldgen.cell.terrain.populator;

import java.util.function.Supplier;

import com.google.common.base.Suppliers;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainDetail;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseGraph;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.noise.module.TerrainNoiseBounds;

public class ArchipelagoPopulator implements CellPopulator {
	private static final int MASK_RANGE = 1 << 16;
	private static final long MASK_AXIS = NoiseRange.of(-MASK_RANGE, MASK_RANGE);
	private final Supplier<Boolean> finiteMasks;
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
	private Noise geometryMushrooms;
	private final boolean extendedRelief;
	private Noise oceanFloorRidge;
	private Noise oceanFloorVariance;
	private Noise summitPerturb;

	public ArchipelagoPopulator(IslandSettings settings, Levels levels, ControlPoints controlPoints) {
		this(settings, levels, controlPoints, 0);
	}

	/** ENHANCED salts every noise with the world seed, so the islands move with it; LEGACY ignores the seed. */
	public ArchipelagoPopulator(IslandSettings settings, Levels levels, ControlPoints controlPoints, int worldSeed) {
		this(settings, levels, controlPoints, worldSeed, false);
	}

	public ArchipelagoPopulator(IslandSettings settings, Levels levels, ControlPoints controlPoints, int worldSeed, boolean outline) {
		this(settings, levels, controlPoints, worldSeed, outline, false);
	}

	public ArchipelagoPopulator(IslandSettings settings, Levels levels, ControlPoints controlPoints, int worldSeed,
			boolean outline, boolean extendedRelief) {
		this(settings, levels, controlPoints, worldSeed, outline, extendedRelief, false, 1.0F);
	}

	public ArchipelagoPopulator(IslandSettings settings, Levels levels, ControlPoints controlPoints, int worldSeed,
			boolean outline, boolean extendedRelief, boolean detail, float global) {
		this(settings, levels, controlPoints, worldSeed, outline, extendedRelief, detail, global, WorldRules.ORIGINAL);
	}

	public ArchipelagoPopulator(IslandSettings settings, Levels levels, ControlPoints controlPoints, int worldSeed,
			boolean outline, boolean extendedRelief, boolean detail, float global, int rules) {
		this.settings = settings;
		this.levels = levels;
		this.controlPoints = controlPoints;
		this.enhanced = settings.generationMode == IslandGenerationMode.ENHANCED;
		this.extendedRelief = extendedRelief && this.enhanced;
		this.coastalJoinEnd = Math.max(controlPoints.coast, NoiseUtil.lerp(controlPoints.shallowOcean, controlPoints.inland, 0.5F));
		int salt = IslandGenerationPolicy.seedSalt(settings.generationMode, worldSeed);

		int size = Math.round(settings.islandSize);
		float hScale = Math.max(0.1F, settings.islandHorizontalScale);
		
		Noise sizeN = Noises.simplex(1273 + salt, Math.max(1, Math.round(size * 3.5F / hScale)), 3);
		sizeN = Noises.warpPerlin(sizeN, 1273 + salt, Math.max(1, Math.round(size * 2.0F / hScale)), 2, size * 0.5F / hScale);
		sizeN = Noises.warpPerlin(sizeN, 4830 + salt, Math.max(1, Math.round(size * 0.5F / hScale)), 1, size * 0.3F / hScale);
		if (this.enhanced && outline) {
			sizeN = Noises.warpPerlin(sizeN, 8932 + salt, Math.max(1, Math.round(size * 0.08F / hScale)), 2, size * 0.15F / hScale);
		}
		sizeN = Noises.clamp(sizeN, 0.0F, 1.0F);
		this.sizeNoise = sizeN;
		
		Noise densityN = Noises.simplex(9735 + salt, 4000, 3);
		densityN = Noises.warpPerlin(densityN, 9735 + salt, 2000, 2, 1000.0F);
		densityN = Noises.clamp(densityN, 0.0F, 1.0F);
		this.densityNoise = densityN;
		
		// Island siting, beach coverage and landform selection keep their own scales.
		float sizeFactor = size / 200.0F;
		TerrainDetail relief = TerrainDetail.of(detail, global, sizeFactor / hScale);
		Noise ridge = relief.perlinRidge(4829 + salt, Math.max(1, Math.round(size * 1.6F / hScale)), 4, 2.1F, 0.82F);
		ridge = relief.warpPerlin(ridge, 4830 + salt, Math.max(1, Math.round(size * 0.9F / hScale)), 2, size * 0.35F / hScale);
		ridge = Noises.clamp(ridge, 0.0F, 1.0F);
		this.ridgeHeight = ridge;
		
		Noise hills = relief.billow(3811 + salt, Math.max(1, Math.round(size * 0.35F / hScale)), 3, 2.25F, 0.55F);
		hills = relief.warpPerlin(hills, 3812 + salt, Math.max(1, Math.round(size * 0.7F / hScale)), 1, size * 0.2F / hScale);
		hills = Noises.clamp(hills, 0.0F, 1.0F);
		this.hillHeight = hills;
		
		Noise volcano = relief.perlinRidge(6721 + salt, Math.max(1, Math.round(size * 0.45F / hScale)), 3, 2.4F, 0.9F);
		volcano = Noises.powCurve(volcano, 1.8F);
		volcano = Noises.clamp(volcano, 0.0F, 1.0F);
		this.volcanoHeight = volcano;
		
		this.mountainSelector = Noises.clamp(Noises.simplex(11867 + salt, Math.max(1, Math.round(size * 1.25F / hScale)), 2), 0.0F, 1.0F);
		this.volcanoSelector = Noises.clamp(Noises.simplex(22193 + salt, Math.max(1, Math.round(size * 1.75F / hScale)), 2), 0.0F, 1.0F);
		if (this.extendedRelief) {
			var shelf = TerrainDetail.of(detail, global, sizeFactor * hScale);
			this.oceanFloorRidge = shelf.perlinRidge(2718 + salt, Math.max(1, Math.round(size * 0.10F * hScale)), 3, 2.0F, 0.85F);
			this.oceanFloorVariance = TerrainDetail.of(detail, global, sizeFactor).simplex(3141 + salt, Math.max(1, Math.round(size * 2.2F)), 2);
			this.summitPerturb = shelf.simplex(5107 + salt, Math.max(1, Math.round(size * 0.4F * hScale)), 2);
		}
		if (this.enhanced) {
			this.beachVariance = Noises.simplex(5541 + salt, Math.max(1, Math.round(size * 0.15F / hScale)), 2);
			this.baseTerrainDetail = relief.simplex(7712 + salt, Math.max(1, Math.round(size * 0.1F / hScale)), 3);
			this.mountainGullies = relief.perlinRidge(9912 + salt, Math.max(1, Math.round(size * 0.06F / hScale)), 3, 2.2F, 0.8F);
			this.mushroomSelector = Noises.worley(31627 + salt, IslandGenerationPolicy.mushroomSelectorScale(settings.islandSize, settings.islandHorizontalScale));
			this.geometryMushrooms = this.mushroomSelector;
			if (outline) {
				Noise wide = Noises.warpPerlin(this.mushroomSelector, 31637 + salt,
					Math.max(1, Math.round(size * 2.0F / hScale)), 2, size * 0.5F / hScale);
				this.mushroomSelector = Noises.warpPerlin(wide, 31649 + salt,
					Math.max(1, Math.round(size * 0.08F / hScale)), 2, size * 0.15F / hScale);
			}
		}

		this.islandErosion = Erosion.LEVEL_4.source();
		this.islandWeirdness = Weirdness.MID_SLICE_NORMAL_DESCENDING.source();
		this.beachErosion = Erosion.LEVEL_4.source();
		this.beachWeirdness = Weirdness.MID_SLICE_NORMAL_DESCENDING.source();
		// IslandBlender passes the terrain coordinates, including the reciprocal global scale.
		if (rules >= NoiseGraph.WIDE_LATTICES) bind(rules, 1.0F / global);
		this.finiteMasks = Suppliers.memoize(() -> this.finiteMasks(MASK_AXIS, MASK_AXIS));
	}

	private void bind(int rules, float scale) {
		this.sizeNoise = NoiseGraph.bind(this.sizeNoise, rules, scale);
		this.densityNoise = NoiseGraph.bind(this.densityNoise, rules, scale);
		this.ridgeHeight = NoiseGraph.bind(this.ridgeHeight, rules, scale);
		this.hillHeight = NoiseGraph.bind(this.hillHeight, rules, scale);
		this.volcanoHeight = NoiseGraph.bind(this.volcanoHeight, rules, scale);
		this.mountainSelector = NoiseGraph.bind(this.mountainSelector, rules, scale);
		this.volcanoSelector = NoiseGraph.bind(this.volcanoSelector, rules, scale);
		if (this.extendedRelief) {
			this.oceanFloorRidge = NoiseGraph.bind(this.oceanFloorRidge, rules, scale);
			this.oceanFloorVariance = NoiseGraph.bind(this.oceanFloorVariance, rules, scale);
			this.summitPerturb = NoiseGraph.bind(this.summitPerturb, rules, scale);
		}
		if (this.enhanced) {
			this.beachVariance = NoiseGraph.bind(this.beachVariance, rules, scale);
			this.baseTerrainDetail = NoiseGraph.bind(this.baseTerrainDetail, rules, scale);
			this.mountainGullies = NoiseGraph.bind(this.mountainGullies, rules, scale);
			this.geometryMushrooms = NoiseGraph.bind(this.geometryMushrooms, rules, scale);
			this.mushroomSelector = NoiseGraph.bind(this.mushroomSelector, rules, scale);
		}
	}

	public boolean extendedRelief() {
		return this.extendedRelief;
	}

	public boolean isEnhanced() {
		return this.enhanced;
	}

	public IslandSettings censusSettings() { return this.settings; }
	public ControlPoints censusPoints() { return this.controlPoints; }
	public float censusJoinEnd() { return this.coastalJoinEnd; }
	public Noise censusSize() { return this.sizeNoise; }
	public Noise censusDensity() { return this.densityNoise; }

	/** A zero mask still multiplies its other operand. Check both before using that shortcut. */
	public boolean censusMasksFinite(long boxX, long boxZ) {
		return NoiseRange.within(boxX, MASK_RANGE) && NoiseRange.within(boxZ, MASK_RANGE) ? this.finiteMasks.get()
			: this.finiteMasks(boxX, boxZ);
	}

	/** The same for all positions up to a distance from the origin on either axis. False when it is not known. */
	public boolean censusMasksFinite(float reach) {
		return reach <= MASK_RANGE && this.finiteMasks.get();
	}

	/** The zero point of the density mask, in values of the density noise. */
	public float censusDensityThreshold() {
		return NoiseUtil.clamp(1.0F - this.settings.islandDensity * 0.8F, 0.05F, 0.98F);
	}

	/** Even a fade that can only raise dry land must have a finite target. */
	public boolean censusReliefFinite(long boxX, long boxZ) {
		return finite(this.mountainSelector, boxX, boxZ)
			&& finite(this.volcanoSelector, boxX, boxZ)
			&& finite(this.hillHeight, boxX, boxZ)
			&& finite(this.ridgeHeight, boxX, boxZ)
			&& finite(this.volcanoHeight, boxX, boxZ)
			&& (!this.extendedRelief || (finite(this.oceanFloorRidge, boxX, boxZ)
				&& finite(this.oceanFloorVariance, boxX, boxZ) && finite(this.summitPerturb, boxX, boxZ)))
			&& (!this.enhanced || (finite(this.mountainGullies, boxX, boxZ) && finite(this.baseTerrainDetail, boxX, boxZ)));
	}

	private static boolean finite(Noise noise, long boxX, long boxZ) {
		return NoiseRange.finite(TerrainNoiseBounds.of(noise, boxX, boxZ, 0, false));
	}

	/** Either zero mask is sufficient to rule out every island column in the box. */
	public boolean inactive(long boxX, long boxZ) {
		if (!this.censusMasksFinite(boxX, boxZ)) return false;
		float threshold = NoiseUtil.clamp(1.0F - this.settings.islandDensity * 0.8F, 0.05F, 0.98F);
		if (!Float.isFinite(threshold)) return false;
		return NoiseRange.hi(NoiseRange.bound(this.densityNoise, boxX, boxZ, 0)) <= threshold
			|| NoiseRange.hi(NoiseRange.bound(this.sizeNoise, boxX, boxZ, 0)) <= 0.5F;
	}

	/** Bound the actual product of the shape and density masks, including the submerged island shelf. */
	public boolean remainsSubmerged(long boxX, long boxZ, float oceanHigh, float water, boolean geometry) {
		// Even a zero mask multiplies the other mask at the point sampler. Certify both inputs,
		// including the optional beach perturbation, before taking a zero-factor shortcut.
		if (!this.censusMasksFinite(boxX, boxZ)) return false;
		float threshold = NoiseUtil.clamp(1.0F - this.settings.islandDensity * 0.8F, 0.05F, 0.98F);
		if (!Float.isFinite(threshold)) return false;
		long density = NoiseRange.bound(this.densityNoise, boxX, boxZ, 0);
		if (NoiseRange.hi(density) <= threshold) return true;
		long size = NoiseRange.bound(this.sizeNoise, boxX, boxZ, 0);
		if (NoiseRange.hi(size) <= 0.5F) return true;
		if (this.extendedRelief) return false;
		if (!NoiseRange.finite(density) || !NoiseRange.finite(size)) return false;
		float fade = NoiseUtil.clamp((1.0F - threshold) * 0.5F, 0.04F, 0.12F);
		float alpha = smoothUpper(0.5F, 1, NoiseRange.hi(size)) * smoothUpper(threshold, threshold + fade, NoiseRange.hi(density));
		if (alpha <= 0.001F) return true;
		float width = NoiseUtil.clamp(Math.max(0.05F, this.settings.beachWidth), 0.05F, 0.45F);
		float shelfEnd = NoiseUtil.clamp(width * 0.65F, 0.04F, 0.35F);
		if (!geometry || !(alpha <= shelfEnd) || !Float.isFinite(this.settings.beachCoverage)
				|| !Float.isFinite(this.levels.ground)) return false;
		// beachEnd is strictly above shelfEnd. A geometry sample never enters the mountain branch
		// here and its beach alpha is exactly zero. The shelf and optional coastal fade are lerps
		// between nonnegative finite heights. Allow the cubic weight and both rounded lerps to overshoot.
		int depth = Math.max(2, Math.round(4.0F + this.settings.offshoreDepth * 10.0F));
		float high = Math.max(oceanHigh, this.levels.water(-depth));
		return high + 64 * Math.ulp(4 * Math.max(high, water)) <= water;
	}

	private boolean finiteMasks(long boxX, long boxZ) {
		return finite(this.densityNoise, boxX, boxZ)
			&& finite(this.sizeNoise, boxX, boxZ)
			&& (!this.enhanced || finite(this.beachVariance, boxX, boxZ));
	}

	private static float smoothUpper(float low, float high, float value) {
		float alpha = NoiseUtil.clamp((value - low) / (high - low), 0, 1);
		return NoiseRange.hi(NoiseRange.hermite(NoiseRange.of(0, alpha)));
	}

	/** A legacy island skips overground terrain. The enhanced fade is exactly zero past its upper endpoint. */
	public float overgroundCutoff() {
		if (!this.enhanced) return Float.NEGATIVE_INFINITY;
		if (this.settings.generationMode != IslandGenerationMode.ENHANCED) return Float.POSITIVE_INFINITY;
		float oceanEnd = Math.max(this.controlPoints.deepOcean, this.controlPoints.islandCoast);
		float start = Math.min(this.controlPoints.deepOcean, oceanEnd - IslandGenerationPolicy.MIN_FADE_WIDTH);
		float end = Math.max(oceanEnd, this.coastalJoinEnd);
		return end > start && Float.isFinite(end - start) ? end : Float.POSITIVE_INFINITY;
	}

	@Override
	public void apply(Cell cell, float x, float z) {
		float coastalWeight = this.coastalWeight(cell);
		if (coastalWeight <= 0.0F) {
			return;
		}
		this.apply(cell, x, z, coastalWeight, this.sizeNoise.compute(x, z, 0), this.densityNoise.compute(x, z, 0));
	}

	/** apply for a batch that has already sampled censusSize and censusDensity at the position. */
	public void applySampled(Cell cell, float x, float z, float sizeValue, float densityValue) {
		float coastalWeight = this.coastalWeight(cell);
		if (coastalWeight <= 0.0F) {
			return;
		}
		this.apply(cell, x, z, coastalWeight, sizeValue, densityValue);
	}

	private float coastalWeight(Cell cell) {
		return this.enhanced ? IslandGenerationPolicy.continentFade(this.settings.generationMode, cell.continentEdge,
			this.controlPoints.deepOcean, this.controlPoints.islandCoast, this.coastalJoinEnd) : 1.0F;
	}

	private void apply(Cell cell, float x, float z, float coastalWeight, float sizeValue, float densityValue) {
		float densityThreshold = this.censusDensityThreshold();
		
		float shapeAlpha = smoothStep(0.5F, 1.0F, sizeValue);
		float densityFade = NoiseUtil.clamp((1.0F - densityThreshold) * 0.5F, 0.04F, 0.12F);
		float densityAlpha = smoothStep(densityThreshold, densityThreshold + densityFade, densityValue);
		float islandAlpha = shapeAlpha * densityAlpha;
		if (cell.seabedHeight < 0.0F && islandAlpha > 0.0F) {
			cell.seabedHeight *= 1.0F - smoothStep(0.0F, 0.001F, islandAlpha * coastalWeight);
		}
		if (islandAlpha <= 0.001F) {
			return;
		}
		
		float beachWidth = NoiseUtil.clamp(Math.max(0.05F, this.settings.beachWidth), 0.05F, this.extendedRelief ? 0.50F : 0.45F);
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
		if (this.enhanced && IslandGenerationPolicy.isMushroomEligible(cell.terrain)) {
			// CoastalProfile reads the mountain flag. Keep its original rock mask when the biome border moves.
			Noise selector = geometry ? this.geometryMushrooms : this.mushroomSelector;
			if (IslandGenerationPolicy.isMushroomIsland(this.settings.generationMode, cell.terrain,
					selector.compute(x, z, 0), this.settings.mushroomIslandChance)) {
				cell.terrain = TerrainType.MUSHROOM_FIELDS;
			}
		}

		if (this.extendedRelief) IslandGenerationPolicy.classifyShore(cell, this.levels, this.controlPoints);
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
