package raccoonman.reterraforged.world.worldgen.cell.terrain.region;

import java.util.function.ToLongFunction;

import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineBox;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineForm;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;

/**
 * Bounds of the height that {@link RegionCrossFade} mixes over a box.
 *
 * <p>Every mixed height is an average of the heights that the recipes of the sites in reach have at that column, with
 * weights that are not negative, and the fade adds no noise of its own; so it lies between the lowest and the highest
 * bound of these recipes. A weight only depends on how much farther away than the nearest site its own site lies, so
 * bounds of the distances bound the weights, and the average taken at these ends lies within the recipes' bounds.
 *
 * <p>The sites are those the fade itself looks at: the nine around the column, and the sixteen around them once the
 * nearest one is so far away that they can have a weight. An object belongs to one lane and is refilled for every box.
 */
public final class RegionFadeBounds {
    /** Sites with a weight in one box. More than that has no bound. */
    public static final int SITES = 8;

    private final RegionModule regions;
    private final RegionSelector selector;
    // The box, then the sites in reach of it: where they are, their least and greatest distance and their recipe.
    private float x0, x1, z0, z1;
    private final float[] siteX = new float[SITES], siteZ = new float[SITES], low = new float[SITES], high = new float[SITES];
    private final int[] recipeOf = new int[SITES];
    private int sites;
    /** The nearest site of every column of the box lies between these distances. */
    private float nearestLow, nearestHigh;
    private float secondHigh;

    // The different recipes of these sites with the bounds of their weights.
    private final CellPopulator[] recipes = new CellPopulator[SITES];
    private final double[] least = new double[SITES], most = new double[SITES];
    private final double[] lowest = new double[SITES], highest = new double[SITES];
    private int count;
    /** Null without affine bounds. */
    private final AffineForm[] distances, shares;

    /** With affine bounds {@link #weigh} can be asked, otherwise only {@link #heightBounds}. */
    public RegionFadeBounds(RegionCrossFade fade, boolean affine) {
        this.regions = fade.regions();
        this.selector = fade.selector();
        this.distances = affine ? forms() : null;
        this.shares = affine ? forms() : null;
    }

    /** One form for each recipe a box can have. */
    public static AffineForm[] forms() {
        AffineForm[] forms = new AffineForm[SITES];
        for (int i = 0; i < SITES; i++) forms[i] = new AffineForm();
        return forms;
    }

    /** The different recipes in reach of the last box. */
    public int recipes() { return this.count; }
    public CellPopulator recipe(int i) { return this.recipes[i]; }

    private float siteX(int x, int z) {
        return x + NoiseUtil.cell(this.regions.censusSeed(), x, z).x() * 0.7F;
    }

    private float siteZ(int x, int z) {
        return z + NoiseUtil.cell(this.regions.censusSeed(), x, z).y() * 0.7F;
    }

    // The distance function rises with each offset, in binary32 as well.
    private float least(float siteX, float siteZ) {
        return DistanceFunction.NATURAL.apply(nearest(siteX - this.x1, siteX - this.x0), nearest(siteZ - this.z1, siteZ - this.z0));
    }

    private float greatest(float siteX, float siteZ) {
        return DistanceFunction.NATURAL.apply(farthest(siteX - this.x1, siteX - this.x0), farthest(siteZ - this.z1, siteZ - this.z0));
    }

    private static float nearest(float low, float high) {
        return low <= 0 && high >= 0 ? 0 : Math.min(Math.abs(low), Math.abs(high));
    }

    private static float farthest(float low, float high) {
        return Math.max(Math.abs(low), Math.abs(high));
    }

