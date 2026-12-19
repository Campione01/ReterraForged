package raccoonman.reterraforged.world.worldgen.cell.terrain.region;

import java.util.function.Function;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.RegionConfig;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil.Vec2f;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;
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
    
    public Domain censusWarp() { return this.warp; }
    public float censusFrequency() { return this.frequency; }
    public int censusSeed() { return this.seed; }
    public float censusEdge(float closest, float second) { return this.edgeValue(closest, second); }
    public float censusIdentity(int x, int z) { return this.cellValue(this.seed, x, z); }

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

    public record Heights(NoiseRange selected, NoiseRange edge) {}

    /** Enclose both nearest-site order statistics and retain each site that can actually win. */
    public Heights heightBounds(NoiseRange.Box blocks, RegionSelector selector, Function<CellPopulator, NoiseRange> heights) {
        var warped = Domains.warpedBounds(this.warp, blocks, 0);
        if (warped == null) return null;
        var box = warped.scale(this.frequency);
        if (!box.within(1 << 20)) return null;
        int x0 = NoiseUtil.floor(box.x().lo()), x1 = NoiseUtil.floor(box.x().hi());
        int z0 = NoiseUtil.floor(box.z().lo()), z1 = NoiseUtil.floor(box.z().hi());
        if (x0 == x1 && z0 == z1) return heightBounds(box, x0, z0, selector, heights);
        if (x1 - x0 > 2 || z1 - z0 > 2) return null;
        Heights all = null;
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                var piece = new NoiseRange.Box(box.x().intersect(new NoiseRange(x, x + 1)),
                    box.z().intersect(new NoiseRange(z, z + 1)));
                var sites = heightBounds(piece, x, z, selector, heights);
                if (sites == null) return null;
                all = all == null ? sites : new Heights(all.selected.hull(sites.selected), all.edge.hull(sites.edge));
            }
        }
        return all;
    }

    private Heights heightBounds(NoiseRange.Box box, int x0, int z0, RegionSelector selector, Function<CellPopulator, NoiseRange> heights) {
        float firstLow = Float.MAX_VALUE, secondLow = Float.MAX_VALUE;
        float firstHigh = Float.MAX_VALUE, secondHigh = Float.MAX_VALUE;
        var distances = new NoiseRange[9];
        for (int i = 0; i < distances.length; i++) {
            int x = x0 - 1 + i % 3, z = z0 - 1 + i / 3;
            Vec2f v = NoiseUtil.cell(this.seed, x, z);
            var dx = NoiseRange.point(x + v.x() * 0.7F).minus(box.x());
            var dz = NoiseRange.point(z + v.y() * 0.7F).minus(box.z());
            var distance = absolute(dx).plus(absolute(dz)).plus(dx.square().plus(dz.square()));
            distances[i] = distance;
            secondLow = Math.min(secondLow, Math.max(firstLow, distance.lo()));
            firstLow = Math.min(firstLow, distance.lo());
            secondHigh = Math.min(secondHigh, Math.max(firstHigh, distance.hi()));
            firstHigh = Math.min(firstHigh, distance.hi());
        }
        if (!(secondLow > 0)) return null;
        NoiseRange selected = null;
        for (int i = 0; i < distances.length; i++) {
            if (distances[i].lo() > firstHigh) continue;
            float id = this.cellValue(this.seed, x0 - 1 + i % 3, z0 - 1 + i / 3);
            var site = heights.apply(selector.get(id));
            selected = selected == null ? site : selected.hull(site);
        }
        return new Heights(selected, new NoiseRange(this.edgeValue(firstHigh, secondLow), this.edgeValue(firstLow, secondHigh)));
    }

    private static NoiseRange absolute(NoiseRange a) {
        return new NoiseRange(a.lo() <= 0 && a.hi() >= 0 ? 0 : Math.min(Math.abs(a.lo()), Math.abs(a.hi())),
            Math.max(Math.abs(a.lo()), Math.abs(a.hi())));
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
