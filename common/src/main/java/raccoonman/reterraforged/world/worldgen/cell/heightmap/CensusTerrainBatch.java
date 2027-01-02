package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.climate.ClimateModule;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.continent.ContinentLerper2;
import raccoonman.reterraforged.world.worldgen.cell.continent.ContinentLerper3;
import raccoonman.reterraforged.world.worldgen.cell.continent.advanced.AdvancedContinentGenerator;
import raccoonman.reterraforged.world.worldgen.cell.continent.advanced.ContinentLanes;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Blender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.IslandBlender;
import raccoonman.reterraforged.world.worldgen.cell.terrain.MountainFoot;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.ArchipelagoPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.OceanPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.RegionalMountainPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionCrossFade;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionFadeLanes;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionLerper;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionModule;
import raccoonman.reterraforged.world.worldgen.cell.terrain.region.RegionSelector;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.noise.module.CensusNoiseBatch;
import raccoonman.reterraforged.world.worldgen.noise.module.LaneMath;
import raccoonman.reterraforged.world.worldgen.noise.module.NearestSites;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.TerrainNoiseBounds;

/**
 * Shared terrain kernel and original census entry point. Compacted batches carry
 * original indices so each recipe updates the caller's cell at the correct block coordinate.
 * Only terrain recipes receive scaled coordinates. The shore still uses block space.
 */
public final class CensusTerrainBatch {
    private final Heightmap map;
    private final Plan plan;
    /** Null when anything but the native generator places the continents. */
    private final ContinentLanes continent;
    private final Domain continentWarp;
    /** Null when the map locates its regions with anything but the native module. */
    private final RegionModule region;
    /** Null without the cross-fade of region borders. */
    private final RegionFadeLanes fade;
    private final Heightmap.CoastalRegion coastalRegion;
    private final CensusNoiseBatch noise;
    private final NearestSites sites;

    private final float[] tx, tz, select, oceanHeight, lowH, lowE, lowW;
    private final float[] a, b, c, d;
    private final int[] regions;
    private final Points land, work;
    private boolean placement, keepShape;

    public CensusTerrainBatch(Heightmap map, int capacity) {
        this(map, capacity, null);
    }

    CensusTerrainBatch(Heightmap map, int capacity, CensusNoiseBatch.Counts counts) {
        if (capacity < 1 || capacity > 256) throw new IllegalArgumentException("capacity " + capacity);
        this.map = map;
        this.coastalRegion = map.region() instanceof Heightmap.CoastalRegion coastal ? coastal : null;
        CellPopulator located = coastalRegion == null ? map.region() : coastalRegion.located();
        RegionCrossFade locating = located instanceof RegionCrossFade.Locator locator ? locator.fade() : null;
        if (locating != null) located = locating.regions();
        this.region = located.getClass() == RegionModule.class ? (RegionModule) located : null;
        // A fade shapes only the columns that its own locator has found.
        Plan bound = Plan.bind(map.terrain());
        this.plan = bound != null && bound.fade == locating && (locating == null || region != null) ? bound : null;
        this.fade = plan == null || locating == null ? null : new RegionFadeLanes(locating, capacity);
        this.noise = new CensusNoiseBatch(capacity, counts);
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
        // The searches come before everything else that uses these arrays.
        sites = new NearestSites(capacity, c, d);
        // A subclass can override apply.
        var generator = map.continent() instanceof AdvancedContinentGenerator advanced
            && advanced.getClass() == AdvancedContinentGenerator.class ? advanced : null;
        continent = generator == null ? null : new ContinentLanes(generator, sites, lowH, lowE, lowW, tx, tz, regions);
        continentWarp = generator == null ? null : generator.censusWarp();
        land = new Points(capacity);
        work = new Points(capacity);
    }

    /** Sample the first n distinct, reset cells without changing either coordinate array. */
    public void lattice(Cell[] cells, float[] x, float[] z, int n) {
        sample(cells, x, z, n, true, map.coastalProfile() == null);
    }