    /** Lists the sites and recipes with a weight anywhere in the box, given in region coordinates. False without a bound. */
    private boolean scan(float x0, float x1, float z0, float z1) {
        this.x0 = x0;
        this.x1 = x1;
        this.z0 = z0;
        this.z1 = z1;
        this.sites = this.count = 0;
        int left = NoiseUtil.floor(x0), right = NoiseUtil.floor(x1), top = NoiseUtil.floor(z0), bottom = NoiseUtil.floor(z1);
        if (right - left > 1 || bottom - top > 1) return false;
        this.nearestLow = this.nearestHigh = this.secondHigh = Float.MAX_VALUE;
        this.measure(left, right, top, bottom, 1);
        int reach = 1;
        if (this.nearestHigh + RegionCrossFade.span(this.nearestHigh) > RegionCrossFade.OUTSIDE_LEGACY_SCAN) {
            // The fade leaves the outer sites out where the legacy edge is one.
            if (this.regions.censusEdge(this.nearestLow, this.secondHigh) == 1) return false;
            this.measure(left, right, top, bottom, reach = 2);
        }
        for (int z = top - reach; z <= bottom + reach; z++) {
            for (int x = left - reach; x <= right + reach; x++) {
                float siteX = this.siteX(x, z), siteZ = this.siteZ(x, z), least = this.least(siteX, siteZ);
                // A nearer nearest site only leaves less room, so the greatest distance of the nearest one decides.
                if (least - this.nearestHigh >= RegionCrossFade.span(this.nearestHigh)) continue;
                if (this.sites == SITES) return false;
                int i = this.sites++;
                this.siteX[i] = siteX;
                this.siteZ[i] = siteZ;
                this.low[i] = least;
                this.high[i] = this.greatest(siteX, siteZ);
                this.recipeOf[i] = this.recipeIndex(this.selector.get(this.regions.censusIdentity(x, z)));
            }
        }
        return true;
    }

    private void measure(int left, int right, int top, int bottom, int reach) {
        for (int z = top - reach; z <= bottom + reach; z++) {
            for (int x = left - reach; x <= right + reach; x++) {
                float siteX = this.siteX(x, z), siteZ = this.siteZ(x, z), greatest = this.greatest(siteX, siteZ);
                this.nearestLow = Math.min(this.nearestLow, this.least(siteX, siteZ));
                this.secondHigh = Math.min(this.secondHigh, Math.max(this.nearestHigh, greatest));
                this.nearestHigh = Math.min(this.nearestHigh, greatest);
            }
        }
    }

    private int recipeIndex(CellPopulator recipe) {
        for (int i = 0; i < this.count; i++) if (this.recipes[i] == recipe) return i;
        this.recipes[this.count] = recipe;
        return this.count++;
    }

    /**
     * The height over a box of blocks, in out.selected(). The legacy border has no part in it, so out.edge() is one. False
     * without a bound. The heights are asked for a recipe and answer with a {@link NoiseRange}.
     */
    public boolean heightBounds(long blocksX, long blocksZ, ToLongFunction<CellPopulator> heights, RegionModule.Heights out) {
        var warp = this.regions.censusWarp();
        long warpedX = Domains.warpedX(warp, blocksX, blocksZ, 0), warpedZ = Domains.warpedZ(warp, blocksX, blocksZ, 0);
        if (!NoiseRange.finite(warpedX) || !NoiseRange.finite(warpedZ)) return false;
        float frequency = this.regions.censusFrequency();
        long boxX = NoiseRange.scale(warpedX, frequency), boxZ = NoiseRange.scale(warpedZ, frequency);
        if (!NoiseRange.within(boxX, 1 << 20) || !NoiseRange.within(boxZ, 1 << 20)) return false;
        if (!this.scan(NoiseRange.lo(boxX), NoiseRange.hi(boxX), NoiseRange.lo(boxZ), NoiseRange.hi(boxZ))) return false;
        for (int r = 0; r < this.count; r++) {
            long height = heights.applyAsLong(this.recipes[r]);
            if (this.count == 1) {
                out.set(height, NoiseRange.point(1));
                return true;
            }
            if (!NoiseRange.finite(height)) return false;
            this.lowest[r] = NoiseRange.lo(height);
            this.highest[r] = NoiseRange.hi(height);
            this.least[r] = this.most[r] = 0;
        }
        double narrow = RegionCrossFade.span(this.nearestLow), wide = RegionCrossFade.span(this.nearestHigh);
        for (int i = 0; i < this.sites; i++) {
            // The share of the span that is left rises with the distance of the nearest site and falls with that of this one.
            double from = narrow > 0 ? 1 - ((double) this.high[i] - this.nearestLow) / narrow : 0;
            double to = 1 - Math.max(0, (double) this.low[i] - this.nearestHigh) / wide;
            this.least[this.recipeOf[i]] += weight(from - ROUNDING);
            this.most[this.recipeOf[i]] += weight(to + ROUNDING);
        }
        out.set(NoiseRange.of(this.extreme(this.lowest, 1), this.extreme(this.highest, -1)), NoiseRange.point(1));
        return true;
    }

    // Covers the binary32 subtraction of two distances. Two sites lie more than 0.3 apart, so where a second one has a
    // weight the nearest one is more than 0.08 away and the span they are divided by more than 0.1.
    private static final double ROUNDING = 0x1p-16;

