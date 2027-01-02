package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

import com.google.common.base.Suppliers;
import org.jetbrains.annotations.Nullable;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.continent.advanced.AdvancedContinentGenerator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Blender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.ArchipelagoPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.RegionalMountainPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionCrossFade;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionFadeBounds;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionModule;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionSelector;
import raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.VolcanoField;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.AffineDomain;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineBox;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineForm;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineNoise;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineSpectrum;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineWork;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;
import raccoonman.reterraforged.world.worldgen.noise.module.TerrainNoiseBounds;

/** The proof belongs to the same continent, region locator, registered ground and terrain blender as the point sampler. */
public final class InlandTerrainBounds implements Heightmap.OceanCoverage {
    private static final int REUSABLE_RANGE = 1 << 16;
    private static final long REUSABLE_AXIS = NoiseRange.of(-REUSABLE_RANGE, REUSABLE_RANGE);

    private final Heightmap.OceanCoverage ocean;
    private final CellPopulator terrain;
    private final CellPopulator region;
    private final AdvancedContinentGenerator continent;
    private final Levels levels;
    private final ControlPoints points;
    private final float deepBranch, shallowBranch, coastBranch, inlandBranch, coastHeight, shallowHeight;
    private final float deepOceanUpper;
    private final int worldHeight, waterY;
    private final float terrainFrequency;
    private final Noise beachNoise;
    private final CoastalProfile profile;
    private final float shoreDepth;
	private final TerrainCeiling ceiling;
    /** Null where the legacy border lies between the regions. */
    private final RegionCrossFade fade;
    private final RegionModule locator;
    private final RegionSelector selector;
    private final CellPopulator border;
    private final CellPopulator mountains;
    private final Blender land;
    private final ArchipelagoPopulator archipelago;
    /** Bounds that hold for every box within REUSABLE_RANGE, each a {@link NoiseRange}. */
    private record Reusable(IdentityHashMap<CellPopulator, Long> relief, long selection) {}
    private final Supplier<Reusable> reusable;

    InlandTerrainBounds(Heightmap.OceanCoverage ocean, CellPopulator terrain, CellPopulator region,
            AdvancedContinentGenerator continent, Levels levels, ControlPoints points, float terrainFrequency,
            Noise beachNoise, RegionModule locator, RegionSelector selector, CellPopulator border, CellPopulator mountains,
            Blender land, List<CellPopulator> recipes, ArchipelagoPopulator archipelago,
            CoastalProfile profile, float shoreDepth, RegionCrossFade fade) {
        this(ocean, terrain, region, continent, levels, points, terrainFrequency, beachNoise, locator, selector,
            border, mountains, land, recipes, archipelago, profile, shoreDepth, fade, Float.NaN, null);
    }

    InlandTerrainBounds(Heightmap.OceanCoverage ocean, CellPopulator terrain, CellPopulator region,
            AdvancedContinentGenerator continent, Levels levels, ControlPoints points, float terrainFrequency,
            Noise beachNoise, RegionModule locator, RegionSelector selector, CellPopulator border, CellPopulator mountains,
            Blender land, List<CellPopulator> recipes, ArchipelagoPopulator archipelago,
            CoastalProfile profile, float shoreDepth, RegionCrossFade fade, float deepOceanUpper, TerrainCeiling ceiling) {
		this.ceiling = ceiling;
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
        this.deepOceanUpper = deepOceanUpper;
        this.worldHeight = levels.worldHeight;
        this.waterY = levels.waterY;
        this.terrainFrequency = terrainFrequency;
        this.beachNoise = beachNoise;
        this.profile = profile;
        this.shoreDepth = shoreDepth;
        this.fade = fade;
        this.locator = locator;
        this.selector = selector;
        this.border = border;
        this.mountains = mountains;
        this.land = land;
        this.archipelago = archipelago;
        // Ordinary world generation never enters the proof or evaluates its graph bounds.
        this.reusable = Suppliers.memoize(() -> {
            var relief = new IdentityHashMap<CellPopulator, Long>();
            for (CellPopulator recipe : recipes) cacheRelief(relief, recipe);
            cacheRelief(relief, border);
			if (mountains instanceof RegionalMountainPopulator chain) {
				cacheRelief(relief, chain.profiles().low());
				cacheRelief(relief, chain.profiles().center());
				cacheRelief(relief, chain.profiles().high());
				for (var profiles : selector.mountainRegions()) {
					cacheRelief(relief, profiles.low());
					cacheRelief(relief, profiles.high());
				}
			} else {
				cacheRelief(relief, mountains);
			}
            return new Reusable(relief, land.selection(REUSABLE_AXIS, REUSABLE_AXIS, false));
        });
    }

    @Override
    public boolean submerged(int x0, int z0, int x1, int z1) {
        return this.ocean.submerged(x0, z0, x1, z1);
    }

    /** Every column in the half-open rectangle must be finite, above water, and above the shallow-ocean threshold. */
    public static boolean provesDryLand(Heightmap map, int x0, int z0, int x1, int z1) {
        return x0 < x1 && z0 < z1 && map.oceanCoverage() instanceof InlandTerrainBounds bounds
            && bounds.certifies(map, x0, z0, x1, z1, false, null);
    }

    /** Reuse the region scratch of one attachment worker across its rectangles. */
    public static final class DryPaths {
        private final Heightmap map;
        private final RegionModule.Heights heights = new RegionModule.Heights();
        private final RegionFadeBounds fade;

        public DryPaths(Heightmap map) {
            this.map = map;
            this.fade = map.oceanCoverage() instanceof InlandTerrainBounds bounds && bounds.fade != null
                ? new RegionFadeBounds(bounds.fade, false) : null;
        }

