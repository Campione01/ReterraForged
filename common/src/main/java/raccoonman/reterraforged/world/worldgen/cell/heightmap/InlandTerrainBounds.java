package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Supplier;

import com.google.common.base.Suppliers;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.continent.advanced.AdvancedContinentGenerator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Blender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.ArchipelagoPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionModule;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionSelector;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.Box;
import raccoonman.reterraforged.world.worldgen.noise.module.TerrainNoiseBounds;

/** The proof belongs to the same continent, region locator, registered ground and terrain blender as the point sampler. */
public final class InlandTerrainBounds implements Heightmap.OceanCoverage {
    private static final int REUSABLE_RANGE = 1 << 16;
    private static final NoiseRange REUSABLE_AXIS = new NoiseRange(-REUSABLE_RANGE, REUSABLE_RANGE);
    private static final Box REUSABLE_BOX = new Box(REUSABLE_AXIS, REUSABLE_AXIS);

    private final Heightmap.OceanCoverage ocean;
    private final CellPopulator terrain;
    private final CellPopulator region;
    private final AdvancedContinentGenerator continent;
    private final Levels levels;
    private final ControlPoints points;
    private final float deepBranch, shallowBranch, coastBranch, inlandBranch, coastHeight, shallowHeight;
    private final float terrainFrequency;
    private final Noise beachNoise;
    private final CoastalProfile profile;
    private final float shoreDepth;
    private final boolean independentRegions;
    private final RegionModule locator;
    private final RegionSelector selector;
    private final CellPopulator border;
    private final CellPopulator mountains;
    private final Blender land;
    private final ArchipelagoPopulator archipelago;
    private record Reusable(IdentityHashMap<CellPopulator, NoiseRange> relief, NoiseRange selection) {}
    private final Supplier<Reusable> reusable;

    InlandTerrainBounds(Heightmap.OceanCoverage ocean, CellPopulator terrain, CellPopulator region,
            AdvancedContinentGenerator continent, Levels levels, ControlPoints points, float terrainFrequency,
            Noise beachNoise, RegionModule locator, RegionSelector selector, CellPopulator border, CellPopulator mountains,
            Blender land, List<CellPopulator> recipes, ArchipelagoPopulator archipelago,
            CoastalProfile profile, float shoreDepth, boolean independentRegions) {
        this.ocean = ocean;
        this.terrain = terrain;
        this.region = region;
        this.continent = continent;
        this.levels = levels;
        this.points = points;
        this.deepBranch = points.deepOcean;
        this.shallowBranch = points.shallowOcean;
        this.coastBranch = points.coast;
        this.inlandBranch = points.inland;
        this.coastHeight = levels.water;
        this.shallowHeight = Math.max(0, levels.water(-7));
        this.terrainFrequency = terrainFrequency;
        this.beachNoise = beachNoise;
        this.profile = profile;
        this.shoreDepth = shoreDepth;
        this.independentRegions = independentRegions;
        this.locator = locator;
        this.selector = selector;
        this.border = border;
        this.mountains = mountains;
        this.land = land;
        this.archipelago = archipelago;
        // Ordinary world generation never enters the proof or evaluates its graph bounds.
        this.reusable = Suppliers.memoize(() -> {
            var relief = new IdentityHashMap<CellPopulator, NoiseRange>();
            for (CellPopulator recipe : recipes) cacheRelief(relief, recipe);
            cacheRelief(relief, border);
            cacheRelief(relief, mountains);
            return new Reusable(relief, land.selection(REUSABLE_BOX, false));
        });
    }

    @Override
    public boolean submerged(int x0, int z0, int x1, int z1) {
        return this.ocean.submerged(x0, z0, x1, z1);
    }

    /** Every column in the half-open rectangle must be finite, above water, and above the shallow-ocean threshold. */
    public static boolean provesDryLand(Heightmap map, int x0, int z0, int x1, int z1) {
        return x0 < x1 && z0 < z1 && map.oceanCoverage() instanceof InlandTerrainBounds bounds
            && bounds.certifies(map, x0, z0, x1, z1);
    }

    public static Heightmap.OceanCoverage oceanFor(Heightmap map) {
        var ocean = map.oceanCoverage();
        return ocean instanceof InlandTerrainBounds bounds && !bounds.matches(map) ? null : ocean;
    }

    // A caller can construct another Heightmap from its public record components, replacing any callback.
    private boolean matches(Heightmap map) {
        return map.terrain() == this.terrain && map.region() == this.region && map.continent() == this.continent
            && map.levels() == this.levels && map.controlPoints() == this.points && map.beachNoise() == this.beachNoise
            && map.terrainFrequency() == this.terrainFrequency && map.coastalProfile() == this.profile
            && map.shoreDepth() == this.shoreDepth && Float.isFinite(this.levels.water);
    }