    private static double weight(double t) {
        double s = Math.clamp(t, 0, 1);
        return s * s * (3 - 2 * s);
    }

    /**
     * The least average the weights allow for these heights, or the greatest one with sign -1. It is taken with the
     * greatest weight for the heights up to a certain one and the least weight for the others.
     */
    private float extreme(double[] heights, int sign) {
        double best = Double.POSITIVE_INFINITY, size = 0;
        for (int pivot = 0; pivot < this.count; pivot++) {
            double sum = 0, total = 0;
            for (int r = 0; r < this.count; r++) {
                double height = sign * heights[r];
                double weight = height <= sign * heights[pivot] ? this.most[r] : this.least[r];
                sum += weight * height;
                total += weight;
            }
            if (total > 0) best = Math.min(best, sum / total);
            size = Math.max(size, Math.abs(heights[pivot]));
        }
        return sign * Math.nextDown((float) (best - 0x1p-40 * size));
    }

    /**
     * Encloses the weights over a box in region coordinates, for {@link #blend} with the heights of the recipes found.
     * False without a bound.
     */
    public boolean weigh(AffineBox box) {
        if (!box.within(1 << 20) || !this.scan(box.x().lo(), box.x().hi(), box.z().lo(), box.z().hi())) return false;
        if (this.count == 1) return true;
        var work = box.work();
        long mark = work.mark();
        boolean known = this.shares(box, work.form(), work.form(), work.form());
        work.release(mark);
        return known;
    }

    private boolean shares(AffineBox box, AffineForm inverse, AffineForm total, AffineForm t) {
        var work = box.work();
        for (int i = 0; i < this.sites; i++) {
            long mark = work.mark();
            var dx = work.form().set(box.x()).subtractFrom(this.siteX[i]);
            var dz = work.form().set(box.z()).subtractFrom(this.siteZ[i]);
            var squares = work.form().set(dx).square().plus(work.form().set(dz).square());
            this.distances[i].set(dx.abs()).plus(dz.abs()).plus(squares);
            work.release(mark);
        }
        boolean constant = RegionCrossFade.span(this.nearestLow) == RegionCrossFade.MAX_GAP;
        if (!constant) {
            inverse.set(this.distances[0]);
            for (int i = 1; i < this.sites; i++) inverse.min(this.distances[i]);
            inverse.times(RegionCrossFade.MAX_RELATIVE_GAP).min(t.point(RegionCrossFade.MAX_GAP));
            if (!inverse.reciprocal().finite()) return false;
        }
        for (int r = 0; r < this.count; r++) this.shares[r].point(0);
        for (int i = 0; i < this.sites; i++) {
            // How much farther away than the nearest site. The difference of two sites varies less than either distance.
            t.point(0);
            long mark = work.mark();
            var difference = work.form();
            for (int j = 0; j < this.sites; j++) {
                if (j != i && this.low[j] <= this.nearestHigh) t.max(difference.set(this.distances[i]).minus(this.distances[j]));
            }
            if (constant) t.divide(RegionCrossFade.MAX_GAP);
            else t.times(inverse);
            t.subtractFrom(1).clamp(0, 1).hermite(work);
            work.release(mark);
            if (!t.finite()) return false;
            this.shares[this.recipeOf[i]].plus(t);
        }
        total.point(0);
        for (int r = 0; r < this.count; r++) {
            this.least[r] = Math.max(0, this.shares[r].lo());
            this.most[r] = Math.max(0, this.shares[r].hi());
            total.plus(this.shares[r]);
        }
        // The nearest site has the weight one.
        if (total.lo() < 0.5F) total.intersect(1, this.sites);
        if (!total.reciprocal().finite()) return false;
        for (int r = 0; r < this.count; r++) this.shares[r].times(total);
        return true;
    }

    /** The mixed height, from the height of each recipe over the box of the last {@link #weigh}. Fills and returns out. */
    public AffineForm blend(AffineForm[] heights, AffineForm out) {
        if (this.count == 1) return out.set(heights[0]);
        if (!out.average(heights, this.shares, this.count).finite()) return out.unknown();
        for (int r = 0; r < this.count; r++) {
            this.lowest[r] = heights[r].lo();
            this.highest[r] = heights[r].hi();
        }
        return out.intersect(this.extreme(this.lowest, 1), this.extreme(this.highest, -1));
    }
}
