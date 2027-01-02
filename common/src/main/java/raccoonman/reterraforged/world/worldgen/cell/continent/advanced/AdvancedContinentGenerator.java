package raccoonman.reterraforged.world.worldgen.cell.continent.advanced;

import raccoonman.reterraforged.concurrent.Resource;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;
import raccoonman.reterraforged.world.worldgen.cell.continent.SimpleContinent;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.Rivermap;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil.Vec2f;
import raccoonman.reterraforged.world.worldgen.noise.domain.AffineDomain;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineBox;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineForm;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineNoise;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineSpectrum;
import raccoonman.reterraforged.world.worldgen.noise.module.AffineWork;
import raccoonman.reterraforged.world.worldgen.noise.module.LaneMath;
import raccoonman.reterraforged.world.worldgen.noise.module.Line;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseGraph;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.noise.module.Perlin2;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;
import raccoonman.reterraforged.world.worldgen.util.Seed;

public class AdvancedContinentGenerator extends AbstractContinent implements SimpleContinent {
    protected static float CENTER_CORRECTION = 0.35F;
    protected float frequency;
    protected float variance;
    protected int varianceSeed;
    protected Domain warp;
    protected Noise cliffNoise;
    protected Noise bayNoise;
    private final boolean recordContinentCell;
    
    private final boolean continuousCoast;
    private final int rules;
    private WarpSource coastWarp;

    public AdvancedContinentGenerator(Seed seed, GeneratorContext context) {
        super(seed, context);
        WorldSettings settings = context.preset.world();
        this.rules = context.preset.rulesVersion();
        this.continuousCoast = IslandGenerationPolicy.isEnhanced(context.preset.island());
        this.recordContinentCell = context.preset.rivers().hydrologyMode == HydrologyMode.REALISTIC;
        int tectonicScale = settings.continent.continentScale * 4;
        this.frequency = 1.0F / tectonicScale;
        this.varianceSeed = seed.next();
        this.variance = settings.continent.continentSizeVariance;
        this.warp = this.createWarp(seed, tectonicScale, settings.continent);
        
        float frequency = 1.0F / this.frequency;
        
        Noise cliffNoise = Noises.simplex2(seed.next(), this.continentScale / 2, 2);
        cliffNoise = Noises.clamp(cliffNoise, 0.1F, 0.25F);
        cliffNoise = Noises.map(cliffNoise, 0.0F, 1.0F);
        cliffNoise = Noises.frequency(cliffNoise, frequency);
        this.cliffNoise = cliffNoise;

        Noise bayNoise = Noises.simplex(seed.next(), 100, 1);
        bayNoise = Noises.mul(bayNoise, 0.1F);
        bayNoise = Noises.add(bayNoise, 0.9F);
        bayNoise = Noises.frequency(bayNoise, frequency);
        this.bayNoise = bayNoise;
    }
    
    public Domain censusWarp() { return this.warp; }
    public boolean recordsContinentCell() { return this.recordContinentCell; }

    @Override
    public void apply(Cell cell, float x, float y) {
        float wx = this.warp.getX(x, y, 0);
        float wy = this.warp.getZ(x, y, 0);
        this.applyCensusWarped(cell, wx, wy);
    }

