package raccoonman.reterraforged.world.worldgen.cell.terrain.region;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.RegionConfig;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil.Vec2f;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;	

public class RegionModule implements CellPopulator {
    private int seed;
    private float frequency;
    private float edgeMin;
    private float edgeMax;
    private float edgeRange;
    private Domain warp;
    
    public RegionModule(RegionConfig regionConfig) {
        this.seed = regionConfig.seed() + 7;
        this.edgeMin = 0.0F;
        this.edgeMax = 0.5F;
        this.edgeRange = this.edgeMax - this.edgeMin;
        this.frequency = 1.0F / regionConfig.scale();
        this.warp = Domains.domain(regionConfig.warpX(), regionConfig.warpZ(), Noises.constant(regionConfig.warpStrength()));
    }
    
    @Override
    public void apply(Cell cell, float x, float z) {
        this.apply(cell, x, z, null);
    }

    void apply(Cell cell, float x, float z, RegionCrossFade.Sample sample) {
        float ox = this.warp.getOffsetX(x, z, 0);
        float oz = this.warp.getOffsetZ(x, z, 0);
        float px = x + ox;
        float py = z + oz;
        px *= this.frequency;
        py *= this.frequency;
        int xi = NoiseUtil.floor(px);
        int yi = NoiseUtil.floor(py);
        if (sample != null) {
            this.locateForBlend(cell, px, py, xi, yi, sample);
            return;
        }

        int cellX = 0;
        int cellY = 0;
        float edgeDistance = Float.MAX_VALUE;
        float edgeDistance2 = Float.MAX_VALUE;
        for (int dy = -1; dy <= 1; ++dy) {
            for (int dx = -1; dx <= 1; ++dx) {
                int cx = xi + dx;
                int cy = yi + dy;
                float distance = this.distanceTo(px, py, cx, cy);
                if (distance < edgeDistance) {
                    edgeDistance2 = edgeDistance;
                    edgeDistance = distance;
                    cellX = cx;
                    cellY = cy;
                }
                else if (distance < edgeDistance2) {
                    edgeDistance2 = distance;
                }
            }
        }
        this.applySite(cell, cellX, cellY);
        cell.terrainRegionEdge = this.edgeValue(edgeDistance, edgeDistance2);
    }

    private void locateForBlend(Cell cell, float px, float pz, int xi, int zi, RegionCrossFade.Sample sample) {
        if (!sample.innerSitesReady || sample.xi != xi || sample.zi != zi) {
            sample.xi = xi;
            sample.zi = zi;
            for (int row = 1; row < RegionCrossFade.Sample.GRID - 1; ++row) {
                for (int column = 1; column < RegionCrossFade.Sample.GRID - 1; ++column) {
                    this.prepareSite(sample, row, column);
                }
            }
            sample.innerSitesReady = true;
            sample.outerSitesReady = false;
        }

        float closest = Float.MAX_VALUE;
        float second = Float.MAX_VALUE;
        int nearest = -1;
        for (int row = 1; row < RegionCrossFade.Sample.GRID - 1; ++row) {
            for (int column = 1; column < RegionCrossFade.Sample.GRID - 1; ++column) {
                int index = RegionCrossFade.Sample.index(row, column);
                float distance = sample.measure(index, px, pz);
                if (distance < closest) {
                    second = closest;
                    closest = distance;
                    nearest = index;
                }
                else if (distance < second) {
                    second = distance;
                }
            }
        }

        if (nearest < 0) {
            this.applySite(cell, 0, 0);
        } else {
            sample.applySite(cell, nearest);
        }
        cell.terrainRegionEdge = this.edgeValue(closest, second);
        sample.set(cell, px, pz, nearest, closest, second);
    }

    void prepareOuterSites(RegionCrossFade.Sample sample) {
        if (!sample.outerSitesReady) {
            int last = RegionCrossFade.Sample.GRID - 1;
            for (int offset = 0; offset <= last; ++offset) {
                this.prepareSite(sample, 0, offset);
                this.prepareSite(sample, last, offset);
            }
            for (int row = 1; row < last; ++row) {
                this.prepareSite(sample, row, 0);
                this.prepareSite(sample, row, last);
            }
            sample.outerSitesReady = true;
        }
    }

    private void prepareSite(RegionCrossFade.Sample sample, int row, int column) {
        int cellX = sample.xi + (column - RegionCrossFade.Sample.CENTER);
        int cellZ = sample.zi + (row - RegionCrossFade.Sample.CENTER);
        Vec2f vec = NoiseUtil.cell(this.seed, cellX, cellZ);
        float siteX = cellX + vec.x() * 0.7F;
        float siteZ = cellZ + vec.y() * 0.7F;
        sample.putSite(RegionCrossFade.Sample.index(row, column), siteX, siteZ,
                this.cellValue(this.seed, cellX, cellZ), siteX / this.frequency, siteZ / this.frequency);
    }

    float distanceTo(float px, float py, int cellX, int cellY) {
        Vec2f vec = NoiseUtil.cell(this.seed, cellX, cellY);
        float vecX = cellX + vec.x() * 0.7F;
        float vecY = cellY + vec.y() * 0.7F;
        return DistanceFunction.NATURAL.apply(vecX - px, vecY - py);
    }

    void applySite(Cell cell, int cellX, int cellY) {
        cell.terrainRegionId = this.cellValue(this.seed, cellX, cellY);
        Vec2f winningVec = NoiseUtil.cell(this.seed, cellX, cellY);
        cell.terrainRegionCenterX = (cellX + winningVec.x() * 0.7F) / this.frequency;
        cell.terrainRegionCenterZ = (cellY + winningVec.y() * 0.7F) / this.frequency;
    }
    
    private float cellValue(int seed, int cellX, int cellY) {
        float value = NoiseUtil.valCoord2D(seed, cellX, cellY);
        return NoiseUtil.map(value, -1.0F, 1.0F, 2.0F);
    }
    
    private float edgeValue(float distance, float distance2) {
        EdgeFunction edge = EdgeFunction.DISTANCE_2_DIV;
        float value = edge.apply(distance, distance2);
        float edgeValue = 1.0F - NoiseUtil.map(value, edge.min(), edge.max(), edge.range());
        edgeValue = NoiseUtil.pow(edgeValue, 1.5F);
        if (edgeValue < this.edgeMin) {
            return 0.0F;
        }
        if (edgeValue > this.edgeMax) {
            return 1.0F;
        }
        return (edgeValue - this.edgeMin) / this.edgeRange;
    }
}
