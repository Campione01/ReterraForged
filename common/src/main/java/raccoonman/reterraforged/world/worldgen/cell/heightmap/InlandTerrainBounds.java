package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Supplier;

import com.google.common.base.Suppliers;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.continent.advanced.AdvancedContinentGenerator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Blender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.ArchipelagoPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionModule;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionSelector;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange.Box;
import raccoonman.reterraforged.world.worldgen.noise.module.RAA2D;
import raccoonman.reterraforged.world.worldgen.noise.module.TerrainNoiseBounds;

import static raccoonman.reterraforged.world.worldgen.noise.module.RAA2D.point;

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
    private final float deepOceanUpper;
    private final int worldHeight, waterY;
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
        this(ocean, terrain, region, continent, levels, points, terrainFrequency, beachNoise, locator, selector,
            border, mountains, land, recipes, archipelago, profile, shoreDepth, independentRegions, Float.NaN);
    }

    InlandTerrainBounds(Heightmap.OceanCoverage ocean, CellPopulator terrain, CellPopulator region,
            AdvancedContinentGenerator continent, Levels levels, ControlPoints points, float terrainFrequency,
            Noise beachNoise, RegionModule locator, RegionSelector selector, CellPopulator border, CellPopulator mountains,
            Blender land, List<CellPopulator> recipes, ArchipelagoPopulator archipelago,
            CoastalProfile profile, float shoreDepth, boolean independentRegions, float deepOceanUpper) {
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
        return bounds.new Query();
    }

    private boolean supportsQuery() {
        return this.independentRegions && this.continent.getClass() == AdvancedContinentGenerator.class
            && this.locator.getClass() == RegionModule.class && this.selector.getClass() == RegionSelector.class
            && this.land.getClass() == Blender.class && this.land.censusUpper() == this.mountains
            && this.land.censusRange() > 0 && Float.isFinite(this.land.censusRange())
            && this.terrainFrequency > 0 && Float.isFinite(this.terrainFrequency)
            && this.locator.censusFrequency() > 0 && Float.isFinite(this.locator.censusFrequency())
            && this.deepOceanUpper >= 0 && this.deepOceanUpper <= this.coastHeight
            && this.coastHeight > 0 && this.coastHeight <= 1 && this.shallowHeight <= this.coastHeight
            && this.deepBranch >= 0 && this.deepBranch < this.shallowBranch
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
        RAA2D ground, coast, selection, regionEdge;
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
            this.ground = this.coast = this.selection = this.regionEdge = null;
            this.winner = null;
        }

        RAA2D inherited(boolean coast) {
            for (Square p = this.parent; p != null; p = p.parent) {
                var value = coast ? p.coast : p.ground;
                if (value != null) return value.child(this.x - p.x, this.z - p.z, p.side, this.side);
            }
            return null;
        }
    }

    /**
     * Visit a 32, then each of its 16s and their 8s. All four 8s may precede their 4s.
     * An omitted level has an explicit skip. Every cache hit also requires geometric containment.
     */
    public final class Query {
        // Seven squares with up to four retained forms each, five short arrays, the
        // spectrum, four boxes and their axes. Includes 32-byte headers and 16-byte
        // alignment. The shared sampler and its memoized recipe bounds belong to the map.
        public static final int RETAINED_BYTES = RAA2D.Work.RETAINED_BYTES + 4 * 1024;

        private final RAA2D.Work work = new RAA2D.Work();
        private final RAA2D.Spectrum spectrum = new RAA2D.Spectrum();
        private final Square root = new Square(32), half = new Square(16), leaf = new Square(4);
        private final Square[] quarters = {new Square(8), new Square(8), new Square(8), new Square(8)};
        private final float[] siteLow = new float[9];
        private final int[] siteX = new int[9], siteZ = new int[9];
        private final CellPopulator[] siteRecipes = new CellPopulator[9];
        private final IslandSettings islands = archipelago == null ? null : archipelago.censusSettings();
        private final float density = islands == null ? 0 : islands.islandDensity;
        private final boolean masksFinite = archipelago != null && archipelago.censusMasksFinite(REUSABLE_BOX);
        private final boolean reliefFinite = masksFinite && archipelago.isEnhanced()
            && archipelago.censusReliefFinite(REUSABLE_BOX);

        private Square current;
        private RAA2D.Box blocks, terrainBox;

        private Query() {}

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
            this.blocks = RAA2D.Box.blocks(x, z, side, this.work);
            this.terrainBox = this.blocks.scale(terrainFrequency);
            return fastClassify();
        }

        private Decision fastClassify() {
            var inherited = current.inherited(false);
            var coarse = current.inherited(true);
            if (coarse != null && coarse.finite() && (coarse.hi() < shallowBranch || inherited != null)) {
                var result = decide(coarse, inherited);
                if (result.proved()) return result;
            }

            var edge = continent.affineCoast(blocks, spectrum);
            if (!edge.finite()) return Decision.WARP;
            current.coast = edge;
            if (edge.hi() < shallowBranch) return decide(edge, null);
            // Try the inherited surface or a graph-wide bound before the local recipes.
            var ground = inherited != null && inherited.finite() ? inherited : fastLand(true);
            if (ground.finite()) {
                var result = decide(edge, ground);
                if (result.proved() || result == Decision.ARCHIPELAGO) {
                    current.ground = ground;
                    return result;
                }
            }
            var detailed = fastLand(false);
            if (detailed.finite()) current.ground = detailed;
            return decide(edge, detailed);
        }

        private RAA2D relief(CellPopulator pop, boolean broad) {
            if (!(pop instanceof TerrainPopulator recipe) || !recipe.type().isOverground()
                    || recipe.type().isCoast() || !Float.isFinite(recipe.heightScale())) return RAA2D.UNKNOWN;
            float base = TerrainNoiseBounds.constantGround(recipe.base()) * recipe.baseScale();
            if (!Float.isFinite(base)) return RAA2D.UNKNOWN;
            if (broad && terrainBox.within(REUSABLE_RANGE)) {
                var range = reusable.get().relief().get(recipe);
                if (range == null || !range.finite()) return RAA2D.UNKNOWN;
                var result = range.times(recipe.heightScale()).plus(NoiseRange.point(base));
                return result.finite() ? new RAA2D(Math.max(0, result.lo()), Math.max(0, result.hi())) : RAA2D.UNKNOWN;
            }
            var height = RAA2D.bound(recipe.height(), terrainBox, 0);
            if (!height.finite()) return RAA2D.UNKNOWN;
            var result = height.times(recipe.heightScale()).plus(point(base));
            return result.finite() ? result.max(point(0)) : RAA2D.UNKNOWN;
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
        private RAA2D fastRegion(RAA2D.Box box, int cx, int cz, boolean broad, boolean singleStencil) {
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
            var edge = second > 0 ? new RAA2D(locator.censusEdge(high, second),
                locator.censusEdge(first, secondHigh)) : RAA2D.UNIT;
            if (!edge.finite()) return RAA2D.UNKNOWN;
            if (edge.hi() == 0) return relief(border, broad);
            CellPopulator winner = null;
            RAA2D mixed = null;
            for (int i = 0; i < 9; i++) {
                if (siteLow[i] > high) continue;
                var site = lookup(cx + i % 3 - 1, cz + i / 3 - 1);
                if (winner == null) {
                    winner = site;
                } else if (site != winner) {
                    if (mixed == null) mixed = relief(winner, broad);
                    mixed = mixed.hull(relief(site, broad));
                }
            }
            if (winner == null) return RAA2D.UNKNOWN;
            if (mixed == null) {
                if (singleStencil) {
                    current.winner = winner;
                    current.regionEdge = edge;
                }
                mixed = relief(winner, broad);
            }
            return mixRegion(mixed, edge, broad);
        }

        private RAA2D mixRegion(RAA2D selected, RAA2D edge, boolean broad) {
            if (edge.lo() == 1) return selected;
            var result = relief(border, broad).blend(selected, edge);
            // RegionLerper returns the unmodified upper height at exactly one.
            return edge.hi() >= 1 ? result.hull(selected) : result;
        }

        private RAA2D regionHeight(boolean broad) {
            var parent = current.parent;
            if (current.winner == null && parent != null && parent.winner != null && parent.regionEdge.lo() == 1) {
                current.winner = parent.winner;
                current.regionEdge = parent.regionEdge;
            }
            if (current.winner != null) return mixRegion(relief(current.winner, broad), current.regionEdge, broad);

            var box = RAA2D.warp(locator.censusWarp(), blocks, 0).scale(locator.censusFrequency());
            if (!box.within(1 << 20)) return RAA2D.UNKNOWN;
            int x0 = NoiseUtil.floor(box.x().lo()), x1 = NoiseUtil.floor(box.x().hi());
            int z0 = NoiseUtil.floor(box.z().lo()), z1 = NoiseUtil.floor(box.z().hi());
            if (x0 == x1 && z0 == z1) return fastRegion(box, x0, z0, broad, true);
            if (x1 - x0 > 2 || z1 - z0 > 2) return RAA2D.UNKNOWN;
            // Crossing a floor boundary changes the nine-site stencil. No individual
            // winner can be cached across this union, even at a negative integer tie.
            RAA2D all = null;
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    var piece = fastRegion(box, x, z, broad, false);
                    if (!piece.finite()) return RAA2D.UNKNOWN;
                    all = all == null ? piece : all.hull(piece);
                }
            }
            return all == null ? RAA2D.UNKNOWN : all;
        }

        private RAA2D fastLand(boolean broad) {
            float low = land.censusLow(), high = land.censusHigh();
            var selection = current.selection;
            // A terminal selector needs only its branch. Never reuse slopes of a parent
            // inside a child's blend without re-centering them on the child's square.
            if (selection == null && current.parent != null) {
                var previous = current.parent.selection;
                if (previous != null && (previous.hi() < low || previous.lo() > high)) selection = previous;
            }
            if (selection == null) selection = RAA2D.bound(land.censusControl(), terrainBox, 0);
            if (!selection.finite()) return RAA2D.UNKNOWN;
            current.selection = selection;
            if (selection.lo() > high) return relief(mountains, broad);
            var regional = regionHeight(broad);
            if (selection.hi() < low || !regional.finite()) return regional;
            var top = relief(mountains, broad);
            var mix = regional.blend(top, selection.map(low, high, land.censusRange()));
            return selection.hi() > high ? mix.hull(top) : mix;
        }

        private Decision decide(RAA2D edge, RAA2D ground) {
            var height = shore(edge, ground);
            if (!height.finite() || !Float.isFinite((float) (height.hi() * (double) worldHeight))
                    || !Float.isFinite((float) (height.lo() * (double) worldHeight))) return Decision.RECIPE;
            if (height.hi() < coastHeight) {
                return waterSafe(height.hi(), edge) ? Decision.WATER : Decision.ARCHIPELAGO;
            }
            if (height.lo() > coastHeight && edge.lo() > shallowBranch) {
                return landSafe(height.hi(), edge) ? Decision.LAND : Decision.ARCHIPELAGO;
            }
            return Decision.NOISE;
        }

        private boolean waterSafe(float high, RAA2D edge) {
            if (archipelago == null || current.noIslands) return true;
            // The legacy cutoff applies to overground terrain only. An ocean column
            // must still prove its masks even when the continent edge is positive.
            if (archipelago.isEnhanced() && edge.lo() > archipelago.overgroundCutoff()) return true;
            if (!masksFinite || !terrainBox.within(REUSABLE_RANGE)) return false;
            float threshold = NoiseUtil.clamp(1 - density * 0.8F, 0.05F, 0.98F);
            var den = RAA2D.bound(archipelago.censusDensity(), terrainBox, 0);
            if (!den.finite()) return false;
            if (den.hi() <= threshold) return current.noIslands = true;
            var shape = RAA2D.bound(archipelago.censusSize(), terrainBox, 0);
            if (!shape.finite()) return false;
            if (shape.hi() <= 0.5F) return current.noIslands = true;
            float fade = NoiseUtil.clamp((1 - threshold) * 0.5F, 0.04F, 0.12F);
            var shapeAlpha = RAA2D.hermite(shape.map(0.5F, 1, 0.5F));
            var densityAlpha = RAA2D.hermite(den.map(threshold, threshold + fade, (threshold + fade) - threshold));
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

        private boolean landSafe(float high, RAA2D edge) {
            // Every supported land recipe is non-coastal overground. Legacy islands skip it.
            if (archipelago == null || current.noIslands || !archipelago.isEnhanced()) return true;
            float end = archipelago.overgroundCutoff();
            if (edge.lo() > end) return true;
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
    private RAA2D shore(RAA2D edge, RAA2D ground) {
        if (edge.lo() > inlandBranch) return ground == null ? RAA2D.UNKNOWN : ground;
        RAA2D deep = null;
        if (edge.lo() < shallowBranch) {
            float high = Math.max(deepOceanUpper, shallowHeight);
            deep = new RAA2D(0, high + 32 * Math.ulp(4 * high));
            if (edge.hi() < shallowBranch) return deep;
        }
        if (ground == null || !ground.finite()) return RAA2D.UNKNOWN;
        var shallow = point(shallowHeight);
        var coast = point(coastHeight);
        var alpha = edge.map(shallowBranch, inlandBranch, inlandBranch - shallowBranch);
        RAA2D base = coast;
        if (edge.lo() <= coastBranch) {
            var t = edge.map(shallowBranch, coastBranch, coastBranch - shallowBranch);
            var shelf = shallow.plus(RAA2D.hermite(t).times(coastHeight - shallowHeight));
            if (!shelf.finite()) return RAA2D.UNKNOWN;
            // Near a stationary endpoint also use monotonicity of the ideal cubic
            // with a separate bound for rounded binary32 products and subtraction.
            double l = Math.max(0, t.lo()), h = Math.min(1, t.hi());
            float min = (float) (l * l * (3 - 2 * l) - 0x1p-20);
            float max = (float) (h * h * (3 - 2 * h) + 0x1p-20);
            var range = shallow.plus(new RAA2D(min, max).times(coastHeight - shallowHeight));
            if (!range.finite()) return RAA2D.UNKNOWN;
            base = shelf.intersect(range);
            if (edge.hi() > coastBranch) base = base.hull(coast);
        }
        var mix = base.blend(ground, alpha);
        if (edge.hi() > inlandBranch) mix = mix.hull(ground);
        return deep == null ? mix : mix.hull(deep);
    }
}