    void reset() {
        land.n = work.n = 0;
        noise.reset();
    }

    boolean locate(ClimateModule.Batch climate, float[] x, float[] z, int n) {
        return climate.locate(noise, sites, x, z, n);
    }

    @SuppressWarnings("removal")
    void sample(Cell[] cells, float[] x, float[] z, int n, boolean lattice, boolean beach) {
        sample(cells, x, z, n, lattice, beach, null, false);
    }

    /** Only the decision is returned. A certified lane has no publishable ground height. */
    void ownership(Cell[] cells, float[] x, float[] z, int n, boolean[] dry) {
        java.util.Arrays.fill(dry, 0, n, false);
        sample(cells, x, z, n, false, false, dry, false);
        map.finishSeabed(cells, n);
        float shallow = map.controlPoints().shallowOcean, water = map.levels().water;
        for (int i = 0; i < n; i++) dry[i] |= cells[i].continentEdge > shallow && cells[i].height > water;
    }

    void sample(Cell[] cells, float[] x, float[] z, int n, boolean lattice, boolean beach, boolean[] dry, boolean placement) {
        sample(cells, x, z, n, lattice, beach, dry, placement, false);
    }

    @SuppressWarnings("removal")
    void sample(Cell[] cells, float[] x, float[] z, int n, boolean lattice, boolean beach, boolean[] dry, boolean placement,
                boolean chunk) {
        this.placement = placement;
        keepShape = chunk;
        if (n < 0 || n > tx.length || n > x.length || n > z.length || n > cells.length) {
            throw new IllegalArgumentException("batch length " + n);
        }
        noise.begin(x, z, n, plan == null);
        if (n == 0) return;
        if (plan == null) {
            // In particular the locator and the terrain of a RegionCrossFade share a
            // single per-thread sample. Never separate those calls across multiple lanes.
            for (int i = 0; i < n; i++) {
                if (lattice) map.applyLatticeTerrain(cells[i], x[i], z[i]);
                else map.applyTerrainForFilters(cells[i], x[i], z[i]);
            }
            return;
        }

        boolean coastal = map.coastalProfile() != null;
        if (beach) {
            noise.eval(map.beachNoise(), x, z, 0, n, a);
            for (int i = 0; i < n; i++) cells[i].beachNoise = a[i];
        }

        for (int i = 0; i < n; i++) {
            Cell cell = cells[i];
            cell.terrain = TerrainType.FLATS;
            cell.seabedHeight = 0.0F;
            cell.coastalIslandRelief = 0.0F;
            cell.continentEdgeBeforeBay = Float.NaN;
            if (continent == null) map.continent().apply(cell, x[i], z[i]);
        }
        if (continent != null) {
            noise.warp(continentWarp, x, z, 0, n, a, b);
            continent.apply(cells, a, b, n, noise);
        }
        if (coastal) {
            for (int i = 0; i < n; i++) {
                Cell cell = cells[i];
                if (cell.continentEdge > 0.0F && Float.isNaN(cell.continentEdgeBeforeBay)) {
                    cell.continentEdgeBeforeBay = cell.continentEdge;
                }
            }
        }
        regions(cells, x, z, n);
        land.n = work.n = 0;
        for (int i = 0; i < n; i++) {
            Cell cell = cells[i];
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
        if (land.n != 0) land(cells, dry);
        if (plan.islands != null) islands(cells, n);
        boolean inland = lattice && coastal && InlandTerrainBounds.noMarineSeeds(map);
        var field = map.volcanoes();
        boolean volcanic = field != null && (!chunk || field.intersectsChunk(x[0], z[0], x[n - 1], z[n - 1]));
        if (volcanic) {
            if (map.ceiling() != null) {
                for (int i = 0; i < n; i++) cells[i].height = map.ceiling().apply(cells[i].height);
            }
            field.applyBatch(cells, x, z, n);
        }
        for (int i = 0; i < n; i++) {
            Cell cell = cells[i];
            if (!coastal) {
                cell.coastalIslandRelief = 0.0F;
                cell.continentEdgeBeforeBay = Float.NaN;
            }
            if (!volcanic && map.ceiling() != null) cell.height = map.ceiling().apply(cell.height);
            if (field != null) field.protectPipe(cell);
            if (map.shoreDepth() > 0.0F) {
                cell.height = ShoreProfile.deepen(cell.height, map.levels().water, map.shoreDepth());
            }
            // A tile must filter the clamped input before revealing the saved negative floor.
            // Without marine support only the shallow beach face can change the bed.
            if (lattice && !(inland && cell.seabedHeight >= 0
                    && (map.levels().water - cell.height) * map.levels().worldHeight >= 2.0F)) {
                map.finishTerrain(cell, x[i], z[i]);
            }
        }
    }

    private void regions(Cell[] cells, float[] x, float[] z, int n) {
        int count = 0;
        float[] blockX = work.x, blockZ = work.z;
        if (region != null) {
            for (int i = 0; i < n; i++) {
                if (coastalRegion != null && !coastalRegion.reads(cells[i])) continue;
                regions[count] = i;
                blockX[count] = x[i];
                blockZ[count++] = z[i];
            }
            if (count == 0) return;
            noise.warp(region.censusWarp(), blockX, blockZ, 0, count, a, b);
            boolean located = region.applyWarped(cells, regions, a, b, count, sites);
            if (fade != null) fade.place(regions, a, b, count);
            if (!located) {
                for (int j = 0; j < count; j++) region.apply(cells[regions[j]], blockX[j], blockZ[j]);
            }
            return;
        }
        for (int i = 0; i < n; i++) map.region().apply(cells[i], x[i], z[i]);
    }

    private void deepOcean(Cell[] cells) {
        Ocean o = plan.ocean;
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

    private void unresolved(Cell[] cells, boolean[] dry) {
        var bounds = InlandTerrainBounds.ownership(map);
        if (bounds == null) return;
        if (fade != null) boundFade(cells, dry, bounds);
        long mountain = bounds.mountainRange(), border = fade == null ? bounds.borderRange() : 0;
        int n = 0;
        for (int j = 0; j < land.n; j++) {
            int i = land.index[j];
            if (dry[i]) continue;
            Cell cell = cells[i];
            float shore = cell.continentEdge > plan.inland ? 1 : plan.curve.apply((cell.continentEdge - plan.shallow) / plan.width);
            if (bounds.aboveWater(cell, tx[i], tz[i], select[j], shore, mountain, border)) {
                dry[i] = true;
                continue;
            }
            land.index[n] = i;
            select[n++] = select[j];
        }
        land.n = n;
    }

    // When the regional recipe alone supplies the height, the actual nonnegative fade weights
    // also blend its lower bounds, in exactly the same order. Unknown bounds force normal sampling.
    private void boundFade(Cell[] cells, boolean[] dry, InlandTerrainBounds bounds) {
        int count = 0;
        for (int j = 0; j < land.n; j++) {
            int i = land.index[j];
            Cell cell = cells[i];
            if (select[j] < plan.low && cell.terrainRegionEdge != 1 && cell instanceof Cell.GeometrySample
                    && bounds.canBoundLand(cell, tx[i], tz[i])) {
                oceanHeight[i] = cell.height;
                regions[count++] = i;
            }
        }
        for (int from = 0; from < count; ) {
            from = fade.open(cells, regions, from, count, tx, tz);
            for (TerrainPopulator recipe = fade.next(); recipe != null; recipe = fade.next()) {
                float low = bounds.recipeFloor(recipe);
                for (int j = 0; j < fade.lanes(); j++) fade.height(j, low);
            }
            fade.close(cells);
        }
        for (int j = 0; j < count; j++) {
            int i = regions[j];
            Cell cell = cells[i];
            float low = cell.height;
            cell.height = oceanHeight[i];
            float shore = cell.continentEdge > plan.inland ? 1 : plan.curve.apply((cell.continentEdge - plan.shallow) / plan.width);
            dry[i] = bounds.aboveWater(cell, shore, low);
        }
    }

    private void land(Cell[] cells, boolean[] dry) {
        // Land coordinates expire at the warp. Keep the turn by original column
        // through both compactions, independently of the compacted selector.
        float[] turn = land.z;
        var foot = plan.land.mountainFoot();
        if (foot == null) {
            noise.eval(plan.land.censusControl(), land.x, land.z, 0, land.n, select);
        } else {
            noise.warp(foot.warp(), land.x, land.z, 0, land.n, a, b);
            for (int j = 0; j < land.n; j++) {
                long pair = foot.sample(a[j], b[j]);
                select[j] = MountainFoot.control(pair);
                turn[land.index[j]] = MountainFoot.turn(pair);
            }
        }
        if (dry != null) unresolved(cells, dry);
        int nr = 0;
        work.n = 0;
        for (int j = 0; j < land.n; j++) {
            int i = land.index[j];
            Cell cell = cells[i];
            oceanHeight[i] = cell.height;
            if (select[j] > plan.high) continue;
            float edge = cell.terrainRegionEdge;
            if (fade == null && edge != 1.0F) work.add(i);
            if (fade != null || edge != 0.0F) regions[nr++] = i;
        }
        if (work.n != 0) terrain(cells, work, plan.border, false);
        if (fade != null) fadedRecipes(cells, nr);
        else if (nr != 0) regionalRecipes(cells, nr);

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
			if (plan.chain == null) terrain(cells, work, plan.mountains, true);
			else mountainChain(cells, plan.chain);
            for (int j = 0; j < work.n; j++) {
                if (select[j] > plan.high) continue;
                int i = work.index[j];
                float alpha = Interpolation.LINEAR.apply((select[j] - plan.low) / plan.range);
                blend(cells[i], i, alpha, plan.land.heightWeight(alpha, turn[i], cells[i].height, tx[i], tz[i]));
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

	/** Preserve the outer blend and evaluate the centre first wherever a regional profile fades into it. */
	private void mountainChain(Cell[] cells, RegionalMountainPopulator chain) {
		int n = work.n;
		for (int j = 0; j < n; j++) {
			int i = regions[j] = work.index[j];
			if (!(select[j] < plan.midpoint)) cells[i].terrain = plan.mountains.type();
		}
		var profiles = chain.profiles();
		mountainProfile(cells, n, chain, profiles.center());
		mountainProfile(cells, n, chain, profiles.low());
		mountainProfile(cells, n, chain, profiles.high());
		System.arraycopy(regions, 0, work.index, 0, n);
		work.n = n;
	}

	private void mountainProfile(Cell[] cells, int n, RegionalMountainPopulator chain, TerrainPopulator profile) {
		boolean center = profile == plan.mountains;
		work.n = 0;
		for (int j = 0; j < n; j++) {
			int i = regions[j];
			Cell cell = cells[i];
			boolean chosen = chain.profiles().select(cell.terrainRegionId) == profile;
			if (center ? chosen || cell.terrainRegionEdge < 1 : chosen && cell.terrainRegionEdge > 0) work.add(i);
		}
		if (work.n == 0) return;
		heights(work, profile);
		for (int j = 0; j < work.n; j++) {
			Cell cell = cells[work.index[j]];
			float height = chain.limit(a[j]);
			cell.height = center || cell.terrainRegionEdge >= 1 ? height
				: chain.limit(NoiseUtil.lerp(cell.height, height, cell.terrainRegionEdge));
		}
		if (shapes(cells, work, profile) == 0) return;
		for (int j = 0, k = 0; j < work.n; j++) {
			Cell cell = cells[work.index[j]];
			if (cell instanceof Cell.GeometrySample) continue;
			float edge = cell.terrainRegionEdge;
			cell.erosion = center || edge >= 1 ? c[k] : NoiseUtil.lerp(cell.erosion, c[k], edge);
			cell.weirdness = center || edge >= 1 ? d[k] : NoiseUtil.lerp(cell.weirdness, d[k], edge);
			k++;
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
                if (cell.terrainRegionEdge != 1.0F) blend(cell, i, cell.terrainRegionEdge, cell.terrainRegionEdge);
            }
        }
    }

    private void fadedRecipes(Cell[] cells, int n) {
        for (int from = 0; from < n; ) {
            from = fade.open(cells, regions, from, n, tx, tz);
            for (TerrainPopulator recipe = fade.next(); recipe != null; recipe = fade.next()) {
                work.n = 0;
                for (int j = 0; j < fade.lanes(); j++) work.add(fade.lane(j));
                heights(work, recipe);
                for (int j = 0; j < work.n; j++) fade.height(j, a[j]);
                if (shapes(cells, work, recipe) == 0) continue;
                for (int j = 0, k = 0; j < work.n; j++) {
                    if (!(cells[work.index[j]] instanceof Cell.GeometrySample)) fade.shape(j, c[k], d[k++]);
                }
            }
            fade.close(cells);
        }
    }

    private void saveLower(Cell cell, int i) {
        lowH[i] = cell.height;
        lowE[i] = cell.erosion;
        lowW[i] = cell.weirdness;
    }

    private void blend(Cell cell, int i, float alpha, float heightWeight) {
        cell.height = NoiseUtil.lerp(lowH[i], cell.height, heightWeight);
        cell.erosion = NoiseUtil.lerp(lowE[i], cell.erosion, alpha);
        cell.weirdness = NoiseUtil.lerp(lowW[i], cell.weirdness, alpha);
    }

    private void terrain(Cell[] cells, Points p, TerrainPopulator recipe, boolean mountain) {
        heights(p, recipe);
        for (int j = 0; j < p.n; j++) {
            Cell cell = cells[p.index[j]];
            // In a two-sided mountain blend, Blender restores the lower tag below
            // midpoint. No other TerrainPopulator output reads that tag.
            if (!mountain || select[j] > plan.high || !(select[j] < plan.midpoint)) {
                cell.terrain = recipe.type();
            }
            cell.height = a[j];
        }
        if (shapes(cells, p, recipe) == 0) return;
        for (int j = 0, k = 0; j < p.n; j++) {
            Cell cell = cells[p.index[j]];
            if (!(cell instanceof Cell.GeometrySample)) {
                cell.erosion = c[k];
                cell.weirdness = d[k++];
            }
        }
    }

    /** The height of the recipe at every point, in a. */
    private void heights(Points p, TerrainPopulator recipe) {
        Noise ground = recipe.base();
        if (Float.isFinite(TerrainNoiseBounds.constantGround(ground))) {
            noise.eval(ground, p.x, p.z, 0, p.n, a);
        } else {
            // A datapack can share a position-only Cache2d across differently seeded
            // branches. Finish the entire ground expression before changing position.
            for (int j = 0; j < p.n; j++) a[j] = ground.compute(p.x[j], p.z[j], 0);
        }
        noise.recipe(recipe.height(), recipe.erosion(), recipe.weirdness(), keepShape && !placement);
        noise.eval(recipe.height(), p.x, p.z, 0, p.n, b);
        float baseScale = recipe.baseScale(), heightScale = recipe.heightScale();
        for (int j = 0; j < p.n; j++) a[j] = Math.max(a[j] * baseScale + b[j] * heightScale, 0.0F);
    }

    /**
     * Erosion and weirdness of the recipe that heights has just evaluated, in c and d, for the points whose cells are no
     * geometry samples, one after the other. The heights in a are overwritten.
     * @return the number of those points
     */
    private int shapes(Cell[] cells, Points p, TerrainPopulator recipe) {
        if (placement) return 0;
        int ordinary = 0;
        for (int j = 0; j < p.n; j++) {
            if (cells[p.index[j]] instanceof Cell.GeometrySample) continue;
            noise.compact(j, ordinary);
            a[ordinary] = p.x[j];
            b[ordinary] = p.z[j];
            ordinary++;
        }
        if (ordinary == 0) return 0;
        noise.shapes(recipe.erosion(), recipe.weirdness(), a, b, ordinary, c, d);
        return ordinary;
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
        float threshold = is.populator.censusDensityThreshold();
        noise.eval(is.density, work.x, work.z, 0, work.n, b);
        if (Float.isFinite(threshold) && is.populator.censusMasksFinite(LaneMath.reach(work.x, work.z, work.n))) {
            // Most of the sea has no density, and a zero mask settles a column when the other one is finite.
            int dense = 0;
            for (int j = 0; j < work.n; j++) {
                if (b[j] <= threshold) continue;
                b[dense] = b[j];
                work.x[dense] = work.x[j];
                work.z[dense] = work.z[j];
                work.index[dense++] = work.index[j];
            }
            work.n = dense;
            if (dense == 0) return;
        }
        noise.eval(is.size, work.x, work.z, 0, work.n, a);
        for (int j = 0; j < work.n; j++) {
            // Only an exactly zero finite mask is a no-op. Even 0 < islandAlpha <= .001 can modify the seabed.
            if (Float.isFinite(a[j]) && Float.isFinite(b[j]) && Float.isFinite(threshold)
                && (a[j] <= 0.5F || b[j] <= threshold)) continue;
            is.populator.applySampled(cells[work.index[j]], work.x[j], work.z[j], a[j], b[j]);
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

    private record Islands(ArchipelagoPopulator populator, IslandSettings settings,
                           ControlPoints points, float joinEnd, Noise size, Noise density) {}

    private record Ocean(ContinentLerper3 spline, OceanPopulator deep, CellPopulator shallow,
                         float deepEdge, float middleEdge, float coastEdge, float deepRange,
                         Interpolation curve) {}

    private record Plan(Islands islands, Ocean ocean, float shallow, float inland, float width,
                        Interpolation curve, Blender land, float low, float high, float range,
                        float midpoint, TerrainPopulator border, RegionCrossFade fade, RegionSelector selector,
						TerrainPopulator mountains, RegionalMountainPopulator chain) {
        // A subclass can override apply. Only bind the concrete native graph, retaining
        // the point sampler for custom blends and reversed thresholds. With a cross-fade
        // there is no border recipe.
        static Plan bind(CellPopulator node) {
            RegionCrossFade fade = null;
            if (node instanceof RegionCrossFade.Finished finished) {
                fade = finished.fade();
                node = finished.terrain();
            }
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
                    || !(sea.censusLower() instanceof OceanPopulator deep)) return null;
			RegionalMountainPopulator chain = land.censusUpper() instanceof RegionalMountainPopulator varied ? varied : null;
			if (!((chain == null ? land.censusUpper() : chain.profiles().center()) instanceof TerrainPopulator mountains)) return null;
            TerrainPopulator border = null;
            CellPopulator recipes;
            if (fade != null) {
                if (land.censusLower() != fade) return null;
                recipes = fade.selector();
            } else {
                if (!(land.censusLower() instanceof RegionLerper regional) || regional.getClass() != RegionLerper.class
                        || !(regional.censusLower() instanceof TerrainPopulator single)) return null;
                border = single;
                recipes = regional.censusUpper();
            }
            if (!(recipes instanceof RegionSelector selector) || selector.getClass() != RegionSelector.class) return null;
            if (!(outer.censusLow() <= outer.censusHigh()) || !(land.censusLow() <= land.censusHigh())
                    || !(sea.censusLow() <= sea.censusMidpoint()) || !(sea.censusMidpoint() <= sea.censusHigh())) return null;
            var ocean = new Ocean(sea, deep, sea.censusMiddle(), sea.censusLow(), sea.censusMidpoint(),
                    sea.censusHigh(), sea.censusLowerRange(), sea.censusInterpolation());
            return new Plan(islands, ocean, outer.censusLow(), outer.censusHigh(), outer.censusRange(),
                    outer.censusInterpolation(), land, land.censusLow(), land.censusHigh(),
                    land.censusRange(), land.censusMidpoint(), border, fade, selector, mountains, chain);
        }
    }
}
