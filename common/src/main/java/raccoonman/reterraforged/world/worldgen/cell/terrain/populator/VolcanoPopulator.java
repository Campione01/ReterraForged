package raccoonman.reterraforged.world.worldgen.cell.terrain.populator;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.RegionConfig;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionModule;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.CellFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.util.Seed;

/**
 * Volcanoes on low ground. In the original recipe the cones have cells of their own, so a region holds a part of one by chance. With a
 * {@link Placement} each region has one whole cone in its middle instead.
 */
public class VolcanoPopulator implements CellPopulator, WeightedPopulator {
    // The flank of a cone, from the square of the distance to it over that to the next one.
    private static final float FLANK_POWER = 11.0F;
    private static final float FLANK_FOOT = 0.475F;
    private static final float FLANK_BEND = 0.5F;
    private static final int ROUGHNESS_SCALE = 15;
    private static final int ROUGHNESS_OCTAVES = 2;
    private static final float ROUGHNESS_STRENGTH = 10.0F;
    private static final float LOWLANDS_HEIGHT = 0.1F;
    private static final float MAX_HEIGHT = 0.65F;

    private Noise cone;
    private Noise height;
    private Noise lowlands;
    private float inversionPoint;
    private float blendLower;
    private float blendUpper;
    private float blendRange;
    private float bias;
    private Terrain inner;
    private Terrain outer;

    private float weight;
    private float frequency;
    private float verticalScale;

    @Nullable
    private final CentredCone centred;

    /**
     * Where the volcanoes stand from {@code WorldRules.CENTRED_VOLCANOES} on.
     *
     * @param regions the regions the volcanoes are chosen for
     * @param blocksPerUnit how many blocks one unit of the recipes' coordinates is long
     * @param topBlockY where the world ends
     */
    public record Placement(RegionModule regions, float blocksPerUnit, int topBlockY) {
    }

    /** Even a cone with no room for its rim keeps its apron and the lowlands underneath. */
    public static double maximumFoot(TerrainSettings.Terrain settings, int seaLevel, int units, double gain) {
        float base = Math.min(seaLevel, units) * settings.baseScale;
        return base + units * (MAX_HEIGHT * CentredCone.APRON + LOWLANDS_HEIGHT) * settings.verticalScale * gain;
    }

    /** @param placement null for the original recipe */
    public VolcanoPopulator(Seed seed, RegionConfig region, Levels levels, TerrainSettings.Terrain settings, @Nullable Placement placement) {
        float midpoint = 0.3F;
        float range = 0.3F;
        Noise heightLookup = Noises.perlin(seed.next(), 2, 1);
        heightLookup = Noises.map(heightLookup, 0.45F, MAX_HEIGHT);

        Noise heightNoise = Noises.worley(region.seed(), region.scale(), CellFunction.NOISE_LOOKUP, DistanceFunction.EUCLIDEAN, heightLookup);
        heightNoise = Noises.warp(heightNoise, region.warpX(), region.warpZ(), region.warpStrength());
        this.height = heightNoise;

        Domain roughness = Domains.domainPerlin(seed.next(), ROUGHNESS_SCALE, ROUGHNESS_OCTAVES, ROUGHNESS_STRENGTH);
        Noise cone = Noises.worleyEdge(region.seed(), region.scale(), EdgeFunction.DISTANCE_2_DIV, DistanceFunction.EUCLIDEAN);
        cone = Noises.invert(cone);
        cone = Noises.warp(cone, region.warpX(), region.warpZ(), region.warpStrength());
        cone = Noises.powCurve(cone, FLANK_POWER);
        cone = Noises.clamp(cone, FLANK_FOOT, 1.0F);
        cone = Noises.map(cone, 0.0F, 1.0F);
        cone = Noises.gradient(cone, 0.0F, FLANK_BEND, FLANK_BEND);
        cone = Noises.warp(cone, roughness);
        cone = Noises.mul(cone, this.height);

        this.cone = cone;

        Noise lowlands = Noises.perlinRidge(seed.next(), 150, 3);
        lowlands = Noises.warpPerlin(lowlands, seed.next(), 30, 1, 30.0F);
        lowlands = Noises.mul(lowlands, LOWLANDS_HEIGHT);

        this.lowlands = lowlands;
        this.inversionPoint = 0.94F;
        this.blendLower = midpoint - range / 2.0F;
        this.blendUpper = this.blendLower + range;
        this.blendRange = this.blendUpper - this.blendLower;
        this.outer = TerrainType.VOLCANO;
        this.inner = TerrainType.VOLCANO_PIPE;
        this.bias = levels.ground * settings.baseScale;

        this.weight = settings.weight;
        this.frequency = 1.0F / settings.horizontalScale;
        this.verticalScale = settings.verticalScale;

        if (placement == null) {
            this.centred = null;
        } else {
            float highestRim = this.verticalScale > 0.0F
                ? (levels.scale(placement.topBlockY() - CentredCone.CLEAR_BLOCKS) - this.bias) / this.verticalScale - LOWLANDS_HEIGHT : Float.MAX_VALUE;
            Domain outline = Domains.domain(region.warpX(), region.warpZ(), Noises.constant(region.warpStrength()));
            this.centred = new CentredCone(placement.regions(), placement.blocksPerUnit(), region.scale(), settings.horizontalScale,
                highestRim, outline, region.warpStrength(), roughness, heightLookup);
        }
    }