    private boolean certifies(Heightmap map, int x0, int z0, int x1, int z1) {
        if (!this.independentRegions || !matches(map)) return false;
        var blocks = new Box(new NoiseRange(x0, x1 - 1), new NoiseRange(z0, z1 - 1));
        if (this.points.deepOcean != this.deepBranch || this.points.coast != this.coastBranch || this.points.shallowOcean != this.shallowBranch
                || this.points.inland != this.inlandBranch || this.levels.water != this.coastHeight
                || !(this.deepBranch <= this.shallowBranch && this.inlandBranch > this.shallowBranch && this.coastBranch > this.shallowBranch)) return false;
        float edge = this.continent.lowerCoastEdge(blocks, this.shallowBranch);
        if (!(edge > this.shallowBranch)) return false;
        var box = blocks.scale(this.terrainFrequency);
        if (this.archipelago != null && !(edge > this.archipelago.overgroundCutoff()) && !this.archipelago.inactive(box)) return false;
        float minLandWeight = Math.min(1, (edge - this.shallowBranch) / (this.inlandBranch - this.shallowBranch));
        // The actual ocean recipe underneath the land blend is shallow-to-coast, constant coast,
        // or absent once the land branch is selected outright.
        NoiseRange coast = null;
        if (edge <= this.inlandBranch) {
            coast = NoiseRange.point(this.coastHeight);
            if (edge <= this.coastBranch) {
                float t = (edge - this.shallowBranch) / (this.coastBranch - this.shallowBranch);
                var weight = NoiseRange.hermite(new NoiseRange(t, 1));
                var shelf = NoiseRange.point(this.shallowHeight).plus(weight.times(this.coastHeight - this.shallowHeight));
                coast = coast.hull(shelf);
            }
        }
        var mountains = this.height(this.mountains, box, false);
        var regions = this.locator.heightBounds(blocks, this.selector, pop -> this.height(pop, box, false));
        var select = box.within(REUSABLE_RANGE) ? this.reusable.get().selection() : this.land.selection(box, false);
        var regional = this.regionalHeight(regions, box, false);
        if (dry(this.land.heightBounds(regional, mountains, select), minLandWeight, coast)) return true;
        // Only unresolved blocks pay for local selector and recipe intervals.
        select = this.land.selection(box, true);
        if (dry(this.land.heightBounds(regional, mountains, select), minLandWeight, coast)) return true;
        if (regions != null) {
            regional = this.regionalHeight(regions, box, true);
            if (dry(this.land.heightBounds(regional, mountains, select), minLandWeight, coast)) return true;
            if (regions.selected().lo() <= this.levels.water || coast != null) {
                regions = this.locator.heightBounds(blocks, this.selector, pop -> this.height(pop, box, true));
                regional = this.regionalHeight(regions, box, true);
                return dry(this.land.heightBounds(regional, mountains, select), minLandWeight, coast);
            }
        }
        return false;
    }

    private boolean dry(NoiseRange heights, float minLandWeight, NoiseRange coast) {
        if (!heights.finite() || !(heights.lo() > this.coastHeight)) return false;
        // The native sampler rejects a height whose conversion to block units overflows binary32.
        float upper = coast == null ? heights.hi() : heights.hi() + 8 * Math.ulp(4 * heights.hi());
        if (!Float.isFinite((float) (upper * (double) this.levels.worldHeight))) return false;
        if (coast == null) return true;
        if (coast.lo() == coast.hi()) return this.coastHeight + minLandWeight * (heights.lo() - this.coastHeight) > this.coastHeight;
        return coast.blend(heights, new NoiseRange(minLandWeight, 1)).lo() > this.coastHeight;
    }

    private NoiseRange regionalHeight(RegionModule.Heights sites, Box box, boolean local) {
        if (sites == null || !sites.edge().finite()) return NoiseRange.UNKNOWN;
        var edge = sites.edge();
        if (edge.lo() == 1 && edge.hi() == 1) return sites.selected();
        var lower = this.height(this.border, box, local);
        if (edge.lo() == 0 && edge.hi() == 0) return lower;
        return lower.blend(sites.selected(), edge);
    }

    private static void cacheRelief(IdentityHashMap<CellPopulator, NoiseRange> relief, CellPopulator recipe) {
        if (recipe instanceof TerrainPopulator pop) {
            relief.put(pop, TerrainNoiseBounds.of(pop.height(), REUSABLE_BOX, 0, false));
        }
    }

    private NoiseRange height(CellPopulator recipe, Box box, boolean local) {
        if (!(recipe instanceof TerrainPopulator pop) || !pop.type().isOverground() || pop.type().isCoast()) {
            return NoiseRange.UNKNOWN;
        }
        float base = TerrainNoiseBounds.constantGround(pop.base()) * pop.baseScale();
        if (!Float.isFinite(base)) return NoiseRange.UNKNOWN;
        var h = !local && box.within(REUSABLE_RANGE) ? this.reusable.get().relief().get(pop)
            : TerrainNoiseBounds.of(pop.height(), box, 0, local);
        if (h == null || !h.finite()) return NoiseRange.UNKNOWN;
        h = h.times(pop.heightScale()).plus(NoiseRange.point(base));
        return h.finite() ? new NoiseRange(Math.max(0, h.lo()), Math.max(0, h.hi())) : NoiseRange.UNKNOWN;
    }
}