        public boolean test(int x0, int z0, int x1, int z1) {
            return x0 < x1 && z0 < z1 && this.map.oceanCoverage() instanceof InlandTerrainBounds bounds
                && bounds.certifies(this.map, x0, z0, x1, z1, false, this);
        }
    }

    /**
     * On reset cells in this half-open rectangle, applyTerrainForFilters yields a normalized
     * height in [0, 32] and a finite terrainRegionEdge. This can include submerged columns.
     * The caller must separately prove ownership, overlay effects, filter arithmetic and shore finish.
     */
    public static boolean provesFilterInputEnvelope(Heightmap map, int x0, int z0, int x1, int z1) {
        return map != null && x0 < x1 && z0 < z1 && map.oceanCoverage() instanceof InlandTerrainBounds bounds
            && bounds.certifies(map, x0, z0, x1, z1, true, null);
    }

    public static Heightmap.OceanCoverage oceanFor(Heightmap map) {
        var ocean = map.oceanCoverage();
        return ocean instanceof InlandTerrainBounds bounds && !bounds.matches(map) ? null : ocean;
    }

    /**
     * At a zero shelf the native continent edge never enters the ocean branch. Even at zero,
     * ContinentLerper3 ends with COAST and ContinentLerper2 runs the land recipe. The only
     * remaining source of an ocean tag is the archipelago. Below full fade weight it can set
     * that tag only above water. Neither such a knot nor a blend of four high knots seeds the
     * marine flood in CoastalProfile.
     */
    static boolean noMarineSeeds(Heightmap map) {
        if (!(map.oceanCoverage() instanceof InlandTerrainBounds b) || b.shallowBranch != 0 || b.deepBranch != 0
                || !(b.inlandBranch >= b.coastBranch && b.coastBranch > 0)
                || b.continent.getClass() != AdvancedContinentGenerator.class || !b.matches(map) || !b.parametersMatch()
                || b.ceiling != null && !(b.ceiling.start() > b.coastHeight)) return false;
        var islands = b.archipelago;
        return islands == null || islands.isEnhanced() && islands.censusPoints() == b.points
            && IslandGenerationPolicy.continentFade(islands.censusSettings().generationMode, 0, b.deepBranch,
                b.points.islandCoast, islands.censusJoinEnd()) < 1;
    }

    /** Ownership needs just the raw waterline. Here the continent, region and mountain selector have already
     * been sampled, so only the heights of the selected recipes need bounding. */
    static InlandTerrainBounds ownership(Heightmap map) {
        if (!(map.oceanCoverage() instanceof InlandTerrainBounds bounds) || !bounds.matches(map)
                || !bounds.supportsQuery(true)
                || bounds.fade != null && bounds.archipelago != null && !bounds.archipelago.isEnhanced()
                || bounds.ceiling != null && !(bounds.ceiling.start() > bounds.coastHeight)) return null;
        return bounds;
    }

    long mountainRange() { return height(mountains, REUSABLE_AXIS, REUSABLE_AXIS, false); }

    long borderRange() { return height(border, REUSABLE_AXIS, REUSABLE_AXIS, false); }

    boolean canBoundLand(Cell cell, float x, float z) {
        return cell.continentEdge > shallowBranch && (archipelago == null || cell.continentEdge > archipelago.overgroundCutoff())
            && Math.abs(x) <= REUSABLE_RANGE && Math.abs(z) <= REUSABLE_RANGE;
    }

    float recipeFloor(TerrainPopulator recipe) {
        long range = height(recipe, REUSABLE_AXIS, REUSABLE_AXIS, false);
        return NoiseRange.finite(range) ? NoiseRange.lo(range) : Float.NaN;
    }

    boolean aboveWater(Cell cell, float x, float z, float select, float shore, long mountain, long borderHeight) {
        if (!canBoundLand(cell, x, z)) return false;
        long heights = mountain;
        if (!(select > land.censusHigh())) {
            float edge = cell.terrainRegionEdge;
            if (fade != null && edge != 1) return false;
            long regional = borderHeight;
            if (edge != 0) {
                long site = height(selector.get(cell.terrainRegionId), REUSABLE_AXIS, REUSABLE_AXIS, false);
                regional = edge == 1 ? site : NoiseRange.blend(borderHeight, site, NoiseRange.point(edge));
            }
            heights = select < land.censusLow() ? regional : land.heightBounds(regional, mountain, NoiseRange.point(select));
        }
        return NoiseRange.finite(heights) && aboveWater(cell, shore, NoiseRange.lo(heights));
    }

    boolean aboveWater(Cell cell, float shore, float low) {
        // At a fixed ocean height and nonnegative shore weight the rounded lerp grows with the land height.
        if (!Float.isFinite(low) || !(low > coastHeight)) return false;
        return cell.continentEdge > inlandBranch || shore >= 0 && NoiseUtil.lerp(cell.height, low, shore) > coastHeight;
    }

    // A caller can construct another Heightmap from its public record components, replacing any callback.
    private boolean matches(Heightmap map) {
        return map.terrain() == this.terrain && map.region() == this.region && map.continent() == this.continent
            && map.levels() == this.levels && map.controlPoints() == this.points && map.beachNoise() == this.beachNoise
            && map.terrainFrequency() == this.terrainFrequency && map.coastalProfile() == this.profile
            && map.ceiling() == this.ceiling && map.shoreDepth() == this.shoreDepth && Float.isFinite(this.levels.water);
    }