    public float weight() {
    	return this.weight;
    }

    @Override
    public void apply(Cell cell, float x, float z) {
        float room = 0.0F;
        float rise = 0.0F;
        if (this.centred != null) {
            room = this.centred.room(cell);
            rise = this.centred.rise(cell, x, z, room);
        }
        // The region's warp noises belong to the shape too, and only the position can stretch them.
        x *= this.frequency;
        z *= this.frequency;
        float value;
        float limit;
        // What the cone stands on, and its height as a share of the recipe's.
        float foot = 0.0F;
        float size = 1.0F;
        if (this.centred == null) {
            value = this.cone.compute(x, z, 0);
            limit = this.height.compute(x, z, 0);
        } else {
            limit = this.centred.summit(cell);
            foot = limit * CentredCone.APRON;
            float covered = rise * CentredCone.COVER;
            if (covered < 1.0F) {
                // The ground as the recipe has it, without the part of a cone that happens to stand here.
                float ground = Math.min(this.cone.compute(x, z, 0), this.height.compute(x, z, 0) * CentredCone.APRON);
                foot = ground + (foot - ground) * covered;
            }
            value = foot + limit * (1.0F - CentredCone.APRON) * rise;
            size = this.centred.size(room, foot, limit * this.inversionPoint);
        }
        float maxHeight = limit * this.inversionPoint;
        cell.weirdness = Weirdness.LOW_SLICE_NORMAL_DESCENDING.mid();
        cell.erosion = Erosion.LEVEL_4.mid();
        float lowlands;
        if (value > maxHeight) {
            float steepnessModifier = 1.0F;
            float delta = (value - maxHeight) * steepnessModifier;
            float range = limit - maxHeight;
            float alpha = delta / range;
            if (alpha > 0.925F) {
                cell.terrain = this.inner;
            }
            value = maxHeight - maxHeight / 5.0F * alpha;
            // The original leaves a small step where a low crater begins.
            lowlands = this.centred == null ? 0.0F : this.lowlandsShare(maxHeight);
        } else {
            if (value < this.blendUpper) {
                cell.terrain = this.outer;
            }
            lowlands = this.lowlandsShare(value);
        }
        value = foot + (value - foot) * size;
        if (lowlands > 0.0F) {
            value += this.lowlands.compute(x, z, 0) * lowlands;
        }
        cell.height = this.bias + value * this.verticalScale;
    }

    /** How much of the low ground still shows at this height of the cone. */
    private float lowlandsShare(float value) {
        if (value < this.blendLower) {
            return 1.0F;
        }
        return value < this.blendUpper ? 1.0F - (value - this.blendLower) / this.blendRange : 0.0F;
    }

    public static void modifyVolcanoType(Cell cell, Levels levels) {
        if (cell.terrain == TerrainType.VOLCANO_PIPE && (cell.height < levels.water || cell.riverMask < 0.85F)) {
            cell.terrain = TerrainType.VOLCANO;
        }
    }

