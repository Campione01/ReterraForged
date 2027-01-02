package raccoonman.reterraforged.world.worldgen.cell.terrain.populator;

import java.util.concurrent.atomic.AtomicReferenceArray;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.RegionConfig;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainDetail;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionModule;
import raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.VolcanoField;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.CellFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseGraph;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;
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
    /** Radius in widths where the centred flank reaches the inversion at .94. */
    private static final float RIM_RADIUS = .0543055F;
    private static final float SHOULDER = .29F;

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
    private final AtomicReferenceArray<Site> sites = new AtomicReferenceArray<>(16);
    @Nullable
    private VolcanoField massifs;

    private record Site(float x, float z, float room, float summit, int seed, boolean shaped) {}

    /** Bound during heightmap construction, before the field samples the land under its flanks. */
    public void preserveSubstrate(VolcanoField field) {
        this.massifs = field;
    }

    /** The four-by-four directory gives neighbouring sites distinct slots even on an alternating border. */
    private Site site(float x, float z) {
        float f = this.centred.regions.censusFrequency();
        int ix = (int) Math.floor(x * f + .15F), iz = (int) Math.floor(z * f + .15F);
        int slot = (ix & 3) + ((iz & 3) << 2);
        Site site = this.sites.get(slot);
        if (site == null || site.x != x || site.z != z) {
            float room = CentredCone.WIDTH_FOR_DISTANCE * this.centred.regions.distanceToNextSite(x, z);
            float width = Math.min(room, this.centred.horizontalScale) * this.centred.regionBlocks;
            float summit = this.centred.summits.compute(x / this.centred.regionBlocks, z / this.centred.regionBlocks, 0);
            int seed = NoiseUtil.hash2D(this.centred.regions.censusSeed(), Math.round(x), Math.round(z));
            site = new Site(x, z, room, summit, seed, this.centred.shapedRim && clearOfMassifs(x, z, width));
            this.sites.set(slot, site);
        }
        return site;
    }

    private boolean clearOfMassifs(float x, float z, float width) {
        float reach = width * SHOULDER;
        return this.massifs == null || !this.massifs.overlapsOriginal((int) Math.floor(x - reach), (int) Math.floor(z - reach),
            (int) Math.ceil(x + reach), (int) Math.ceil(z + reach));
    }

    /**
     * Where the volcanoes stand from {@code WorldRules.CENTRED_VOLCANOES} on.
     *
     * @param regions the regions the volcanoes are chosen for
     * @param blocksPerUnit how many blocks one unit of the recipes' coordinates is long
     * @param topBlockY where the world ends
     * @param shapedRim use the site's own outline above the shoulder
     */
    public record Placement(RegionModule regions, float blocksPerUnit, int topBlockY, boolean shapedRim) {
        public Placement(RegionModule regions, float blocksPerUnit, int topBlockY) {
            this(regions, blocksPerUnit, topBlockY, false);
        }
    }

    /** @param placement null for the original recipe */
    public VolcanoPopulator(Seed seed, RegionConfig region, Levels levels, TerrainSettings.Terrain settings, @Nullable Placement placement) {
        this(seed, region, levels, settings, placement, TerrainDetail.NONE, WorldRules.ORIGINAL);
    }

    public static VolcanoPopulator make(Seed seed, RegionConfig region, Levels levels, TerrainSettings.Terrain settings,
            @Nullable Placement placement, boolean detail) {
        return make(seed, region, levels, settings, placement, detail, WorldRules.ORIGINAL);
    }

    public static VolcanoPopulator make(Seed seed, RegionConfig region, Levels levels, TerrainSettings.Terrain settings,
            @Nullable Placement placement, boolean detail, int rules) {
        TerrainDetail bands = placement == null ? TerrainDetail.NONE
            : TerrainDetail.of(detail, placement.blocksPerUnit(), settings.horizontalScale);
        return new VolcanoPopulator(seed, region, levels, settings, placement, bands, rules);
    }

    private VolcanoPopulator(Seed seed, RegionConfig region, Levels levels, TerrainSettings.Terrain settings,
            @Nullable Placement placement, TerrainDetail bands, int rules) {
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

        Noise lowlands = bands.perlinRidge(seed.next(), 150, 3);
        lowlands = bands.warpPerlin(lowlands, seed.next(), 30, 1, 30.0F);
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
            // The apron sees both reciprocal scales. The outline divides world blocks by the site's width.
            float scale = (1.0F / placement.blocksPerUnit()) * this.frequency;
            this.cone = NoiseGraph.bind(this.cone, rules, scale);
            this.height = NoiseGraph.bind(this.height, rules, scale);
            this.lowlands = NoiseGraph.bind(this.lowlands, rules, scale);
            // RegionModule jitters each site by at most 0.7 cells, leaving at least 0.3 between neighbours.
            float width = Math.min(0.3F * CentredCone.WIDTH_FOR_DISTANCE, settings.horizontalScale) * region.scale();
            float reach = CentredCone.OUTLINE_UNITS / width;
            Domain outline = Domains.domain(NoiseGraph.bind(region.warpX(), rules, reach),
                NoiseGraph.bind(region.warpZ(), rules, reach), Noises.constant(region.warpStrength()));
            this.centred = new CentredCone(placement.regions(), placement.blocksPerUnit(), region.scale(), settings.horizontalScale,
                highestRim, outline, region.warpStrength(), roughness, heightLookup, placement.shapedRim());
        }
    }

    public float weight() {
    	return this.weight;
    }

    @Override
    public void apply(Cell cell, float x, float z) {
        Site site = null;
        float rise = 0.0F;
        float notch = 0.0F;
        if (this.centred != null) {
            site = site(cell.terrainRegionCenterX, cell.terrainRegionCenterZ);
            long section = this.centred.section(site, x, z);
            rise = PosUtil.unpackLeftf(section);
            notch = PosUtil.unpackRightf(section);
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
            limit = site.summit;
            foot = limit * CentredCone.APRON;
            float covered = rise * CentredCone.COVER;
            if (covered < 1.0F) {
                // The ground as the recipe has it, without the part of a cone that happens to stand here.
                float ground = Math.min(this.cone.compute(x, z, 0), this.height.compute(x, z, 0) * CentredCone.APRON);
                foot = ground + (foot - ground) * covered;
            }
            value = foot + limit * (1.0F - CentredCone.APRON) * rise;
            size = this.centred.size(site.room, foot, limit * this.inversionPoint);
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
        // Lower one sector after inversion. It cannot turn the hollow back into a peak.
        if (notch > 0) value -= limit * notch;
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
            Domain outline, float outlineStrength, Domain roughness, Noise summits, boolean shapedRim) {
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

        /** The height of the whole cone above its foot as a share of the recipe's: a region with less room has a lower one. */
        float size(float room, float foot, float rim) {
            return Math.max(0.0F, Math.min(Math.min(room, 1.0F), (this.highestRim - foot) / (rim - foot)));
        }

        /** Rise from foot to summit and the lowering at the breach, in shares of the cone's height. */
        long section(Site site, float x, float z) {
            float width = Math.min(site.room, this.horizontalScale) * this.regionBlocks;
            float outlineUnit = width / OUTLINE_UNITS;
            float roughnessUnit = width / (NEXT_SITE * this.regionBlocks);
            float blockX = x * this.blocksPerUnit;
            float blockZ = z * this.blocksPerUnit;
            float dx = blockX - site.x;
            float dz = blockZ - site.z;
            float reach = width + this.outlineStrength * outlineUnit + ROUGHNESS_STRENGTH * roughnessUnit;
            float distance2 = dx * dx + dz * dz;
            if (distance2 >= 0.5F * reach * reach) {
                return 0L;
            }
            if (site.shaped && distance2 < SHOULDER * width * (SHOULDER * width)) {
                float distance = (float) Math.sqrt(distance2);
                float r = distance / width;
                var shape = VolcanoPopulator.outline(site.seed, dx, dz, distance);
                // Keep the region warp off the headwall. At the lower shoulder it takes over from the rim.
                float blend = fade(.083F, SHOULDER, r);
                float rx = blockX / roughnessUnit, rz = blockZ / roughnessUnit;
                float grain = Math.min(roughnessUnit, width * .0012F);
                grain += (roughnessUnit - grain) * blend;
                dx += this.roughness.getOffsetX(rx, rz, 0) * grain;
                dz += this.roughness.getOffsetZ(rx, rz, 0) * grain;
                if (blend > 0) {
                    float ox = blockX / outlineUnit, oz = blockZ / outlineUnit;
                    dx += this.outline.getOffsetX(ox, oz, 0) * outlineUnit * blend;
                    dz += this.outline.getOffsetZ(ox, oz, 0) * outlineUnit * blend;
                }
                float offset = shape.offset * (1 - fade(.073F, .23F, r));
                if (r > .022F && r < .092F) {
                    // A few blocks of broken rock along the lip. Leave the throat and the outer face alone.
                    float broken = fade(.022F, .036F, r) * (1 - fade(.073F, .092F, r));
                    offset += broken * Math.min(.06F, 3.8F / (RIM_RADIUS * width)) * chips(site.seed, dx, dz);
                }
                float span = width * (1 + offset);
                float share = (dx * dx + dz * dz) / (span * span);
                float notch = shape.drop * fade(0, .00285F, share) * (1 - fade(.067F, .156F, r));
                return PosUtil.packf((profile(share) - APRON) / (1.0F - APRON), notch);
            }
            float outlineX = blockX / outlineUnit;
            float outlineZ = blockZ / outlineUnit;
            float roughX = blockX / roughnessUnit;
            float roughZ = blockZ / roughnessUnit;
            dx += this.outline.getOffsetX(outlineX, outlineZ, 0) * outlineUnit + this.roughness.getOffsetX(roughX, roughZ, 0) * roughnessUnit;
            dz += this.outline.getOffsetZ(outlineX, outlineZ, 0) * outlineUnit + this.roughness.getOffsetZ(roughX, roughZ, 0) * roughnessUnit;
            float share = (dx * dx + dz * dz) / (width * width);
            return PosUtil.packf(share < 0.5F ? (profile(share) - APRON) / (1.0F - APRON) : 0.0F, 0);
        }

        /** What the recipe's noises make of the square of the distance to the cone over that to the next one, up to a half. */
        private static float profile(float share) {
            float curve = 0.5F + 0.5F * NoiseUtil.pow(1.0F - 2.0F * share, FLANK_POWER);
            float value = (curve - FLANK_FOOT) / (1.0F - FLANK_FOOT);
            return value > FLANK_BEND ? value : NoiseUtil.pow(value, 1.0F - FLANK_BEND * (1.0F - value / FLANK_BEND));
        }
    }

    /** Outermost possible displacement of the lake guard, for rejecting whole lattice windows. */
    public static float reserveReach(float width, int padding) {
        return .15F * width + padding + 2 + .020F * width;
    }

    /** Carry the rim's displacement into the lake exclusion, keeping the original buffer beyond the rim. */
    public boolean reserves(float cx, float cz, float dx, float dz, float width, int padding) {
        float reach = .15F * width + padding + 2;
        float d2 = dx * dx + dz * dz;
        if (this.centred == null || !this.centred.shapedRim) return d2 <= reach * reach;
        // The four waves including the slump sum to at most .351.
        float shift = .020F * width;
        float outer = reserveReach(width, padding);
        if (d2 > outer * outer) return false;
        if (d2 <= (reach - shift) * (reach - shift)) return true;
        Site site = site(cx, cz);
        if (!site.shaped) return d2 <= reach * reach;
        float distance = (float) Math.sqrt(d2);
        Outline shape = outline(site.seed, dx, dz, distance);
        return distance <= reach + RIM_RADIUS * width * shape.offset;
    }

    private record Outline(float offset, float drop) {}

    private static float fade(float start, float end, float t) {
        return NoiseUtil.interpHermite(Math.clamp((t - start) / (end - start), 0F, 1F));
    }

    private static float wave(int key, float x, float z) {
        var axis = NoiseUtil.GRAD_2D_24[key & 31];
        return axis.x() * x + axis.y() * z;
    }

    // The direction and its second, third and fifth harmonics are continuous through north.
    private static Outline outline(int key, float dx, float dz, float distance) {
        float inv = 1 / Math.max(1, distance);
        float x = dx * inv, z = dz * inv;
        float x2 = x * x - z * z, z2 = 2 * x * z;
        float x3 = x * x2 - z * z2, z3 = x * z2 + z * x2;
        float a = wave(key, x, z), b = wave(key >>> 7, x2, z2), c = wave(key >>> 14, x3, z3);
        float e = wave(key >>> 21, x2 * x3 - z2 * z3, x2 * z3 + z2 * x3);
        float slump = fade(.18F, .99F, -e);
        float offset = .106F * a + .096F * b + .061F * c + .036F * e - .052F * slump;
        float drop = .009F * (1 + .48F * b - .31F * c + .18F * e) + .077F * fade(.48F, .99F, a);
        return new Outline(offset, drop);
    }

    private static float chips(int seed, float dx, float dz) {
        float x = dx * .34F - dz * .17F, z = dz * .34F + dx * .17F;
        int i = (int) Math.floor(x), j = (int) Math.floor(z);
        float u = NoiseUtil.interpHermite(x - i), v = NoiseUtil.interpHermite(z - j);
        float lo = NoiseUtil.valCoord2D(seed, i, j) * (1 - u) + NoiseUtil.valCoord2D(seed, i + 1, j) * u;
        float hi = NoiseUtil.valCoord2D(seed, i, j + 1) * (1 - u) + NoiseUtil.valCoord2D(seed, i + 1, j + 1) * u;
        return lo * (1 - v) + hi * v;
    }
}