    private boolean certifies(Heightmap map, int x0, int z0, int x1, int z1, boolean filterInput, DryPaths paths) {
        if (filterInput && map.volcanoes() != null && map.volcanoes().intersects(x0, z0, x1, z1)) return false;
        if (!matches(map)) return false;
        // ShoreProfile.deepen only changes depths d in (0, shoreDepth). Even twice that
        // depth leaves room above zero after rounding, and the result stays below water.
        if (filterInput && (!supportsQuery() || !(this.shoreDepth >= 0 && this.shoreDepth < this.coastHeight * 0.25F))) return false;
        long blocksX = NoiseRange.of(x0, x1 - 1), blocksZ = NoiseRange.of(z0, z1 - 1);
        if (this.points.deepOcean != this.deepBranch || this.points.coast != this.coastBranch || this.points.shallowOcean != this.shallowBranch
                || this.points.inland != this.inlandBranch || this.levels.water != this.coastHeight
                || !(this.deepBranch <= this.shallowBranch && this.inlandBranch > this.shallowBranch && this.coastBranch > this.shallowBranch)) return false;
        float edge = this.continent.lowerCoastEdge(blocksX, blocksZ, this.shallowBranch);
        if (!(edge > this.shallowBranch)) return false;
        long boxX = NoiseRange.scale(blocksX, this.terrainFrequency), boxZ = NoiseRange.scale(blocksZ, this.terrainFrequency);
        if (this.archipelago != null && !(edge > this.archipelago.overgroundCutoff()) && !this.archipelago.inactive(boxX, boxZ)) return false;
        float minLandWeight = Math.min(1, (edge - this.shallowBranch) / (this.inlandBranch - this.shallowBranch));
        // The actual ocean recipe underneath the land blend is shallow-to-coast, constant coast,
        // or absent once the land branch is selected outright.
        boolean coastal = edge <= this.inlandBranch;
        long coast = NoiseRange.point(this.coastHeight);
        if (edge <= this.coastBranch) {
            float t = (edge - this.shallowBranch) / (this.coastBranch - this.shallowBranch);
            long weight = NoiseRange.hermite(NoiseRange.of(t, 1));
            long shelf = NoiseRange.plus(NoiseRange.point(this.shallowHeight), NoiseRange.scale(weight, this.coastHeight - this.shallowHeight));
            coast = NoiseRange.hull(coast, shelf);
        }
        long mountains = this.height(this.mountains, boxX, boxZ, false);
        var regions = paths == null ? new RegionModule.Heights() : paths.heights;
        var blend = paths != null ? paths.fade : this.fade == null ? null : new RegionFadeBounds(this.fade, false);
        boolean located = this.located(blocksX, blocksZ, pop -> this.height(pop, boxX, boxZ, false), regions, blend);
        // Modifier reads the region edge even when the mountain branch supplies the entire height.
        if (filterInput && (!located || !NoiseRange.finite(regions.edge()))) return false;
        long select = reusable(boxX, boxZ) ? this.reusable.get().selection() : this.land.selection(boxX, boxZ, false);
        long regional = located ? this.regionalHeight(regions, boxX, boxZ, false) : NoiseRange.UNKNOWN;
        if (accepts(this.land.heightBounds(regional, mountains, select), minLandWeight, coastal, coast, filterInput)) return true;
        // Only unresolved blocks pay for local selector and recipe intervals.
        select = this.land.selection(boxX, boxZ, true);
        if (accepts(this.land.heightBounds(regional, mountains, select), minLandWeight, coastal, coast, filterInput)) return true;
        if (located) {
            regional = this.regionalHeight(regions, boxX, boxZ, true);
            if (accepts(this.land.heightBounds(regional, mountains, select), minLandWeight, coastal, coast, filterInput)) return true;
            if (NoiseRange.lo(regions.selected()) <= this.levels.water || coastal) {
                located = this.located(blocksX, blocksZ, pop -> this.height(pop, boxX, boxZ, true), regions, blend);
                regional = located ? this.regionalHeight(regions, boxX, boxZ, true) : NoiseRange.UNKNOWN;
                return accepts(this.land.heightBounds(regional, mountains, select), minLandWeight, coastal, coast, filterInput);
            }
        }
        return false;
    }

    private boolean located(long blocksX, long blocksZ, ToLongFunction<CellPopulator> heights, RegionModule.Heights out, RegionFadeBounds blend) {
        return blend == null ? this.locator.heightBounds(blocksX, blocksZ, this.selector, heights, out)
            : blend.heightBounds(blocksX, blocksZ, heights, out);
    }

    private static boolean reusable(long boxX, long boxZ) {
        return NoiseRange.within(boxX, REUSABLE_RANGE) && NoiseRange.within(boxZ, REUSABLE_RANGE);
    }

    /** The coast counts only for a coastal box: one whose land blend may still contain some of it. */
    private boolean accepts(long heights, float minLandWeight, boolean coastal, long coast, boolean filterInput) {
		if (this.ceiling != null && !(this.ceiling.start() > this.coastHeight)) return false;
        if (filterInput) {
            long input = coastal ? NoiseRange.blend(coast, heights, NoiseRange.of(minLandWeight, 1)) : heights;
            return NoiseRange.finite(input) && NoiseRange.lo(input) >= 0 && NoiseRange.hi(input) <= 32;
        }
        float low = NoiseRange.lo(heights), high = NoiseRange.hi(heights);
        if (!NoiseRange.finite(heights) || !(low > this.coastHeight)) return false;
        // The native sampler rejects a height whose conversion to block units overflows binary32.
        float upper = coastal ? high + 8 * Math.ulp(4 * high) : high;
        if (!Float.isFinite((float) (upper * (double) this.levels.worldHeight))) return false;
        if (!coastal) return true;
        if (NoiseRange.lo(coast) == NoiseRange.hi(coast)) return this.coastHeight + minLandWeight * (low - this.coastHeight) > this.coastHeight;
        return NoiseRange.lo(NoiseRange.blend(coast, heights, NoiseRange.of(minLandWeight, 1))) > this.coastHeight;
    }