    /**
     * The cone of the recipe around the site of a region, in a cell that is as wide as the region has room for. Heights are those of the
     * recipe before its vertical scale.
     *
     * @param highestRim no crater's rim rises above it
     * @param outline bends the cone's outline
     * @param outlineStrength the strength of the outline's warp, which moves a place by half of it at most on each axis
     * @param summits by the place of a site among the others
     */
    private record CentredCone(RegionModule regions, float blocksPerUnit, float regionBlocks, float horizontalScale, float highestRim,
            Domain outline, float outlineStrength, Domain roughness, Noise summits) {
        /** The least air above a crater's rim. */
        static final int CLEAR_BLOCKS = 32;
        /** The ground between the cones as a share of their summits: a cone falls no lower than this before its cell ends. */
        static final float APRON = profile(0.5F);
        /** The cone hides the forms of the ground below it from this part of its height on, as a factor. */
        static final float COVER = 4.0F;
        /** So many cells lie between the middle of a cell and the next site. */
        private static final float NEXT_SITE = 0.8F;
        /**
         * A cone falls to a tenth of its height within about a third of its width. Of the distance to the nearest other site that much is
         * half, which is where the region ends.
         */
        private static final float WIDTH_FOR_DISTANCE = 1.4F;
        /** The width of a cone in units of the outline's warp. With fewer of them the warp pulls the craters into slits. */
        private static final float OUTLINE_UNITS = 2750.0F;

        /** The widest cone that fits a region, as a share of the region size. */
        float room(Cell cell) {
            return WIDTH_FOR_DISTANCE * this.regions.distanceToNextSite(cell.terrainRegionCenterX, cell.terrainRegionCenterZ);
        }

        float summit(Cell cell) {
            return this.summits.compute(cell.terrainRegionCenterX / this.regionBlocks, cell.terrainRegionCenterZ / this.regionBlocks, 0);
        }

        /** The height of the whole cone above its foot as a share of the recipe's: a region with less room has a lower one. */
        float size(float room, float foot, float rim) {
            return Math.max(0.0F, Math.min(Math.min(room, 1.0F), (this.highestRim - foot) / (rim - foot)));
        }

        /** How far a place, in the coordinates of the recipes, has risen from the foot of the cone, 0, to its middle, 1. */
        float rise(Cell cell, float x, float z, float room) {
            float width = Math.min(room, this.horizontalScale) * this.regionBlocks;
            float outlineUnit = width / OUTLINE_UNITS;
            float roughnessUnit = width / (NEXT_SITE * this.regionBlocks);
            float blockX = x * this.blocksPerUnit;
            float blockZ = z * this.blocksPerUnit;
            float dx = blockX - cell.terrainRegionCenterX;
            float dz = blockZ - cell.terrainRegionCenterZ;
            float reach = width + this.outlineStrength * outlineUnit + ROUGHNESS_STRENGTH * roughnessUnit;
            if (dx * dx + dz * dz >= 0.5F * reach * reach) {
                return 0.0F;
            }
            float outlineX = blockX / outlineUnit;
            float outlineZ = blockZ / outlineUnit;
            float roughX = blockX / roughnessUnit;
            float roughZ = blockZ / roughnessUnit;
            dx += this.outline.getOffsetX(outlineX, outlineZ, 0) * outlineUnit + this.roughness.getOffsetX(roughX, roughZ, 0) * roughnessUnit;
            dz += this.outline.getOffsetZ(outlineX, outlineZ, 0) * outlineUnit + this.roughness.getOffsetZ(roughX, roughZ, 0) * roughnessUnit;
            float share = (dx * dx + dz * dz) / (width * width);
            return share < 0.5F ? (profile(share) - APRON) / (1.0F - APRON) : 0.0F;
        }

        /** What the recipe's noises make of the square of the distance to the cone over that to the next one, up to a half. */
        private static float profile(float share) {
            float curve = 0.5F + 0.5F * NoiseUtil.pow(1.0F - 2.0F * share, FLANK_POWER);
            float value = (curve - FLANK_FOOT) / (1.0F - FLANK_FOOT);
            return value > FLANK_BEND ? value : NoiseUtil.pow(value, 1.0F - FLANK_BEND * (1.0F - value / FLANK_BEND));
        }
    }
}
