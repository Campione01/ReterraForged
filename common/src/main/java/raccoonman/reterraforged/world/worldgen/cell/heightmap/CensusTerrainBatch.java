package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.continent.ContinentLerper2;
import raccoonman.reterraforged.world.worldgen.cell.continent.ContinentLerper3;
import raccoonman.reterraforged.world.worldgen.cell.continent.advanced.AdvancedContinentGenerator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Blender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.IslandBlender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.ArchipelagoPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.OceanPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionLerper;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionSelector;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.CensusDomain;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.noise.module.CensusNoiseBatch;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.TerrainNoiseBounds;

/**
 * Worker-owned terrain sampler for the unfiltered census lattice. Compacted batches carry
 * original indices so each recipe updates the caller's cell at the correct block coordinate.
 * Only terrain recipes receive scaled coordinates. The shore still uses block space.
 */
public final class CensusTerrainBatch {
    private final Heightmap map;
    private final Plan plan;
    private final ContinentWarp continent;
    private final CensusNoiseBatch noise;

    private final float[] tx, tz, select, oceanHeight, lowH, lowE, lowW;
    private final float[] a, b, c, d;
    private final int[] regions;
    private final Points land, work;

    public CensusTerrainBatch(Heightmap map, int capacity) {
        if (capacity < 1 || capacity > 256) throw new IllegalArgumentException("capacity " + capacity);
        this.map = map;
        this.plan = Plan.bind(map.terrain());
        this.continent = ContinentWarp.bind(map);
        this.noise = new CensusNoiseBatch(capacity);
        tx = new float[capacity];
        tz = new float[capacity];
        select = new float[capacity];
        oceanHeight = new float[capacity];
        lowH = new float[capacity];
        lowE = new float[capacity];
        lowW = new float[capacity];
        a = new float[capacity];
        b = new float[capacity];
        c = new float[capacity];
        d = new float[capacity];
        regions = new int[capacity];
        land = new Points(capacity);
        work = new Points(capacity);
    }

    /** Sample the first n distinct, reset cells without changing either coordinate array. */
    @SuppressWarnings("removal")
    public void lattice(Cell[] cells, float[] x, float[] z, int n) {
        if (n < 0 || n > tx.length || n > x.length || n > z.length || n > cells.length) {
            throw new IllegalArgumentException("batch length " + n);
        }
        if (n == 0) return;
        if (plan == null) {
            // In particular RegionCrossFade.locate and its finishWith closure share a
            // single per-thread sample. Never separate those calls across multiple lanes.
            for (int i = 0; i < n; i++) map.applyLatticeTerrain(cells[i], x[i], z[i]);
            return;
        }

        noise.begin(x, z, n, map.terrainFrequency());
        boolean coastal = map.coastalProfile() != null;
        if (!coastal) {
            noise.eval(map.beachNoise(), x, z, 0, n, a);
            for (int i = 0; i < n; i++) cells[i].beachNoise = a[i];
        }

        if (continent != null) {
            // Use exactly DomainWarp.getOffsetX/Z's mapped inputs and strength.
            noise.continent(continent.mappedX, continent.mappedZ, continent.strength, x, z, n, a, b, c);
        }
        land.n = work.n = 0;
        for (int i = 0; i < n; i++) {
            Cell cell = cells[i];
            cell.terrain = TerrainType.FLATS;
            cell.seabedHeight = 0.0F;
            cell.coastalIslandRelief = 0.0F;
            cell.continentEdgeBeforeBay = Float.NaN;
            if (continent == null) {
                map.continent().apply(cell, x[i], z[i]);
            } else {
                continent.generator.applyCensusWarped(cell, x[i] + a[i] * c[i], z[i] + b[i] * c[i]);
            }
            if (coastal && cell.continentEdge > 0.0F && Float.isNaN(cell.continentEdgeBeforeBay)) {
                cell.continentEdgeBeforeBay = cell.continentEdge;
            }
            // Includes the native geometry-only ocean skip, actual simplex warp and site search.
            map.region().apply(cell, x[i], z[i]);
            tx[i] = x[i] * map.terrainFrequency();
            tz[i] = z[i] * map.terrainFrequency();
            float edge = cell.continentEdge;
            if (!(edge > plan.inland)) {
                Ocean o = plan.ocean;
                if (edge < o.deepEdge || (!(edge > o.coastEdge) && edge < o.middleEdge)) {
                    work.add(i);
                } else {
                    o.spline.apply(cell, tx[i], tz[i]);
                }
            }
            if (!(edge < plan.shallow)) land.add(i);
        }
        if (work.n != 0) deepOcean(cells);
        if (land.n != 0) land(cells);
        if (plan.islands != null) islands(cells, n);
        for (int i = 0; i < n; i++) {
            Cell cell = cells[i];
            if (!coastal) {
                cell.coastalIslandRelief = 0.0F;
                cell.continentEdgeBeforeBay = Float.NaN;
            }
            if (map.shoreDepth() > 0.0F) {
                cell.height = ShoreProfile.deepen(cell.height, map.levels().water, map.shoreDepth());
            }
            // Retain the original seabed exposure and cached shore neighbor sampling.
            map.finishTerrain(cell, x[i], z[i]);
        }
    }