    private long regionalHeight(RegionModule.Heights sites, long boxX, long boxZ, boolean local) {
        long edge = sites.edge();
        if (!NoiseRange.finite(edge)) return NoiseRange.UNKNOWN;
        if (NoiseRange.lo(edge) == 1 && NoiseRange.hi(edge) == 1) return sites.selected();
        long lower = this.height(this.border, boxX, boxZ, local);
        if (NoiseRange.lo(edge) == 0 && NoiseRange.hi(edge) == 0) return lower;
        return NoiseRange.blend(lower, sites.selected(), edge);
    }

    private static void cacheRelief(IdentityHashMap<CellPopulator, Long> relief, CellPopulator recipe) {
        if (recipe instanceof TerrainPopulator pop) {
            relief.put(pop, TerrainNoiseBounds.of(pop.height(), REUSABLE_AXIS, REUSABLE_AXIS, 0, false));
        }
    }

    private long height(CellPopulator recipe, long boxX, long boxZ, boolean local) {
		if (recipe instanceof RegionalMountainPopulator chain) {
			var profiles = chain.profiles();
			return chainHeight(chain, height(profiles.center(), boxX, boxZ, local), height(profiles.low(), boxX, boxZ, local),
				height(profiles.high(), boxX, boxZ, local));
		}
        if (!(recipe instanceof TerrainPopulator pop) || !pop.type().isOverground() || pop.type().isCoast()) {
            return NoiseRange.UNKNOWN;
        }
        float base = TerrainNoiseBounds.constantGround(pop.base()) * pop.baseScale();
        if (!Float.isFinite(base)) return NoiseRange.UNKNOWN;
        long h = !local && reusable(boxX, boxZ) ? this.reusableRelief(pop) : TerrainNoiseBounds.of(pop.height(), boxX, boxZ, 0, local);
        if (!NoiseRange.finite(h)) return NoiseRange.UNKNOWN;
        h = NoiseRange.plus(NoiseRange.scale(h, pop.heightScale()), NoiseRange.point(base));
        return NoiseRange.finite(h) ? NoiseRange.of(Math.max(0, NoiseRange.lo(h)), Math.max(0, NoiseRange.hi(h))) : NoiseRange.UNKNOWN;
    }

	/** Every region blends from the centre towards one of the three clamped heights. */
	private static long chainHeight(RegionalMountainPopulator chain, long center, long low, long high) {
		if (!NoiseRange.finite(center) || !NoiseRange.finite(low) || !NoiseRange.finite(high)) return NoiseRange.UNKNOWN;
		long edge = NoiseRange.clamp(center, 0, chain.maxHeight());
		long all = NoiseRange.clamp(NoiseRange.hull(center, NoiseRange.hull(low, high)), 0, chain.maxHeight());
		long blend = NoiseRange.blend(edge, all, NoiseRange.UNIT);
		return NoiseRange.finite(blend) ? NoiseRange.hull(all, NoiseRange.clamp(blend, 0, chain.maxHeight())) : NoiseRange.UNKNOWN;
	}

    private long reusableRelief(TerrainPopulator recipe) {
        Long known = this.reusable.get().relief().get(recipe);
        return known == null ? NoiseRange.UNKNOWN : known;
    }

    /** Only water and dry ground above the shallow-ocean edge establish a raw census result. */
    public enum Decision {
        WATER, LAND, WARP, RECIPE, ARCHIPELAGO, NOISE;

        public boolean proved() {
            return this == WATER || this == LAND;
        }
    }

    /** A query belongs to one census worker and to exactly the sampler assembled by Heightmap.make. */
    public static Query newQuery(Heightmap map) {
        if (map == null || !(map.oceanCoverage() instanceof InlandTerrainBounds bounds)
                || !bounds.matches(map) || !bounds.supportsQuery()) return null;
        return bounds.new Query(map.volcanoes());
    }

    private boolean supportsQuery() { return supportsQuery(false); }

    private boolean supportsQuery(boolean landOnly) {
        return this.continent.getClass() == AdvancedContinentGenerator.class
            && this.locator.getClass() == RegionModule.class && this.selector.getClass() == RegionSelector.class
            && this.land.getClass() == Blender.class && this.land.censusUpper() == this.mountains
            && this.land.censusRange() > 0 && Float.isFinite(this.land.censusRange())
            && this.terrainFrequency > 0 && Float.isFinite(this.terrainFrequency)
            && this.locator.censusFrequency() > 0 && Float.isFinite(this.locator.censusFrequency())
            && this.deepOceanUpper >= 0 && this.deepOceanUpper <= this.coastHeight
            && this.coastHeight > 0 && this.coastHeight <= 1 && this.shallowHeight <= this.coastHeight
            // An already sampled point above the shallow threshold never divides by the deep-to-shallow span.
            && this.deepBranch >= 0 && (this.deepBranch < this.shallowBranch || landOnly && this.deepBranch == this.shallowBranch)
            && this.shallowBranch < this.coastBranch && this.coastBranch <= this.inlandBranch && this.inlandBranch <= 1
            && this.worldHeight > 0 && Float.isFinite(this.shoreDepth) && parametersMatch()
            && (this.archipelago == null || this.archipelago.getClass() == ArchipelagoPopulator.class
                && this.archipelago.censusPoints() == this.points
                && Float.isFinite(this.archipelago.censusSettings().islandDensity));
    }

    // The public settings and levels are mutable, but the native lerpers and ocean floors
    // capture their arguments at construction. Reject a changed binding even within a visit.
    private boolean parametersMatch() {
        return this.points.deepOcean == this.deepBranch && this.points.shallowOcean == this.shallowBranch
            && this.points.coast == this.coastBranch && this.points.inland == this.inlandBranch
            && this.levels.water == this.coastHeight && this.levels.worldHeight == this.worldHeight
            && this.levels.waterY == this.waterY;
    }

