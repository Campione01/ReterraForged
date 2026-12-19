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
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.noise.module.Line;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.noise.module.Perlin2;
import raccoonman.reterraforged.world.worldgen.noise.module.RAA2D;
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
    private WarpSource coastWarp;

    public AdvancedContinentGenerator(Seed seed, GeneratorContext context) {
        super(seed, context);
        WorldSettings settings = context.preset.world();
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

    /** Certifies the open ocean branch before either bay remap can run. */
    public boolean belowDeepOcean(NoiseRange.Box blocks) {
        return belowShelf(blocks, this.controlPoints.deepOcean);
    }

    /** All native remaps leave an unshaped edge below shallowOcean intact. */
    public boolean belowShelf(NoiseRange.Box blocks, float threshold) {
        return threshold > 0 && threshold <= this.controlPoints.shallowOcean
            && this.controlPoints.inland > this.controlPoints.shallowOcean && this.controlPoints.coast >= this.controlPoints.shallowOcean
            && edgeLimit(blocks, threshold, false) < threshold;
    }

    public boolean aboveInland(NoiseRange.Box blocks, float threshold) {
        return threshold >= this.controlPoints.inland && lowerCoastEdge(blocks, threshold) > threshold;
    }

    /** A finite result encloses the remapped edge from below on the entire native rectangle. */
    public float lowerCoastEdge(NoiseRange.Box blocks, float threshold) {
        return threshold >= this.controlPoints.shallowOcean ? edgeLimit(blocks, threshold, true) : Float.NaN;
    }

    private float edgeLimit(NoiseRange.Box blocks, float threshold, boolean land) {
        if (getClass() != AdvancedContinentGenerator.class || !Float.isFinite(this.jitter)) return Float.NaN;
        float corner = getEdgeValue(blocks.x().lo(), blocks.z().lo());
        if (land ? !(corner > threshold) : !(corner < threshold)) return Float.NaN;
        var warped = Domains.warpedBounds(this.warp, blocks, 0);
        if (warped == null) return Float.NaN;
        var box = warped.scale(this.frequency);
        if (!box.within(1 << 20)) return Float.NaN;
        int x0 = NoiseUtil.floor(box.x().lo()), x1 = NoiseUtil.floor(box.x().hi());
        int z0 = NoiseUtil.floor(box.z().lo()), z1 = NoiseUtil.floor(box.z().hi());
        if (x1 - x0 > 2 || z1 - z0 > 2) return Float.NaN;
        float limit = land ? Float.POSITIVE_INFINITY : 0;
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                // Negative integral coordinates use the lower cell in NoiseUtil.floor. Closed
                // intersections include either side of every tie while keeping the actual stencil.
                var piece = x0 == x1 && z0 == z1 ? box : new NoiseRange.Box(
                    box.x().intersect(new NoiseRange(x, x + 1)), box.z().intersect(new NoiseRange(z, z + 1)));
                float edge = edgeLimit(piece, x, z, threshold, land);
                if (!Float.isFinite(edge)) return Float.NaN;
                limit = land ? Math.min(limit, edge) : Math.max(limit, edge);
            }
        }
        return limit;
    }

    private float edgeLimit(NoiseRange.Box box, int cellX, int cellZ, float threshold, boolean land) {
        float bestUpper = Float.POSITIVE_INFINITY;
        for (int z = cellZ - 1; z <= cellZ + 1; z++) {
            for (int x = cellX - 1; x <= cellX + 1; x++) bestUpper = Math.min(bestUpper, centreDistance(box, x, z).hi());
        }
        if (!Float.isFinite(bestUpper) || bestUpper >= Float.MAX_VALUE) return Float.NaN;
        float limit = land ? Float.POSITIVE_INFINITY : 0;
        for (int z = cellZ - 1; z <= cellZ + 1; z++) {
            for (int x = cellX - 1; x <= cellX + 1; x++) {
                if (centreDistance(box, x, z).lo() > bestUpper) continue;
                if (this.shouldSkip(x, z)) {
                    if (land) return Float.NaN;
                    continue;
                }
                float raw = this.getUnshapedDistanceValue(x, z, bisectorBound(box, x, z, land));
                float edge = land ? lowerRemap(box, raw, threshold) : raw;
                if (land ? !(edge > threshold) : !(edge < threshold)) return Float.NaN;
                limit = land ? Math.min(limit, edge) : Math.max(limit, edge);
            }
        }
        return limit;
    }

    private float lowerRemap(NoiseRange.Box box, float low, float threshold) {
        float shallow = this.controlPoints.shallowOcean, inland = this.controlPoints.inland;
        if (low >= inland) return low;
        if (!(low > threshold && shallow >= 0 && inland > shallow && inland <= 1)) return Float.NaN;
        var cliff = NoiseRange.bound(this.cliffNoise, box, 0);
        if (!cliff.finite() || cliff.lo() < 0 || cliff.hi() > 1) return Float.NaN;
        // A saturated cliff is an exact identity, including both float subtractions in the two lerps.
        if (cliff.lo() == 1) return low;
        var distance = new NoiseRange(low, inland);
        float legacyLow = inland;
        for (int pass = 0; pass < 2; pass++) {
            var alpha = distance.divide(inland).clamp(0, 1);
            // A rounded first lerp could just exceed inland. In the second pass, replacing any
            // alpha > 1 by 1 preserves a lower bound because distance - distance*cliff >= 0.
            distance = distance.times(cliff).blend(distance, alpha);
            if (!distance.finite()) return Float.NaN;
            legacyLow = Math.min(legacyLow, distance.lo());
            if (!this.continuousCoast && !(legacyLow > threshold)) return Float.NaN;
        }
        if (!this.continuousCoast) return legacyLow;
        // Both passes run in continuous-coast mode. Its additional joined shore can only lift the edge.
        var offset = new NoiseRange(low, inland).minus(NoiseRange.point(shallow));
        var weight = cliff.blend(NoiseRange.point(1), offset.divide(inland - shallow));
        float shore = shallow + offset.times(weight).lo();
        float joined = Math.min(shore, shallow + (inland - shallow) * 0.25F);
        return Math.min(inland, Math.max(distance.lo(), joined));
    }

    private NoiseRange centreDistance(NoiseRange.Box box, int x, int z) {
        var v = NoiseUtil.cell(this.seed, x, z);
        return box.x().minus(NoiseRange.point(x + v.x() * this.jitter)).square()
            .plus(box.z().minus(NoiseRange.point(z + v.y() * this.jitter)).square());
    }

    private float bisectorBound(NoiseRange.Box box, int x, int z, boolean lowerBound) {
        var v = NoiseUtil.cell(this.seed, x, z);
        float ax = x + v.x() * this.jitter, az = z + v.y() * this.jitter;
        float nearest = Float.MAX_VALUE;
        for (int j = z - 1; j <= z + 1; j++) {
            for (int i = x - 1; i <= x + 1; i++) {
                if (i == x && j == z) continue;
                var w = NoiseUtil.cell(this.seed, i, j);
                float bx = i + w.x() * this.jitter, bz = j + w.y() * this.jitter;
                float mx = midPoint(ax, bx), mz = midPoint(az, bz);
                // Match the intermediate float additions in getDistance and getDistance2Line.
                float dx = (mx + -(bz - az)) - mx, dz = (mz + (bx - ax)) - mz;
                var along = box.x().minus(NoiseRange.point(mx)).times(dx)
                    .plus(box.z().minus(NoiseRange.point(mz)).times(dz)).divide(dx * dx + dz * dz);
                var ox = NoiseRange.point(mx).plus(along.times(dx));
                var oz = NoiseRange.point(mz).plus(along.times(dz));
                var distance = box.x().minus(ox).square().plus(box.z().minus(oz).square());
                if (distance.finite()) nearest = Math.min(nearest, lowerBound ? distance.lo() : distance.hi());
                else if (lowerBound) return 0;
            }
        }
        return nearest;
    }
    
    /** Final edge for reset cells, retaining the square's two shared block coordinates. */
    public RAA2D affineCoast(RAA2D.Box blocks, RAA2D.Spectrum spectrum) {
        if (getClass() != AdvancedContinentGenerator.class || blocks == null || !blocks.within(1 << 23)
                || !(Math.abs(jitter) <= 1 && frequency > 0 && Float.isFinite(frequency))
                || !Float.isFinite(variance) || !(controlPoints.shallowOcean >= 0
                && controlPoints.inland > controlPoints.shallowOcean && controlPoints.inland <= 1)) {
            return RAA2D.UNKNOWN;
        }
        // createWarp builds both Perlin2 axes with identical octave parameters. Share their
        // coordinates only for that exact domain, and evaluate every octave of both axes.
        RAA2D.Box warped;
        var source = this.coastWarp;
        if (source != null && source.domain() == this.warp) {
            var axis = source.x();
            if (axis.interpolation() != Interpolation.CURVE3 || axis.octaves() < 1 || axis.octaves() > 16
                    || !(axis.max() > axis.min()) || !Float.isFinite(axis.max() - axis.min())
                    || !Float.isFinite(axis.lacunarity()) || !(Math.abs(axis.gain()) <= 16)) {
                return RAA2D.UNKNOWN;
            }
            spectrum.begin(blocks, axis, source.z(), source.strength());
            warped = spectrum.extend(axis.octaves());
        } else {
            warped = RAA2D.warp(this.warp, blocks, 0);
        }
        var box = warped.scale(frequency);
        if (!box.within(1 << 20)) return RAA2D.UNKNOWN;
        int x0 = NoiseUtil.floor(box.x().lo()), x1 = NoiseUtil.floor(box.x().hi());
        int z0 = NoiseUtil.floor(box.z().lo()), z1 = NoiseUtil.floor(box.z().hi());
        if (x1 - x0 > 2 || z1 - z0 > 2) return RAA2D.UNKNOWN;

        // Use every native stencil at seams, including negative integer endpoints. Keeping
        // the full affine box for each stencil avoids reparameterizing the shared variables.
        // Their union fits a 5x5 mask and each possible winner needs its bisectors only once.
        int winners = 0;
        for (int z = z0; z <= z1; z++)
            for (int x = x0; x <= x1; x++)
                winners |= affineWinners(box.x(), box.z(), x, z) << (5 * (z - z0) + x - x0);
        RAA2D raw = null;
        for (; winners != 0; winners &= winners - 1) {
            int bit = Integer.numberOfTrailingZeros(winners);
            int x = x0 - 1 + bit % 5, z = z0 - 1 + bit / 5;
            // A skipped cell stays at zero, which the remap also fixes.
            var part = shouldSkip(x, z) ? RAA2D.point(0) : affineBisectors(box.x(), box.z(), x, z);
            if (!part.finite()) return RAA2D.UNKNOWN;
            raw = raw == null ? part : raw.hull(part);
        }
        return raw == null ? RAA2D.UNKNOWN : affineRemap(box, raw);
    }

    private int affineWinners(RAA2D x, RAA2D z, int cx, int cz) {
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

    private RAA2D affineBisectors(RAA2D x, RAA2D z, int cx, int cz) {
        float factor = getVariedDistanceValue(cx, cz, 1);
        if (!(factor >= 0 && factor <= 1)) return RAA2D.UNKNOWN;
        if (factor == 0) return RAA2D.point(0);
        double scale = Math.sqrt(factor);
        var a = NoiseUtil.cell(seed, cx, cz);
        float ax = cx + a.x() * jitter, az = cz + a.y() * jitter;
        double spread = Math.abs((double) x.u()) + Math.abs((double) x.v()) + x.r()
            + Math.abs((double) z.u()) + Math.abs((double) z.v()) + z.r();
        double lower = Double.POSITIVE_INFINITY, upper = Double.POSITIVE_INFINITY;
        RAA2D nearest = null;
        for (int j = cz - 1; j <= cz + 1; j++) {
            for (int i = cx - 1; i <= cx + 1; i++) {
                if (i == cx && j == cz) continue;
                var b = NoiseUtil.cell(seed, i, j);
                float bx = i + b.x() * jitter, bz = j + b.y() * jitter;
                float mx = midPoint(ax, bx), mz = midPoint(az, bz);
                // The actual line includes both rounded additions in getDistance.
                float dx = (mx + -(bz - az)) - mx, dz = (mz + (bx - ax)) - mz;
                double len2 = (double) dx * dx + (double) dz * dz;
                if (!(len2 >= 0x1p-20 && len2 <= 64)) return RAA2D.UNKNOWN;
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
                if (hi <= 0.05F) return RAA2D.point(0);
                if (lo > upper) continue;
                var line = RAA2D.fit(c, u, v, r).abs();
                nearest = nearest == null || hi < lower ? line : nearest.min(line);
                lower = Math.min(lower, lo);
                upper = Math.min(upper, hi);
            }
        }
        if (nearest == null || !nearest.finite()) return RAA2D.UNKNOWN;
        return lower >= 0.25F ? RAA2D.point(1) : nearest.map(0.05F, 0.25F, 0.2F);
    }

    private RAA2D affineRemap(RAA2D.Box box, RAA2D raw) {
        float shallow = controlPoints.shallowOcean, inland = controlPoints.inland;
        if (raw.hi() <= shallow || raw.lo() >= inland) return raw;
        var cliff = RAA2D.bound(cliffNoise, box, 0);
        if (!cliff.finite()) return RAA2D.UNKNOWN;
        if (cliff.lo() == 1 && cliff.hi() == 1 && (!continuousCoast || inland <= 2 * shallow)) return raw;
        if (continuousCoast) {
            var d = raw.clamp(shallow, inland);
            var nativeEdge = affineCliff(affineCliff(d, cliff, inland), cliff, inland);
            var offset = d.minus(RAA2D.point(shallow));
            float range = inland - shallow;
            var weight = affineLerp(cliff, RAA2D.point(1), offset.divide(range));
            var shore = RAA2D.point(shallow).plus(offset.times(weight));
            var join = nativeEdge.max(shore.min(RAA2D.point(shallow + range * 0.25F)));
            return affineTails(raw, join, shallow, inland);
        }

        // The second legacy pass tests the first pass's result, including its bay.
        RAA2D input = raw, bay = null;
        for (int pass = 0; pass < 2; pass++) {
            if (input.hi() <= shallow || input.lo() >= inland) return input;
            var mid = affineCliff(input.clamp(shallow, inland), cliff, inland);
            if (!mid.finite()) return RAA2D.UNKNOWN;
            if (mid.lo() < shallow) {
                if (bay == null) {
                    bay = RAA2D.bound(this.bayNoise, box, 0).times(shallow);
                    if (!bay.finite()) return RAA2D.UNKNOWN;
                }
                mid = mid.hi() < shallow ? bay : bay.hull(new RAA2D(shallow, mid.hi()));
            }
            input = affineTails(input, mid, shallow, inland);
        }
        return input;
    }

    private static RAA2D affineTails(RAA2D input, RAA2D mid, float shallow, float inland) {
        if (!mid.finite()) return RAA2D.UNKNOWN;
        if (input.lo() <= shallow) mid = mid.hull(new RAA2D(input.lo(), shallow));
        if (input.hi() >= inland) mid = mid.hull(new RAA2D(inland, input.hi()));
        return mid;
    }

    private static RAA2D affineCliff(RAA2D d, RAA2D cliff, float inland) {
        return affineLerp(d.times(cliff), d, d.divide(inland));
    }

    private static RAA2D affineLerp(RAA2D a, RAA2D b, RAA2D t) {
        // A rounded first pass may slightly overshoot inland. Keep that extrapolation.
        return t.lo() >= 0 && t.hi() <= 1 ? a.blend(b, t) : a.plus(t.times(b.minus(a)));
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
        Domain domain = Domains.domain(x, z, Noises.constant(strength));
        if (this.recordContinentCell && x instanceof Perlin2 px && z instanceof Perlin2 pz) {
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

    private float remapCoast(float x, float y, float distance) {
        // Land and island relief retain the accepted D207 ramp. The wet shelf reads the unshaped coordinate.
        if (this.continuousCoast) {
            return this.getContinuousCoastalDistanceValue(x, y, distance);
        }
        distance = this.getCoastalDistanceValue(x, y, distance);
        if (distance < this.controlPoints.inland && distance >= this.controlPoints.shallowOcean) {
            distance = this.getCoastalDistanceValue(x, y, distance);
        }
        return distance;
    }
    
    protected float getVariedDistanceValue(int cellX, int cellY, float distance) {
        if (this.variance > 0.0f && !this.isDefaultContinent(cellX, cellY)) {
            float sizeValue = AbstractContinent.getCellValue(this.varianceSeed, cellX, cellY);
            float sizeModifier = NoiseUtil.map(sizeValue, 0.0f, this.variance, this.variance);
            distance *= sizeModifier;
        }
        return distance;
    }
    
    private float getContinuousCoastalDistanceValue(float x, float y, float distance) {
        float shallow = this.controlPoints.shallowOcean;
        float inland = this.controlPoints.inland;
        if (distance <= shallow || distance >= inland) {
            return distance;
        }
        float cliff = this.cliffNoise.compute(x, y, 0);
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

    protected float getCoastalDistanceValue(float x, float y, float distance) {
        if (distance > this.controlPoints.shallowOcean && distance < this.controlPoints.inland) {
            float alpha = distance / this.controlPoints.inland;
            float cliff = this.cliffNoise.compute(x, y, 0);
            distance = NoiseUtil.lerp(distance * cliff, distance, alpha);
            if (distance < this.controlPoints.shallowOcean) {
                distance = this.controlPoints.shallowOcean * this.bayNoise.compute(x, y, 0);
            }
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