    private void deepOcean(Cell[] cells) {
        Ocean o = plan.ocean;
        noise.bind(work.x, work.z, work.index, work.n);
        noise.eval(o.deep.height(), work.x, work.z, 0, work.n, a);
        for (int j = 0; j < work.n; j++) {
            int i = work.index[j];
            Cell cell = cells[i];
            float h = a[j];
            cell.terrain = o.deep.terrainType();
            cell.height = Math.max(h, 0.0F);
            cell.seabedHeight = Math.max(o.deep.seabedLimit(), Math.min(h, 0.0F));
            cell.erosion = -1.1F;
            cell.weirdness = -1.1F;
            if (!(cell.continentEdge < o.deepEdge)) {
                float alpha = o.curve.apply((cell.continentEdge - o.deepEdge) / o.deepRange);
                float lower = cell.height;
                o.shallow.apply(cell, tx[i], tz[i]);
                cell.height = NoiseUtil.lerp(lower, cell.height, alpha);
            }
        }
    }

    private void land(Cell[] cells) {
        noise.bind(land.x, land.z, land.index, land.n);
        noise.eval(plan.control, land.x, land.z, 0, land.n, select);
        int nr = 0;
        work.n = 0;
        for (int j = 0; j < land.n; j++) {
            int i = land.index[j];
            Cell cell = cells[i];
            oceanHeight[i] = cell.height;
            if (select[j] > plan.high) continue;
            float edge = cell.terrainRegionEdge;
            if (edge != 1.0F) work.add(i);
            if (edge != 0.0F) regions[nr++] = i;
        }
        if (work.n != 0) terrain(cells, work, plan.border, false);
        if (nr != 0) regionalRecipes(cells, nr);

        // Lower and upper overlap at both endpoints of Blender. Compact its control
        // values in place only after all lower recipes have consumed their inputs.
        work.n = 0;
        for (int j = 0; j < land.n; j++) {
            float s = select[j];
            if (s < plan.low) continue;
            int i = land.index[j];
            if (!(s > plan.high)) saveLower(cells[i], i);
            select[work.n] = s;
            work.add(i);
        }
        if (work.n != 0) {
            terrain(cells, work, plan.mountains, true);
            for (int j = 0; j < work.n; j++) {
                if (select[j] > plan.high) continue;
                int i = work.index[j];
                float alpha = Interpolation.LINEAR.apply((select[j] - plan.low) / plan.range);
                blend(cells[i], i, alpha);
            }
        }
        for (int j = 0; j < land.n; j++) {
            int i = land.index[j];
            Cell cell = cells[i];
            if (cell.continentEdge > plan.inland) continue;
            float alpha = plan.curve.apply((cell.continentEdge - plan.shallow) / plan.width);
            cell.height = NoiseUtil.lerp(oceanHeight[i], cell.height, alpha);
        }
    }