    private static final class Square {
        final int side;
        int x, z;
        boolean active, noIslands;
        Square parent;
        // Each form counts only while its flag is set, the region edge while there is a winner.
        final AffineForm ground = new AffineForm(), coast = new AffineForm(), selection = new AffineForm(), regionEdge = new AffineForm();
        boolean groundKnown, coastKnown, selectionKnown;
        CellPopulator winner;

        Square(int side) {
            this.side = side;
        }

        boolean contains(int x, int z, int side) {
            return this.active && x >= this.x && z >= this.z
                && x + side <= this.x + this.side && z + side <= this.z + this.side;
        }

        void enter(int x, int z, Square parent) {
            this.x = x;
            this.z = z;
            this.parent = parent;
            this.active = true;
            this.noIslands = parent != null && parent.noIslands;
            this.groundKnown = this.coastKnown = this.selectionKnown = false;
            this.winner = null;
        }

        /** Fills out with the form of the nearest enclosing square that has one, restricted to this square. */
        boolean inherited(boolean coast, AffineForm out) {
            for (Square p = this.parent; p != null; p = p.parent) {
                if (coast ? p.coastKnown : p.groundKnown) {
                    out.set(coast ? p.coast : p.ground).child(this.x - p.x, this.z - p.z, p.side, this.side);
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Visit a 32, then each of its 16s and their 8s. All four 8s may precede their 4s.
     * An omitted level has an explicit skip. Every cache hit also requires geometric containment.
     */
    public final class Query {
        // Seven squares with four forms each, five short arrays, the spectrum and three
        // boxes: 2.1 KiB counted like AffineWork. A cross-fade adds its sites with three forms
        // for each: 1.4 KiB. The shared sampler and its memoized recipe bounds belong to the map.
        public static final int RETAINED_BYTES = AffineWork.RETAINED_BYTES + 4 * 1024;

        private final AffineWork work = new AffineWork();
        private final AffineSpectrum spectrum = new AffineSpectrum();
        private final Square root = new Square(32), half = new Square(16), leaf = new Square(4);
        private final Square[] quarters = {new Square(8), new Square(8), new Square(8), new Square(8)};
        private final float[] siteLow = new float[9];
        private final int[] siteX = new int[9], siteZ = new int[9];
        private final CellPopulator[] siteRecipes = new CellPopulator[9];
        private final IslandSettings islands = archipelago == null ? null : archipelago.censusSettings();
        private final float density = islands == null ? 0 : islands.islandDensity;
        private final boolean masksFinite = archipelago != null && archipelago.censusMasksFinite(REUSABLE_AXIS, REUSABLE_AXIS);
        private final boolean reliefFinite = masksFinite && archipelago.isEnhanced()
            && archipelago.censusReliefFinite(REUSABLE_AXIS, REUSABLE_AXIS);

        private Square current;
        private final AffineBox blocks = new AffineBox(work), terrainBox = new AffineBox(work), regionBox = new AffineBox(work);
        private final RegionFadeBounds faded = fade == null ? null : new RegionFadeBounds(fade, true);
        private final AffineForm[] fadedRelief = fade == null ? null : RegionFadeBounds.forms();
        private boolean regionKnown, fadeKnown;
        // Bounds of the height proved by the last LAND decision. NaN after every other one.
        private float landLow, landHigh;
        /** Null in a world without large volcanoes. The recipes bounded here know nothing of them. */
        @Nullable private final VolcanoField volcanoes;

        private Query(@Nullable VolcanoField volcanoes) {
            this.volcanoes = volcanoes;
        }

        /** Whether the last waterline() proved LAND with each sampled height inside [low, high], in normalized units. */
        public boolean provedWithin(float low, float high) {
            return this.landLow >= low && this.landHigh <= high;
        }

        public void skipParent() {
            this.root.active = false;
            skip16();
        }

        public void skip16() {
            this.half.active = false;
            skip8();
        }

        public void skip8() {
            for (var quarter : this.quarters) quarter.active = false;
        }

        public Decision waterline(int x, int z, int side) {
            this.landLow = this.landHigh = Float.NaN;
            // The affine center and radius of every even-sized square are half integers.
            // Outside this range binary32 may round a center into a different square.
            int limit = 1 << 23;
            if ((side != 32 && side != 16 && side != 8 && side != 4)
                    || x < -limit || z < -limit || x > limit - side + 1 || z > limit - side + 1
                    || !parametersMatch() || (islands != null && islands.islandDensity != density)) {
                skipParent();
                return Decision.NOISE;
            }
            int quadrant = ((x >> 3) & 1) + 2 * ((z >> 3) & 1);
            if (side == 32) {
                skip16();
                this.current = this.root;
            } else if (side == 16) {
                skip8();
                this.current = this.half;
            } else {
                this.current = side == 8 ? this.quarters[quadrant] : this.leaf;
            }
            Square parent = null;
            if (side == 4 && this.quarters[quadrant].contains(x, z, side)) parent = this.quarters[quadrant];
            else if (side < 16 && this.half.contains(x, z, side)) parent = this.half;
            else if (side < 32 && this.root.contains(x, z, side)) parent = this.root;
            this.current.enter(x, z, parent);
            this.work.release(0);
            this.blocks.blocks(x, z, side);
            this.terrainBox.set(this.blocks).scale(terrainFrequency);
            this.regionKnown = false;
            var decision = fastClassify();
            if (!decision.proved() || volcanoes == null || !volcanoes.intersects(x, z, x + side, z + side)) return decision;
            // A cone only ever raises the ground it stands on.
            if (decision == Decision.WATER) return Decision.NOISE;
            this.landHigh = Math.max(this.landHigh, volcanoes.top());
            return decision;
        }

        private Decision fastClassify() {
            AffineForm inherited = work.form(), coarse = work.form();
            boolean grounded = current.inherited(false, inherited);
            boolean edged = current.inherited(true, coarse);
            if (edged && coarse.finite() && (coarse.hi() < shallowBranch || grounded)) {
                var result = decide(coarse, grounded ? inherited : null);
                if (result.proved()) return result;
            }

            var edge = continent.affineCoast(blocks, spectrum, current.coast);
            if (!edge.finite()) return Decision.WARP;
            current.coastKnown = true;
            if (edge.hi() < shallowBranch) return decide(edge, null);
            // Try the inherited surface or a graph-wide bound before the local recipes.
            var ground = grounded && inherited.finite() ? inherited : fastLand(true, coarse);
            if (ground.finite()) {
                var result = decide(edge, ground);
                if (result.proved() || result == Decision.ARCHIPELAGO) {
                    current.ground.set(ground);
                    current.groundKnown = true;
                    return result;
                }
            }
            var detailed = fastLand(false, current.ground);
            current.groundKnown = detailed.finite();
            return decide(edge, detailed);
        }

        /** Fills and returns out, like the other methods here that take a last form. Unknown without a finite bound. */
        private AffineForm relief(CellPopulator pop, boolean broad, AffineForm out) {
			if (pop instanceof RegionalMountainPopulator chain) {
				var profiles = chain.profiles();
				long range = chainHeight(chain, profileRange(profiles.center(), broad, out), profileRange(profiles.low(), broad, out),
					profileRange(profiles.high(), broad, out));
				return NoiseRange.finite(range) ? out.range(NoiseRange.lo(range), NoiseRange.hi(range)) : out.unknown();
			}
            if (!(pop instanceof TerrainPopulator recipe) || !recipe.type().isOverground()
                    || recipe.type().isCoast() || !Float.isFinite(recipe.heightScale())) return out.unknown();
            float base = TerrainNoiseBounds.constantGround(recipe.base()) * recipe.baseScale();
            if (!Float.isFinite(base)) return out.unknown();
            if (broad && terrainBox.within(REUSABLE_RANGE)) {
                long range = reusableRelief(recipe);
                if (!NoiseRange.finite(range)) return out.unknown();
                long result = NoiseRange.plus(NoiseRange.scale(range, recipe.heightScale()), NoiseRange.point(base));
                return NoiseRange.finite(result) ? out.range(Math.max(0, NoiseRange.lo(result)), Math.max(0, NoiseRange.hi(result)))
                    : out.unknown();
            }
            if (!AffineNoise.of(recipe.height(), terrainBox, 0, out).finite()) return out.unknown();
            if (!out.times(recipe.heightScale()).plus(base).finite()) return out.unknown();
            long mark = work.mark();
            out.max(work.form().point(0));
            work.release(mark);
            return out;
        }

		private long profileRange(TerrainPopulator profile, boolean broad, AffineForm out) {
			relief(profile, broad, out);
			return out.finite() ? NoiseRange.of(out.lo(), out.hi()) : NoiseRange.UNKNOWN;
		}

        private CellPopulator lookup(int x, int z) {
            int i = Math.floorMod(31 * x + z, siteRecipes.length);
            if (siteRecipes[i] == null || siteX[i] != x || siteZ[i] != z) {
                siteX[i] = x;
                siteZ[i] = z;
                siteRecipes[i] = selector.get(locator.censusIdentity(x, z));
            }
            return siteRecipes[i];
        }

        private static float nearest(float low, float high) {
            return low <= 0 && high >= 0 ? 0 : Math.min(Math.abs(low), Math.abs(high));
        }

        // NATURAL is monotone in each absolute offset. Both order statistics are monotone in
        // all nine distances. Include every site that can beat or tie the lowest upper bound.
        private AffineForm fastRegion(AffineBox box, int cx, int cz, boolean broad, boolean singleStencil, AffineForm out) {
            float first = Float.MAX_VALUE, second = first, high = first, secondHigh = first;
            float xl = box.x().lo(), xh = box.x().hi(), zl = box.z().lo(), zh = box.z().hi();
            for (int i = 0; i < 9; i++) {
                int sx = cx + i % 3 - 1, sz = cz + i / 3 - 1;
                var v = NoiseUtil.cell(locator.censusSeed(), sx, sz);
                float px = sx + v.x() * 0.7F, pz = sz + v.y() * 0.7F;
                float ax = px - xh, bx = px - xl, az = pz - zh, bz = pz - zl;
                float lo = DistanceFunction.NATURAL.apply(nearest(ax, bx), nearest(az, bz));
                float hi = DistanceFunction.NATURAL.apply(Math.max(Math.abs(ax), Math.abs(bx)),
                    Math.max(Math.abs(az), Math.abs(bz)));
                siteLow[i] = lo;
                second = Math.min(second, Math.max(first, lo));
                first = Math.min(first, lo);
                secondHigh = Math.min(secondHigh, Math.max(high, hi));
                high = Math.min(high, hi);
            }
            // Distinct native sites are separated on at least one axis (0.7 jitter).
            // If the box overlaps two sites, use the whole admissible weight interval.
            var edge = work.form();
            if (second > 0) edge.range(locator.censusEdge(high, second), locator.censusEdge(first, secondHigh));
            else edge.range(0, 1);
            if (!edge.finite()) return out.unknown();
            if (edge.hi() == 0) return relief(border, broad, out);
            var other = work.form();
            CellPopulator winner = null;
            boolean mixed = false;
            for (int i = 0; i < 9; i++) {
                if (siteLow[i] > high) continue;
                var site = lookup(cx + i % 3 - 1, cz + i / 3 - 1);
                if (winner == null) {
                    winner = site;
                } else if (site != winner) {
                    if (!mixed) relief(winner, broad, out);
                    mixed = true;
                    out.hull(relief(site, broad, other));
                }
            }
            if (winner == null) return out.unknown();
            if (!mixed) {
                if (singleStencil) {
                    current.winner = winner;
                    current.regionEdge.set(edge);
                }
                relief(winner, broad, out);
            }
            return mixRegion(edge, broad, out);
        }

        /** Overwrites the height of the selected region with its blend into the border. */
        private AffineForm mixRegion(AffineForm edge, boolean broad, AffineForm selected) {
            if (edge.lo() == 1) return selected;
            var result = relief(border, broad, work.form()).blend(selected, edge, work);
            // RegionLerper returns the unmodified upper height at exactly one.
            return selected.set(edge.hi() >= 1 ? result.hull(selected) : result);
        }

        /** The height that the cross-fade mixes. The winner is the only recipe in reach, of a parent's square as well. */
        private AffineForm fadedHeight(boolean broad, AffineForm out) {
            if (current.winner == null && current.parent != null) current.winner = current.parent.winner;
            if (current.winner == null && !regionKnown) {
                regionBox.set(AffineDomain.warp(locator.censusWarp(), blocks, 0)).scale(locator.censusFrequency());
                fadeKnown = faded.weigh(regionBox);
                regionKnown = true;
                if (fadeKnown && faded.recipes() == 1) current.winner = faded.recipe(0);
            }
            if (current.winner != null) return relief(current.winner, broad, out);
            if (!fadeKnown) return out.unknown();
            for (int i = 0; i < faded.recipes(); i++) {
                if (!relief(faded.recipe(i), broad, fadedRelief[i]).finite()) return out.unknown();
            }
            return faded.blend(fadedRelief, out);
        }

        private AffineForm regionHeight(boolean broad, AffineForm out) {
            if (faded != null) return fadedHeight(broad, out);
            var parent = current.parent;
            if (current.winner == null && parent != null && parent.winner != null && parent.regionEdge.lo() == 1) {
                current.winner = parent.winner;
                current.regionEdge.set(parent.regionEdge);
            }
            if (current.winner != null) return mixRegion(current.regionEdge, broad, relief(current.winner, broad, out));

            // The broad and the local pass over one square share its region coordinates.
            if (!regionKnown) regionBox.set(AffineDomain.warp(locator.censusWarp(), blocks, 0)).scale(locator.censusFrequency());
            regionKnown = true;
            var box = regionBox;
            if (!box.within(1 << 20)) return out.unknown();
            int x0 = NoiseUtil.floor(box.x().lo()), x1 = NoiseUtil.floor(box.x().hi());
            int z0 = NoiseUtil.floor(box.z().lo()), z1 = NoiseUtil.floor(box.z().hi());
            if (x0 == x1 && z0 == z1) return fastRegion(box, x0, z0, broad, true, out);
            if (x1 - x0 > 2 || z1 - z0 > 2) return out.unknown();
            // Crossing a floor boundary changes the nine-site stencil. No individual
            // winner can be cached across this union, even at a negative integer tie.
            var piece = work.form();
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    long mark = work.mark();
                    fastRegion(box, x, z, broad, false, piece);
                    work.release(mark);
                    if (!piece.finite()) return out.unknown();
                    if (x == x0 && z == z0) out.set(piece);
                    else out.hull(piece);
                }
            }
            return out;
        }

        private AffineForm fastLand(boolean broad, AffineForm out) {
            long mark = work.mark();
            landHeight(broad, out);
            work.release(mark);
            return out;
        }

        // Leaves what it takes from the stacks to fastLand(), like all it calls but relief().
        private AffineForm landHeight(boolean broad, AffineForm out) {
            float low = land.censusLow(), high = land.censusHigh();
            var selection = current.selection;
            if (!current.selectionKnown) {
                // A terminal selector needs only its branch. Never reuse slopes of a parent
                // inside a child's blend without re-centering them on the child's square.
                var parent = current.parent;
                if (parent != null && parent.selectionKnown && (parent.selection.hi() < low || parent.selection.lo() > high)) {
                    selection.set(parent.selection);
                } else if (!AffineNoise.of(land.censusControl(), terrainBox, 0, selection).finite()) {
                    return out.unknown();
                }
                current.selectionKnown = true;
            }
            if (selection.lo() > high) return relief(mountains, broad, out);
            regionHeight(broad, out);
            if (selection.hi() < low || !out.finite()) return out;
            var top = relief(mountains, broad, work.form());
            var weight = work.form().set(selection).map(low, high, land.censusRange());
            out.blend(top, land.heightWeights(weight), work);
            return selection.hi() > high ? out.hull(top) : out;
        }

        /** The ground may be null where only the edge is known. */
        private Decision decide(AffineForm edge, AffineForm ground) {
            long mark = work.mark();
            var decision = decided(edge, shore(edge, ground, work, work.form()));
            work.release(mark);
            return decision;
        }

        private Decision decided(AffineForm edge, AffineForm height) {
            if (!height.finite() || !Float.isFinite((float) (height.hi() * (double) worldHeight))
                    || !Float.isFinite((float) (height.lo() * (double) worldHeight))) return Decision.RECIPE;
            if (height.hi() < coastHeight) {
                return waterSafe(height.hi(), edge) ? Decision.WATER : Decision.ARCHIPELAGO;
            }
            if (height.lo() > coastHeight && edge.lo() > shallowBranch) {
                if (!landSafe(height.hi(), edge)) return Decision.ARCHIPELAGO;
                this.landLow = height.lo();
                // An overground island can still raise this height, never lower it.
                this.landHigh = islandsAbsent(edge) ? height.hi() : Float.POSITIVE_INFINITY;
				if (ceiling != null && this.landHigh > ceiling.start()) {
					if (!(ceiling.start() > coastHeight)) return Decision.NOISE;
					this.landLow = Math.min(this.landLow, ceiling.start());
					this.landHigh = Math.max(this.landHigh, ceiling.maximum());
				}
                return Decision.LAND;
            }
            return Decision.NOISE;
        }

        private boolean islandsAbsent(AffineForm edge) {
            return archipelago == null || current.noIslands || !archipelago.isEnhanced()
                || edge.lo() > archipelago.overgroundCutoff();
        }

        private boolean waterSafe(float high, AffineForm edge) {
            if (archipelago == null || current.noIslands) return true;
            // The legacy cutoff applies to overground terrain only. An ocean column
            // must still prove its masks even when the continent edge is positive.
            if (archipelago.isEnhanced() && edge.lo() > archipelago.overgroundCutoff()) return true;
            if (!masksFinite || !terrainBox.within(REUSABLE_RANGE)) return false;
            float threshold = NoiseUtil.clamp(1 - density * 0.8F, 0.05F, 0.98F);
            var den = AffineNoise.of(archipelago.censusDensity(), terrainBox, 0, work.form());
            if (!den.finite()) return false;
            if (den.hi() <= threshold) return current.noIslands = true;
            var shape = AffineNoise.of(archipelago.censusSize(), terrainBox, 0, work.form());
            if (!shape.finite()) return false;
            if (shape.hi() <= 0.5F) return current.noIslands = true;
			if (archipelago.extendedRelief()) return false;
            float fade = NoiseUtil.clamp((1 - threshold) * 0.5F, 0.04F, 0.12F);
            var shapeAlpha = shape.map(0.5F, 1, 0.5F).hermite(work);
            var densityAlpha = den.map(threshold, threshold + fade, (threshold + fade) - threshold).hermite(work);
            var alpha = shapeAlpha.times(densityAlpha);
            if (!alpha.finite()) return false;
            if (alpha.hi() <= 0.001F) return current.noIslands = true;
            // A geometry sample below shelfEnd can rise only toward the submerged
            // shelf. Include the cubic weight and both rounded lerps of the fade.
            if (profile == null || !finiteBeach()) return false;
            float shelf = NoiseUtil.clamp(NoiseUtil.clamp(islands.beachWidth, 0.05F, 0.45F) * 0.65F, 0.04F, 0.35F);
            int offset = Math.max(2, Math.round(4.0F + islands.offshoreDepth * 10));
            return alpha.hi() <= shelf && Math.max(high, levels.water(-offset)) + 64 * Math.ulp(4 * coastHeight) < coastHeight;
        }

        private boolean finiteBeach() {
            return Float.isFinite(islands.beachWidth) && Float.isFinite(islands.beachCoverage)
                && Float.isFinite(islands.offshoreDepth) && levels.ground >= 0 && levels.ground <= 1;
        }

        private boolean landSafe(float high, AffineForm edge) {
            // Every supported land recipe is non-coastal overground. Legacy islands skip it.
            if (islandsAbsent(edge)) return true;
            float end = archipelago.overgroundCutoff();
            if (!Float.isFinite(end) || !reliefFinite || !terrainBox.within(REUSABLE_RANGE) || !finiteBeach()) return false;
            // The largest unclamped island term is a product of two scales. These
            // limits leave headroom for both lerps and conversion by any int world height.
            if (!(Math.abs(islands.islandHeight) <= 0x1p32F && Math.abs(islands.islandBaseScale) <= 0x1p32F
                    && Math.abs(islands.islandVerticalScale) <= 0x1p32F && high <= 0x1p90F)
                    || !Float.isFinite(islands.mountainChance) || !Float.isFinite(islands.volcanoChance)) return false;
            // For a fade weight strictly below one the sampler uses max(height, island)
            // and returns with the original edge. The last Hermite factor is at least one.
            float start = Math.min(deepBranch, Math.max(deepBranch, points.islandCoast) - IslandGenerationPolicy.MIN_FADE_WIDTH);
            float t = NoiseUtil.clamp((edge.lo() - start) / (end - start), 0, 1);
            return end > start && t > 0 && 1 - t * t < 1;
        }
    }

    // ContinentLerper3 followed by ContinentLerper2. The same edge drives both
    // weights. Shore shaping and exposing a negative seabed preserve the waterline.
    // The ground may be null.
    private AffineForm shore(AffineForm edge, AffineForm ground, AffineWork work, AffineForm out) {
        if (edge.lo() > inlandBranch) return ground == null ? out.unknown() : out.set(ground);
        boolean deep = edge.lo() < shallowBranch;
        float high = Math.max(deepOceanUpper, shallowHeight), deepest = high + 32 * Math.ulp(4 * high);
        if (deep && edge.hi() < shallowBranch) return out.range(0, deepest);
        if (ground == null || !ground.finite()) return out.unknown();
        out.point(coastHeight);
        if (edge.lo() <= coastBranch) {
            var t = work.form().set(edge).map(shallowBranch, coastBranch, coastBranch - shallowBranch);
            // Near a stationary endpoint also use monotonicity of the ideal cubic
            // with a separate bound for rounded binary32 products and subtraction.
            double l = Math.max(0, t.lo()), h = Math.min(1, t.hi());
            var shelf = t.hermite(work).times(coastHeight - shallowHeight).plus(shallowHeight);
            if (!shelf.finite()) return out.unknown();
            float min = (float) (l * l * (3 - 2 * l) - 0x1p-20);
            float max = (float) (h * h * (3 - 2 * h) + 0x1p-20);
            var range = work.form().range(min, max).times(coastHeight - shallowHeight).plus(shallowHeight);
            if (!range.finite()) return out.unknown();
            out.set(shelf.intersect(range));
            if (edge.hi() > coastBranch) out.hull(coastHeight, coastHeight);
        }
        var alpha = work.form().set(edge).map(shallowBranch, inlandBranch, inlandBranch - shallowBranch);
        out.blend(ground, alpha, work);
        if (edge.hi() > inlandBranch) out.hull(ground);
        return deep ? out.hull(0, deepest) : out;
    }
}