    /** Shared by the point sampler and the census after the two native domain offsets. */
    public final void applyCensusWarped(Cell cell, float wx, float wy) {
        float x = wx * this.frequency;
        float y = wy * this.frequency;
        int xi = NoiseUtil.floor(x);
        int yi = NoiseUtil.floor(y);
        int cellX = xi;
        int cellY = yi;
        float cellPointX = x;
        float cellPointY = y;
        float nearest = Float.MAX_VALUE;
        for (int cy = yi - 1; cy <= yi + 1; ++cy) {
            for (int cx = xi - 1; cx <= xi + 1; ++cx) {
                Vec2f vec = NoiseUtil.cell(this.seed, cx, cy);
                float px = cx + vec.x() * this.jitter;
                float py = cy + vec.y() * this.jitter;
                float dist2 = Line.distSq(x, y, px, py);
                if (dist2 < nearest) {
                    cellPointX = px;
                    cellPointY = py;
                    cellX = cx;
                    cellY = cy;
                    nearest = dist2;
                }
            }
        }
        nearest = Float.MAX_VALUE;
        float sumX = 0.0F;
        float sumY = 0.0F;
        for (int cy2 = cellY - 1; cy2 <= cellY + 1; ++cy2) {
            for (int cx2 = cellX - 1; cx2 <= cellX + 1; ++cx2) {
                if (cx2 != cellX || cy2 != cellY) {
                    Vec2f vec2 = NoiseUtil.cell(this.seed, cx2, cy2);
                    float px2 = cx2 + vec2.x() * this.jitter;
                    float py2 = cy2 + vec2.y() * this.jitter;
                    float dist3 = getDistance(x, y, cellPointX, cellPointY, px2, py2);
                    sumX += px2;
                    sumY += py2;
                    if (dist3 < nearest) {
                        nearest = dist3;
                    }
                }
            }
        }
        cell.continentDistance = NoiseUtil.sqrt(nearest);
        cell.continentX = this.getCorrectedContinentCenter(cellPointX, sumX / 8.0F);
        cell.continentZ = this.getCorrectedContinentCenter(cellPointY, sumY / 8.0F);
        if (this.recordContinentCell) {
            cell.continentCellX = cellX;
            cell.continentCellZ = cellY;
        }
        if (this.shouldSkip(cellX, cellY)) {
            return;
        }
        cell.continentId = AbstractContinent.getCellValue(this.seed, cellX, cellY);
        cell.continentEdgeBeforeBay = this.getUnshapedDistanceValue(cellX, cellY, nearest);
        cell.continentEdge = this.remapCoast(x, y, cell.continentEdgeBeforeBay);
    }
    
    @Override
    public float getEdgeValue(float x, float z) {
        try (Resource<Cell> resource = Cell.getResource()) {
            Cell cell = resource.get();
            this.apply(cell, x, z);
            return cell.continentEdge;
        }
    }

    /**
     * Certifies the open ocean branch before either bay remap can run. The two axes of a box of blocks are
     * {@link NoiseRange}s, here and below.
     */
    public boolean belowDeepOcean(long blocksX, long blocksZ) {
        return belowShelf(blocksX, blocksZ, this.controlPoints.deepOcean);
    }

    /** All native remaps leave an unshaped edge below shallowOcean intact. */
    public boolean belowShelf(long blocksX, long blocksZ, float threshold) {
        return threshold > 0 && threshold <= this.controlPoints.shallowOcean
            && this.controlPoints.inland > this.controlPoints.shallowOcean && this.controlPoints.coast >= this.controlPoints.shallowOcean
            && edgeLimit(blocksX, blocksZ, threshold, false) < threshold;
    }

    public boolean aboveInland(long blocksX, long blocksZ, float threshold) {
        return threshold >= this.controlPoints.inland && lowerCoastEdge(blocksX, blocksZ, threshold) > threshold;
    }

    /** A finite result encloses the remapped edge from below on the entire native rectangle. */
    public float lowerCoastEdge(long blocksX, long blocksZ, float threshold) {
        return threshold >= this.controlPoints.shallowOcean ? edgeLimit(blocksX, blocksZ, threshold, true) : Float.NaN;
    }