    private void regionalRecipes(Cell[] cells, int remaining) {
        // Group by the selected weighted recipe instance. The common case takes one pass.
        // Keep the order of the remaining sites and never merge merely similar recipes.
        while (remaining != 0) {
            CellPopulator choice = plan.selector.get(cells[regions[0]].terrainRegionId);
            work.n = 0;
            int next = 0;
            for (int j = 0; j < remaining; j++) {
                int i = regions[j];
                Cell cell = cells[i];
                if (plan.selector.get(cell.terrainRegionId) != choice) {
                    regions[next++] = i;
                } else {
                    if (cell.terrainRegionEdge != 1.0F) saveLower(cell, i);
                    work.add(i);
                }
            }
            remaining = next;
            if (choice instanceof TerrainPopulator recipe) {
                terrain(cells, work, recipe, false);
            } else {
                // VolcanoPopulator can conditionally preserve its incoming terrain tag.
                for (int j = 0; j < work.n; j++) {
                    choice.apply(cells[work.index[j]], work.x[j], work.z[j]);
                }
            }
            for (int j = 0; j < work.n; j++) {
                int i = work.index[j];
                Cell cell = cells[i];
                if (cell.terrainRegionEdge != 1.0F) blend(cell, i, cell.terrainRegionEdge);
            }
        }
    }

    private void saveLower(Cell cell, int i) {
        lowH[i] = cell.height;
        lowE[i] = cell.erosion;
        lowW[i] = cell.weirdness;
    }

    private void blend(Cell cell, int i, float alpha) {
        cell.height = NoiseUtil.lerp(lowH[i], cell.height, alpha);
        cell.erosion = NoiseUtil.lerp(lowE[i], cell.erosion, alpha);
        cell.weirdness = NoiseUtil.lerp(lowW[i], cell.weirdness, alpha);
    }

    private void terrain(Cell[] cells, Points p, TerrainPopulator recipe, boolean mountain) {
        noise.bind(p.x, p.z, p.index, p.n);
        noise.recipe(recipe.height(), recipe.erosion(), recipe.weirdness());
        Noise ground = recipe.base();
        if (Float.isFinite(TerrainNoiseBounds.constantGround(ground))) {
            noise.eval(ground, p.x, p.z, 0, p.n, a);
        } else {
            // A datapack can share a position-only Cache2d across differently seeded
            // branches. Finish the entire ground expression before changing position.
            for (int j = 0; j < p.n; j++) a[j] = ground.compute(p.x[j], p.z[j], 0);
        }
        noise.eval(recipe.height(), p.x, p.z, 0, p.n, b);
        int ordinary = 0;
        for (int j = 0; j < p.n; j++) {
            Cell cell = cells[p.index[j]];
            float base = a[j] * recipe.baseScale();
            float height = b[j] * recipe.heightScale();
            // In a two-sided mountain blend, Blender restores the lower tag below
            // midpoint. No other TerrainPopulator output reads that tag.
            if (!mountain || select[j] > plan.high || !(select[j] < plan.midpoint)) {
                cell.terrain = recipe.type();
            }
            cell.height = Math.max(base + height, 0.0F);
            if (!(cell instanceof Cell.GeometrySample)) {
                // The compacted prefix never reaches an unread base/height.
                noise.compact(j, ordinary);
                a[ordinary] = p.x[j];
                b[ordinary] = p.z[j];
                ordinary++;
            }
        }
        if (ordinary == 0) return;
        noise.eval(recipe.erosion(), a, b, 0, ordinary, c);
        noise.eval(recipe.weirdness(), a, b, 0, ordinary, d);
        for (int j = 0, k = 0; j < p.n; j++) {
            Cell cell = cells[p.index[j]];
            if (!(cell instanceof Cell.GeometrySample)) {
                cell.erosion = c[k];
                cell.weirdness = d[k++];
            }
        }
    }

    private void islands(Cell[] cells, int n) {
        Islands is = plan.islands;
        work.n = 0;
        for (int i = 0; i < n; i++) {
            Cell cell = cells[i];
            if (is.populator.isEnhanced()) {
                if (IslandGenerationPolicy.continentFade(is.settings.generationMode, cell.continentEdge,
                    is.points.deepOcean, is.points.islandCoast, is.joinEnd) <= 0.0F) continue;
            } else if (cell.terrain != null && cell.terrain.isOverground() && !cell.terrain.isCoast()) {
                continue;
            }
            work.add(i);
        }
        if (work.n == 0) return;
        noise.bind(work.x, work.z, work.index, work.n);
        noise.eval(is.size, work.x, work.z, 0, work.n, a);
        noise.eval(is.density, work.x, work.z, 0, work.n, b);
        float threshold = NoiseUtil.clamp(1.0F - is.settings.islandDensity * 0.8F, 0.05F, 0.98F);
        for (int j = 0; j < work.n; j++) {
            // Only an exactly zero finite mask is a no-op. Even 0 < islandAlpha <= .001
            // can modify the seabed. Replay both masks inside the unmodified complex
            // island path for every possibly active column, including non-finite inputs.
            if (Float.isFinite(a[j]) && Float.isFinite(b[j]) && Float.isFinite(threshold)
                && (a[j] <= 0.5F || b[j] <= threshold)) continue;
            is.populator.apply(cells[work.index[j]], work.x[j], work.z[j]);
        }
    }

