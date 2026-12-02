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
import raccoonman.reterraforged.world.worldgen.noise.module.Line;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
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
    
    @Override
    public void apply(Cell cell, float x, float y) {
        float wx = this.warp.getX(x, y, 0);
        float wy = this.warp.getZ(x, y, 0);
        x = wx * this.frequency;
        y = wy * this.frequency;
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
        return Domains.domain(
        	Noises.perlin2(seed.next(), warpScale, continent.continentNoiseOctaves, continent.continentNoiseLacunarity, continent.continentNoiseGain), 
        	Noises.perlin2(seed.next(), warpScale, continent.continentNoiseOctaves, continent.continentNoiseLacunarity, continent.continentNoiseGain), 
        	Noises.constant(strength)
        );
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