    private float edgeLimit(long blocksX, long blocksZ, float threshold, boolean land) {
        if (getClass() != AdvancedContinentGenerator.class || !Float.isFinite(this.jitter)) return Float.NaN;
        float corner = getEdgeValue(NoiseRange.lo(blocksX), NoiseRange.lo(blocksZ));
        if (land ? !(corner > threshold) : !(corner < threshold)) return Float.NaN;
        long warpedX = Domains.warpedX(this.warp, blocksX, blocksZ, 0), warpedZ = Domains.warpedZ(this.warp, blocksX, blocksZ, 0);
        if (!NoiseRange.finite(warpedX) || !NoiseRange.finite(warpedZ)) return Float.NaN;
        long boxX = NoiseRange.scale(warpedX, this.frequency), boxZ = NoiseRange.scale(warpedZ, this.frequency);
        if (!NoiseRange.within(boxX, 1 << 20) || !NoiseRange.within(boxZ, 1 << 20)) return Float.NaN;
        int x0 = NoiseUtil.floor(NoiseRange.lo(boxX)), x1 = NoiseUtil.floor(NoiseRange.hi(boxX));
        int z0 = NoiseUtil.floor(NoiseRange.lo(boxZ)), z1 = NoiseUtil.floor(NoiseRange.hi(boxZ));
        if (x1 - x0 > 2 || z1 - z0 > 2) return Float.NaN;
        boolean whole = x0 == x1 && z0 == z1;
        float limit = land ? Float.POSITIVE_INFINITY : 0;
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                // Negative integral coordinates use the lower cell in NoiseUtil.floor. Closed
                // intersections include either side of every tie while keeping the actual stencil.
                long pieceX = whole ? boxX : NoiseRange.intersect(boxX, NoiseRange.of(x, x + 1));
                long pieceZ = whole ? boxZ : NoiseRange.intersect(boxZ, NoiseRange.of(z, z + 1));
                float edge = edgeLimit(pieceX, pieceZ, x, z, threshold, land);
                if (!Float.isFinite(edge)) return Float.NaN;
                limit = land ? Math.min(limit, edge) : Math.max(limit, edge);
            }
        }
        return limit;
    }

    private float edgeLimit(long boxX, long boxZ, int cellX, int cellZ, float threshold, boolean land) {
        float bestUpper = Float.POSITIVE_INFINITY;
        for (int z = cellZ - 1; z <= cellZ + 1; z++) {
            for (int x = cellX - 1; x <= cellX + 1; x++) bestUpper = Math.min(bestUpper, centreDistance(boxX, boxZ, x, z, false));
        }
        if (!Float.isFinite(bestUpper) || bestUpper >= Float.MAX_VALUE) return Float.NaN;
        float limit = land ? Float.POSITIVE_INFINITY : 0;
        for (int z = cellZ - 1; z <= cellZ + 1; z++) {
            for (int x = cellX - 1; x <= cellX + 1; x++) {
                if (centreDistance(boxX, boxZ, x, z, true) > bestUpper) continue;
                if (this.shouldSkip(x, z)) {
                    if (land) return Float.NaN;
                    continue;
                }
                float raw = this.getUnshapedDistanceValue(x, z, bisectorBound(boxX, boxZ, x, z, this.seed, this.jitter, land));
                float edge = land ? lowerRemap(boxX, boxZ, raw, threshold) : raw;
                if (land ? !(edge > threshold) : !(edge < threshold)) return Float.NaN;
                limit = land ? Math.min(limit, edge) : Math.max(limit, edge);
            }
        }
        return limit;
    }

    private float lowerRemap(long boxX, long boxZ, float low, float threshold) {
        float shallow = this.controlPoints.shallowOcean, inland = this.controlPoints.inland;
        if (low >= inland) return low;
        if (!(low > threshold && shallow >= 0 && inland > shallow && inland <= 1)) return Float.NaN;
        long cliff = NoiseRange.bound(this.cliffNoise, boxX, boxZ, 0);
        if (!NoiseRange.finite(cliff) || NoiseRange.lo(cliff) < 0 || NoiseRange.hi(cliff) > 1) return Float.NaN;
        // A saturated cliff is an exact identity, including both float subtractions in the two lerps.
        if (NoiseRange.lo(cliff) == 1) return low;
        long distance = NoiseRange.of(low, inland);
        float legacyLow = inland;
        for (int pass = 0; pass < 2; pass++) {
            long alpha = NoiseRange.clamp(NoiseRange.divide(distance, inland), 0, 1);
            // A rounded first lerp could just exceed inland. In the second pass, replacing any
            // alpha > 1 by 1 preserves a lower bound because distance - distance*cliff >= 0.
            distance = NoiseRange.blend(NoiseRange.product(distance, cliff), distance, alpha);
            if (!NoiseRange.finite(distance)) return Float.NaN;
            legacyLow = Math.min(legacyLow, NoiseRange.lo(distance));
            if (!this.continuousCoast && !(legacyLow > threshold)) return Float.NaN;
        }
        if (!this.continuousCoast) return legacyLow;
        // Both passes run in continuous-coast mode. Its additional joined shore can only lift the edge.
        long offset = NoiseRange.minus(NoiseRange.of(low, inland), NoiseRange.point(shallow));
        long weight = NoiseRange.blend(cliff, NoiseRange.point(1), NoiseRange.divide(offset, inland - shallow));
        float shore = shallow + NoiseRange.lo(NoiseRange.product(offset, weight));
        float joined = Math.min(shore, shallow + (inland - shallow) * 0.25F);
        return Math.min(inland, Math.max(NoiseRange.lo(distance), joined));
    }

    private float centreDistance(long boxX, long boxZ, int x, int z, boolean lowerBound) {
        var v = NoiseUtil.cell(this.seed, x, z);
        float px = x + v.x() * this.jitter, pz = z + v.y() * this.jitter;
        float xl = NoiseRange.lo(boxX) - px, xh = NoiseRange.hi(boxX) - px, zl = NoiseRange.lo(boxZ) - pz, zh = NoiseRange.hi(boxZ) - pz;
        return lowerBound ? NoiseRange.squareLow(xl, xh) + NoiseRange.squareLow(zl, zh)
            : NoiseRange.squareHigh(xl, xh) + NoiseRange.squareHigh(zl, zh);
    }

    // The interval operations of NoiseRange on their ends. One coarse proof visits up to 72 bisectors per cell.
    static float bisectorBound(long boxX, long boxZ, int x, int z, int seed, float jitter, boolean lowerBound) {
        var v = NoiseUtil.cell(seed, x, z);
        float ax = x + v.x() * jitter, az = z + v.y() * jitter;
        float xl = NoiseRange.lo(boxX), xh = NoiseRange.hi(boxX), zl = NoiseRange.lo(boxZ), zh = NoiseRange.hi(boxZ);
        float nearest = Float.MAX_VALUE;
        for (int j = z - 1; j <= z + 1; j++) {
            for (int i = x - 1; i <= x + 1; i++) {
                if (i == x && j == z) continue;
                var w = NoiseUtil.cell(seed, i, j);
                float bx = i + w.x() * jitter, bz = j + w.y() * jitter;
                float mx = midPoint(ax, bx), mz = midPoint(az, bz);
                // Match the intermediate float additions in getDistance and getDistance2Line.
                float dx = (mx + -(bz - az)) - mx, dz = (mz + (bx - ax)) - mz, length = dx * dx + dz * dz;
                boolean east = dx >= 0, south = dz >= 0;
                float first = (((east ? xl : xh) - mx) * dx + ((south ? zl : zh) - mz) * dz) / length;
                float last = (((east ? xh : xl) - mx) * dx + ((south ? zh : zl) - mz) * dz) / length;
                // The foot of the perpendicular on the bisector, then the offsets from it.
                float left = xl - (mx + (east ? last : first) * dx), right = xh - (mx + (east ? first : last) * dx);
                float top = zl - (mz + (south ? last : first) * dz), bottom = zh - (mz + (south ? first : last) * dz);
                float low = NoiseRange.squareLow(left, right) + NoiseRange.squareLow(top, bottom);
                float high = NoiseRange.squareHigh(left, right) + NoiseRange.squareHigh(top, bottom);
                if (Float.isFinite(low) && Float.isFinite(high) && low <= high) nearest = Math.min(nearest, lowerBound ? low : high);
                else if (lowerBound) return 0;
            }
        }
        return nearest;
    }
    
    /**
     * Final edge for reset cells, retaining the square's two shared block coordinates. Fills and returns out, a form of the
     * caller that is unknown where there is no finite bound. Leaves the blocks and the stacks of their lane as they are.
     */
    public AffineForm affineCoast(AffineBox blocks, AffineSpectrum spectrum, AffineForm out) {
        long mark = blocks.work().mark();
        affineEdge(blocks, spectrum, out);
        blocks.work().release(mark);
        return out;
    }

    private AffineForm affineEdge(AffineBox blocks, AffineSpectrum spectrum, AffineForm out) {
        if (getClass() != AdvancedContinentGenerator.class || !blocks.within(1 << 23)
                || !(Math.abs(jitter) <= 1 && frequency > 0 && Float.isFinite(frequency))
                || !Float.isFinite(variance) || !(controlPoints.shallowOcean >= 0
                && controlPoints.inland > controlPoints.shallowOcean && controlPoints.inland <= 1)) {
            return out.unknown();
        }
        var work = blocks.work();
        // createWarp builds both Perlin2 axes with identical octave parameters. Share their
        // coordinates only for that exact domain, and evaluate every octave of both axes.
        var box = work.box();
        var source = this.coastWarp;
        if (source != null && source.domain() == this.warp) {
            var axis = source.x();
            if (axis.interpolation() != Interpolation.CURVE3 || axis.octaves() < 1 || axis.octaves() > 16
                    || !(axis.max() > axis.min()) || !Float.isFinite(axis.max() - axis.min())
                    || !Float.isFinite(axis.lacunarity()) || !(Math.abs(axis.gain()) <= 16)) {
                return out.unknown();
            }
            spectrum.begin(blocks, axis, source.z(), source.strength());
            spectrum.extend(axis.octaves(), box);
        } else {
            box.set(AffineDomain.warp(this.warp, blocks, 0));
        }
        box.scale(frequency);
        if (!box.within(1 << 20)) return out.unknown();
        int x0 = NoiseUtil.floor(box.x().lo()), x1 = NoiseUtil.floor(box.x().hi());
        int z0 = NoiseUtil.floor(box.z().lo()), z1 = NoiseUtil.floor(box.z().hi());
        if (x1 - x0 > 2 || z1 - z0 > 2) return out.unknown();

        // Use every native stencil at seams, including negative integer endpoints. Keeping
        // the full affine box for each stencil avoids reparameterizing the shared variables.
        // Their union fits a 5x5 mask and each possible winner needs its bisectors only once.
        int winners = 0;
        for (int z = z0; z <= z1; z++)
            for (int x = x0; x <= x1; x++)
                winners |= affineWinners(box.x(), box.z(), x, z) << (5 * (z - z0) + x - x0);
        AffineForm part = work.form(), line = work.form();
        for (int left = winners; left != 0; left &= left - 1) {
            int bit = Integer.numberOfTrailingZeros(left);
            int x = x0 - 1 + bit % 5, z = z0 - 1 + bit / 5;
            // A skipped cell stays at zero, which the remap also fixes.
            if (shouldSkip(x, z)) part.point(0);
            else affineBisectors(box.x(), box.z(), x, z, line, part);
            if (!part.finite()) return out.unknown();
            if (left == winners) out.set(part);
            else out.hull(part);
        }
        return winners == 0 ? out.unknown() : affineRemap(box, out);
    }

    private int affineWinners(AffineForm x, AffineForm z, int cx, int cz) {
        float rx = 0, rz = 0, best = Float.POSITIVE_INFINITY;
        for (int j = cz - 1; j <= cz + 1; j++) {
            for (int i = cx - 1; i <= cx + 1; i++) {
                var p = NoiseUtil.cell(seed, i, j);
                float px = i + p.x() * jitter, pz = j + p.y() * jitter;
                float d = Line.distSq(x.c(), z.c(), px, pz);
                if (d < best) {
                    best = d;
                    rx = px;
                    rz = pz;
                }
            }
        }
        // The centre sample only chooses a competitor R. In |X-P|² - |X-R|² the
        // quadratic cancels exactly. Reject only for a strictly positive lower bound.
        // In the owning floor each component of either offset is <=3 (unit jitter).
        // Each float distSq costs <5*2^-24*18 absolute error, so 2^-15 covers both
        // rounded distances, subnormals and the double evaluation below, including ties.
        int mask = 0;
        double sx = (double) x.c() - rx, sz = (double) z.c() - rz;
        for (int j = cz - 1; j <= cz + 1; j++) {
            for (int i = cx - 1; i <= cx + 1; i++) {
                var p = NoiseUtil.cell(seed, i, j);
                double dx = (double) rx - (i + p.x() * jitter), dz = (double) rz - (j + p.y() * jitter);
                double delta = dx * (2 * sx + dx) + dz * (2 * sz + dz);
                double radius = Math.abs(dx * x.u() + dz * z.u()) + Math.abs(dx * x.v() + dz * z.v())
                    + Math.abs(dx) * x.r() + Math.abs(dz) * z.r();
                if (delta <= 2 * radius + 0x1p-15)
                    mask |= 1 << (5 * (j - cz + 1) + i - cx + 1);
            }
        }
        return mask;
    }

    /** Fills nearest. The line is scratch. */
    private AffineForm affineBisectors(AffineForm x, AffineForm z, int cx, int cz, AffineForm line, AffineForm nearest) {
        float factor = getVariedDistanceValue(cx, cz, 1);
        if (!(factor >= 0 && factor <= 1)) return nearest.unknown();
        if (factor == 0) return nearest.point(0);
        double scale = Math.sqrt(factor);
        var a = NoiseUtil.cell(seed, cx, cz);
        float ax = cx + a.x() * jitter, az = cz + a.y() * jitter;
        double spread = Math.abs((double) x.u()) + Math.abs((double) x.v()) + x.r()
            + Math.abs((double) z.u()) + Math.abs((double) z.v()) + z.r();
        double lower = Double.POSITIVE_INFINITY, upper = Double.POSITIVE_INFINITY;
        boolean any = false;
        for (int j = cz - 1; j <= cz + 1; j++) {
            for (int i = cx - 1; i <= cx + 1; i++) {
                if (i == cx && j == cz) continue;
                var b = NoiseUtil.cell(seed, i, j);
                float bx = i + b.x() * jitter, bz = j + b.y() * jitter;
                float mx = midPoint(ax, bx), mz = midPoint(az, bz);
                // The actual line includes both rounded additions in getDistance.
                float dx = (mx + -(bz - az)) - mx, dz = (mz + (bx - ax)) - mz;
                double len2 = (double) dx * dx + (double) dz * dz;
                if (!(len2 >= 0x1p-20 && len2 <= 64)) return nearest.unknown();
                // sqrt(fl(factor * d²)) is monotone, so take the minimum directly
                // in length space. The ideal signed length is linear in both inputs.
                double k = scale / Math.sqrt(len2), nx = dz * k, nz = -dx * k;
                double px = (double) x.c() - mx, pz = (double) z.c() - mz;
                double c = nx * px + nz * pz;
                double u = nx * x.u() + nz * z.u(), v = nx * x.v() + nz * z.v();
                // With U=2^-24, the dot and norm² cost <=4U|p||d| and 3U|d|².
                // Division and scaling back give <12U|p| projection error. Adding m,
                // subtracting X, distSq, variance multiplication and the rounded sqrt
                // add <10U(|p|+|m|). The slack covers subnormals, double arithmetic
                // and endpoint comparisons. fit also encloses its float coefficients.
                double error = 32 * 0x1p-24 * (0.25 + Math.abs(px) + Math.abs(pz) + spread
                    + Math.abs((double) mx) + Math.abs((double) mz));
                double r = Math.abs(nx) * x.r() + Math.abs(nz) * z.r() + error;
                double radius = Math.abs(u) + Math.abs(v) + r;
                double lo = Math.abs(c) - radius, hi = Math.abs(c) + radius;
                if (hi <= 0.05F) return nearest.point(0);
                if (lo > upper) continue;
                line.fit(c, u, v, r).abs();
                if (!any || hi < lower) nearest.set(line);
                else nearest.min(line);
                any = true;
                lower = Math.min(lower, lo);
                upper = Math.min(upper, hi);
            }
        }
        if (!any || !nearest.finite()) return nearest.unknown();
        return lower >= 0.25F ? nearest.point(1) : nearest.map(0.05F, 0.25F, 0.2F);
    }

    /** Overwrites the raw edge. */
    private AffineForm affineRemap(AffineBox box, AffineForm raw) {
        float shallow = controlPoints.shallowOcean, inland = controlPoints.inland;
        if (raw.hi() <= shallow || raw.lo() >= inland) return raw;
        var work = box.work();
        var cliff = AffineNoise.of(cliffNoise, box, 0, work.form());
        if (!cliff.finite()) return raw.unknown();
        if (cliff.lo() == 1 && cliff.hi() == 1 && (!continuousCoast || inland <= 2 * shallow)) return raw;
        AffineForm d = work.form(), mid = work.form();
        if (continuousCoast) {
            d.set(raw).clamp(shallow, inland);
            var first = affineCliff(d, cliff, inland, work, work.form());
            var nativeEdge = affineCliff(first, cliff, inland, work, mid);
            var offset = d.minus(shallow);
            float range = inland - shallow;
            var weight = affineLerp(cliff, work.form().point(1), work.form().set(offset).divide(range), work);
            var shore = offset.times(weight).plus(shallow);
            var join = nativeEdge.max(shore.min(work.form().point(shallow + range * 0.25F)));
            return affineTails(raw, join, shallow, inland);
        }

        // The second legacy pass tests the first pass's result, including its bay.
        var input = raw;
        var bay = work.form();
        boolean bayKnown = false;
        for (int pass = 0; pass < 2; pass++) {
            if (input.hi() <= shallow || input.lo() >= inland) return input;
            affineCliff(d.set(input).clamp(shallow, inland), cliff, inland, work, mid);
            if (!mid.finite()) return raw.unknown();
            if (mid.lo() < shallow) {
                if (!bayKnown) {
                    AffineNoise.of(this.bayNoise, box, 0, bay).times(shallow);
                    if (!bay.finite()) return raw.unknown();
                    bayKnown = true;
                }
                float top = mid.hi();
                mid.set(bay);
                if (!(top < shallow)) mid.hull(shallow, top);
            }
            affineTails(input, mid, shallow, inland);
        }
        return input;
    }

    /** Overwrites the input with the remapped middle and the parts of the input outside it. */
    private static AffineForm affineTails(AffineForm input, AffineForm mid, float shallow, float inland) {
        if (!mid.finite()) return input.unknown();
        float lo = input.lo(), hi = input.hi();
        input.set(mid);
        if (lo <= shallow) input.hull(lo, shallow);
        if (hi >= inland) input.hull(inland, hi);
        return input;
    }

    private static AffineForm affineCliff(AffineForm d, AffineForm cliff, float inland, AffineWork work, AffineForm out) {
        long mark = work.mark();
        affineLerp(out.set(d).times(cliff), d, work.form().set(d).divide(inland), work);
        work.release(mark);
        return out;
    }

    /** Overwrites a and t. */
    private static AffineForm affineLerp(AffineForm a, AffineForm b, AffineForm t, AffineWork work) {
        // A rounded first pass may slightly overshoot inland. Keep that extrapolation.
        if (t.lo() >= 0 && t.hi() <= 1) return a.blend(b, t, work);
        long mark = work.mark();
        t.times(work.form().set(b).minus(a));
        work.release(mark);
        return a.plus(t);
    }

    private record WarpSource(Domain domain, Perlin2 x, Perlin2 z, float strength) {}

    @Override
    public long getNearestCenter(float x, float z) {
        try (Resource<Cell> resource = Cell.getResource()) {
            Cell cell = resource.get();
            this.apply(cell, x, z);
            return PosUtil.pack(cell.continentX, cell.continentZ);
        }
    }
    
    @Override
    public Rivermap getRivermap(int x, int z) {
        return this.riverCache.getRivers(x, z);
    }
    
    @Override
    protected boolean isSkippedCenter(int centerX, int centerZ) {
        int xi = NoiseUtil.floor(centerX * this.frequency);
        int yi = NoiseUtil.floor(centerZ * this.frequency);
        int radius = (int)Math.ceil(Math.abs(this.jitter)) + 1;
        for (int cy = yi - radius; cy <= yi + radius; ++cy) {
            for (int cx = xi - radius; cx <= xi + radius; ++cx) {
                if (this.isCenterOf(cx, cy, centerX, centerZ)) {
                    return this.shouldSkip(cx, cy);
                }
            }
        }
        return false;
    }

    // The centre of a cell depends on the cell alone, with the same arithmetic as in apply, so the cell can be found from its centre.
    private boolean isCenterOf(int cellX, int cellY, int centerX, int centerZ) {
        Vec2f vec = NoiseUtil.cell(this.seed, cellX, cellY);
        float cellPointX = cellX + vec.x() * this.jitter;
        float cellPointY = cellY + vec.y() * this.jitter;
        float sumX = 0.0F;
        float sumY = 0.0F;
        for (int cy = cellY - 1; cy <= cellY + 1; ++cy) {
            for (int cx = cellX - 1; cx <= cellX + 1; ++cx) {
                if (cx != cellX || cy != cellY) {
                    Vec2f neighbour = NoiseUtil.cell(this.seed, cx, cy);
                    sumX += cx + neighbour.x() * this.jitter;
                    sumY += cy + neighbour.y() * this.jitter;
                }
            }
        }
        return this.getCorrectedContinentCenter(cellPointX, sumX / 8.0F) == centerX && this.getCorrectedContinentCenter(cellPointY, sumY / 8.0F) == centerZ;
    }

    protected Domain createWarp(Seed seed, int tectonicScale, WorldSettings.Continent continent) {
        int warpScale = NoiseUtil.round(tectonicScale * 0.225F);
        float strength = NoiseUtil.round(tectonicScale * 0.33F);
        Noise x = Noises.perlin2(seed.next(), warpScale, continent.continentNoiseOctaves,
            continent.continentNoiseLacunarity, continent.continentNoiseGain);
        Noise z = Noises.perlin2(seed.next(), warpScale, continent.continentNoiseOctaves,
            continent.continentNoiseLacunarity, continent.continentNoiseGain);
        Noise axisX = NoiseGraph.bind(x, this.rules, 1.0F);
        Noise axisZ = NoiseGraph.bind(z, this.rules, 1.0F);
        Domain domain = Domains.domain(axisX, axisZ, Noises.constant(strength));
        if (this.recordContinentCell && axisX == x && axisZ == z && x instanceof Perlin2 px && z instanceof Perlin2 pz) {
            coastWarp = new WarpSource(domain, px, pz, strength);
        }
        return domain;
    }
    
    protected float getDistanceValue(float x, float y, int cellX, int cellY, float distance) {
        return this.remapCoast(x, y, this.getUnshapedDistanceValue(cellX, cellY, distance));
    }

    private float getUnshapedDistanceValue(int cellX, int cellY, float distance) {
        float varied = this.getVariedDistanceValue(cellX, cellY, distance);
        return NoiseUtil.map(NoiseUtil.sqrt(varied), 0.05F, 0.25F, 0.2F);
    }

    /** getUnshapedDistanceValue of the squared distances at places from to to - 1. */
    void unshapedEdges(int cellX, int cellY, float[] squared, int from, int to, float[] out) {
        // Every distance is multiplied by the same modifier, which is the varied distance of 1.
        LaneMath.shares(squared, from, to, this.getVariedDistanceValue(cellX, cellY, 1.0F), 0.05F, 0.25F, 0.2F, out);
    }

    float centreX(int cellX, int cellY) {
        return cellX + NoiseUtil.cell(this.seed, cellX, cellY).x() * this.jitter;
    }

    float centreZ(int cellX, int cellY) {
        return cellY + NoiseUtil.cell(this.seed, cellX, cellY).y() * this.jitter;
    }

    private float remapCoast(float x, float y, float distance) {
        return this.isRemapped(distance) ? this.remapCoast(x, y, distance, this.cliffNoise.compute(x, y, 0)) : distance;
    }

    /** Outside this band no pass of the remap changes a distance. */
    boolean isRemapped(float distance) {
        return distance > this.controlPoints.shallowOcean && distance < this.controlPoints.inland;
    }

    /** The remap of a distance in the band, with the cliff noise of the position. */
    float remapCoast(float x, float y, float distance, float cliff) {
        // Land and island relief retain the accepted D207 ramp. The wet shelf reads the unshaped coordinate.
        if (this.continuousCoast) {
            return this.getContinuousCoastalDistanceValue(distance, cliff);
        }
        distance = this.getCoastalDistanceValue(x, y, distance, cliff);
        return this.isRemapped(distance) ? this.getCoastalDistanceValue(x, y, distance, cliff) : distance;
    }
    
    protected float getVariedDistanceValue(int cellX, int cellY, float distance) {
        if (this.variance > 0.0f && !this.isDefaultContinent(cellX, cellY)) {
            float sizeValue = AbstractContinent.getCellValue(this.varianceSeed, cellX, cellY);
            float sizeModifier = NoiseUtil.map(sizeValue, 0.0f, this.variance, this.variance);
            distance *= sizeModifier;
        }
        return distance;
    }
    
    private float getContinuousCoastalDistanceValue(float distance, float cliff) {
        float shallow = this.controlPoints.shallowOcean;
        float inland = this.controlPoints.inland;
        float nativeCoast = this.cliffDistance(this.cliffDistance(distance, cliff), cliff);
        float offset = distance - shallow;
        float range = inland - shallow;
        float shore = shallow + offset * NoiseUtil.lerp(cliff, 1.0F, offset / range);
        // Recover the drowned shore with a fraction of the inland relief. Above the
        // join, the original two passes retain the native land interpolation.
        float joinEnd = shallow + range * 0.25F;
        return Math.max(nativeCoast, Math.min(shore, joinEnd));
    }

    private float cliffDistance(float distance, float cliff) {
        return NoiseUtil.lerp(distance * cliff, distance, distance / this.controlPoints.inland);
    }

    private float getCoastalDistanceValue(float x, float y, float distance, float cliff) {
        distance = this.cliffDistance(distance, cliff);
        if (distance < this.controlPoints.shallowOcean) {
            distance = this.controlPoints.shallowOcean * this.bayNoise.compute(x, y, 0);
        }
        return distance;
    }
    
    protected int getCorrectedContinentCenter(float point, float average) {
        point = NoiseUtil.lerp(point, average, 0.35f) / this.frequency;
        return (int)point;
    }
    
    protected static float midPoint(float a, float b) {
        return (a + b) * 0.5F;
    }
    
    protected static float getDistance(float x, float y, float ax, float ay, float bx, float by) {
        float mx = midPoint(ax, bx);
        float my = midPoint(ay, by);
        float dx = bx - ax;
        float dy = by - ay;
        float nx = -dy;
        float ny = dx;
        return getDistance2Line(x, y, mx, my, mx + nx, my + ny);
    }
    
    protected static float getDistance2Line(float x, float y, float ax, float ay, float bx, float by) {
        float dx = bx - ax;
        float dy = by - ay;
        float v = (x - ax) * dx + (y - ay) * dy;
        v /= dx * dx + dy * dy;
        float ox = ax + dx * v;
        float oy = ay + dy * v;
        return Line.distSq(x, y, ox, oy);
    }
}