    private final class Points {
        final float[] x, z;
        final int[] index;
        int n;

        Points(int capacity) {
            x = new float[capacity];
            z = new float[capacity];
            index = new int[capacity];
        }

        void add(int i) {
            index[n] = i;
            x[n] = tx[i];
            z[n++] = tz[i];
        }
    }

    private record ContinentWarp(AdvancedContinentGenerator generator, Noise mappedX,
                                 Noise mappedZ, Noise strength) {
        static ContinentWarp bind(Heightmap map) {
            if (!(map.continent() instanceof AdvancedContinentGenerator generator)
                    || generator.getClass() != AdvancedContinentGenerator.class) return null;
            Domain warp = generator.censusWarp();
            Noise mx = CensusDomain.mappedX(warp);
            Noise mz = CensusDomain.mappedZ(warp);
            Noise strength = CensusDomain.distance(warp);
            if (mx == null || mz == null || strength == null) return null;
            return new ContinentWarp(generator, mx, mz, strength);
        }
    }

    private record Islands(ArchipelagoPopulator populator, IslandSettings settings,
                           ControlPoints points, float joinEnd, Noise size, Noise density) {}

    private record Ocean(ContinentLerper3 spline, OceanPopulator deep, CellPopulator shallow,
                         float deepEdge, float middleEdge, float coastEdge, float deepRange,
                         Interpolation curve) {}

    private record Plan(Islands islands, Ocean ocean, float shallow, float inland, float width,
                        Interpolation curve, Noise control, float low, float high, float range,
                        float midpoint, TerrainPopulator border, RegionSelector selector,
                        TerrainPopulator mountains) {
        // A subclass can override apply. Only bind the concrete native graph, retaining
        // the point sampler for cross-fades, custom blends and reversed thresholds.
        static Plan bind(CellPopulator node) {
            Islands islands = null;
            if (node instanceof IslandBlender wrapper && wrapper.getClass() == IslandBlender.class) {
                ArchipelagoPopulator p = wrapper.censusArchipelago();
                if (p.getClass() != ArchipelagoPopulator.class) return null;
                islands = new Islands(p, p.censusSettings(), p.censusPoints(), p.censusJoinEnd(),
                        p.censusSize(), p.censusDensity());
                node = wrapper.censusBaseTerrain();
            }
            if (!(node instanceof ContinentLerper2 outer) || outer.getClass() != ContinentLerper2.class
                    || !(outer.censusLower() instanceof ContinentLerper3 sea) || sea.getClass() != ContinentLerper3.class
                    || !(outer.censusUpper() instanceof Blender land) || land.getClass() != Blender.class
                    || !(land.censusLower() instanceof RegionLerper regional) || regional.getClass() != RegionLerper.class
                    || !(land.censusUpper() instanceof TerrainPopulator mountains)
                    || !(regional.censusLower() instanceof TerrainPopulator border)
                    || !(regional.censusUpper() instanceof RegionSelector selector) || selector.getClass() != RegionSelector.class
                    || !(sea.censusLower() instanceof OceanPopulator deep)) return null;
            if (!(outer.censusLow() <= outer.censusHigh()) || !(land.censusLow() <= land.censusHigh())
                    || !(sea.censusLow() <= sea.censusMidpoint()) || !(sea.censusMidpoint() <= sea.censusHigh())) return null;
            var ocean = new Ocean(sea, deep, sea.censusMiddle(), sea.censusLow(), sea.censusMidpoint(),
                    sea.censusHigh(), sea.censusLowerRange(), sea.censusInterpolation());
            return new Plan(islands, ocean, outer.censusLow(), outer.censusHigh(), outer.censusRange(),
                    outer.censusInterpolation(), land.censusControl(), land.censusLow(), land.censusHigh(),
                    land.censusRange(), land.censusMidpoint(), border, selector, mountains);
        }
    }
}
