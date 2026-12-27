package raccoonman.reterraforged.world.worldgen.cell.terrain.region;

import java.util.function.ToLongFunction;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.RegionConfig;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil.Vec2f;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.module.LaneCells;
import raccoonman.reterraforged.world.worldgen.noise.module.LaneMath;
import raccoonman.reterraforged.world.worldgen.noise.module.NearestSites;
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
        if (sample != null) {
            this.locateForBlend(cell, px, py, sample);
            return;
        }

        int xi = NoiseUtil.floor(px);
        int yi = NoiseUtil.floor(py);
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

    /**
     * What apply writes, for the lanes of a batch whose positions the warp has already moved. Lane i belongs to
     * cells[index[i]]. The positions are scaled in place. False, without a cell written, when the lanes lie too far apart.
     */
    public boolean applyWarped(Cell[] cells, int[] index, float[] x, float[] z, int n, NearestSites sites) {
        LaneMath.scale(x, n, this.frequency, x);
        LaneMath.scale(z, n, this.frequency, z);
        if (!sites.group(x, z, n)) return false;
        LaneCells lanes = sites.cells();
        for (int group = 0; group < lanes.groups(); ++group) {
            int xi = lanes.cellX(group);
            int yi = lanes.cellZ(group);
            for (int site = 0; site < 9; ++site) {
                int cx = xi + NearestSites.column(site);
                int cy = yi + NearestSites.row(site);
                Vec2f vec = NoiseUtil.cell(this.seed, cx, cy);
                sites.place(site, cx + vec.x() * 0.7F, cy + vec.y() * 0.7F);
            }
            sites.measure(group, true);
            int winner = -1;
            float id = 0.0F;
            float centerX = 0.0F;
            float centerZ = 0.0F;
            for (int place = lanes.from(group); place < lanes.to(group); ++place) {
                int nearest = sites.winner(place, winner);
                if (nearest != winner) {
                    winner = nearest;
                    id = this.cellValue(this.seed, xi + NearestSites.column(winner), yi + NearestSites.row(winner));
                    centerX = sites.siteX(winner) / this.frequency;
                    centerZ = sites.siteZ(winner) / this.frequency;
                }
                Cell cell = cells[index[lanes.lane(place)]];
                cell.terrainRegionId = id;
                cell.terrainRegionCenterX = centerX;
                cell.terrainRegionCenterZ = centerZ;
                cell.terrainRegionEdge = this.edgeValue(sites.lowest(place), sites.second(place));
            }
        }
        return true;
    }

    private void locateForBlend(Cell cell, float px, float pz, RegionCrossFade.Sample sample) {
        this.measure(px, pz, sample);
        if (sample.nearestIndex < 0) {
            this.applySite(cell, 0, 0);
        } else {
            sample.applySite(cell, sample.nearestIndex);
        }
        cell.terrainRegionEdge = this.edgeValue(sample.distance, sample.secondDistance);
        sample.cell = cell;
    }

    /** Fills the central 3x3 of the sample for a position that is already warped and scaled. */
    void measure(float px, float pz, RegionCrossFade.Sample sample) {
        int xi = NoiseUtil.floor(px);
        int zi = NoiseUtil.floor(pz);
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

        sample.set(px, pz, nearest, closest, second);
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

    /**
     * How near the closest other site lies to the one of a region, in a straight line and as a share of the region size.
     *
     * @param centerX the region's {@link Cell#terrainRegionCenterX}, as this module writes it
     */
    public float distanceToNextSite(float centerX, float centerZ) {
        // A site lies 0 to 0.7 behind the corner of its cell. From the middle of that a rounded centre still finds the cell.
        int xi = Math.round(centerX * this.frequency - 0.35F);
        int zi = Math.round(centerZ * this.frequency - 0.35F);
        Vec2f own = NoiseUtil.cell(this.seed, xi, zi);
        float closest = Float.MAX_VALUE;
        for (int dz = -1; dz <= 1; ++dz) {
            for (int dx = -1; dx <= 1; ++dx) {
                if (dx == 0 && dz == 0) continue;
                Vec2f vec = NoiseUtil.cell(this.seed, xi + dx, zi + dz);
                float x = dx + (vec.x() - own.x()) * 0.7F;
                float z = dz + (vec.y() - own.y()) * 0.7F;
                closest = Math.min(closest, x * x + z * z);
            }
        }
        return (float) Math.sqrt(closest);
    }

    float distanceTo(float px, float py, int cellX, int cellY) {
        Vec2f vec = NoiseUtil.cell(this.seed, cellX, cellY);
        float vecX = cellX + vec.x() * 0.7F;
        float vecY = cellY + vec.y() * 0.7F;
        return DistanceFunction.NATURAL.apply(vecX - px, vecY - py);
    }

    /** The answer of {@link #heightBounds}, two {@link NoiseRange}s. Belongs to the caller, who can reuse it. */
    public static final class Heights {
        private final float[] nearest = new float[9];
        private long selected, edge;

        public long selected() { return this.selected; }
        public long edge() { return this.edge; }

        void set(long selected, long edge) {
            this.selected = selected;
            this.edge = edge;
        }
    }

    /**
     * Enclose both nearest-site order statistics and retain each site that can actually win. False, with nothing of use
     * in out, when they have no bound. The heights are asked for a site's recipe and answer with a {@link NoiseRange}.
     */
    public boolean heightBounds(long blocksX, long blocksZ, RegionSelector selector, ToLongFunction<CellPopulator> heights, Heights out) {
        long warpedX = Domains.warpedX(this.warp, blocksX, blocksZ, 0), warpedZ = Domains.warpedZ(this.warp, blocksX, blocksZ, 0);
        if (!NoiseRange.finite(warpedX) || !NoiseRange.finite(warpedZ)) return false;
        long boxX = NoiseRange.scale(warpedX, this.frequency), boxZ = NoiseRange.scale(warpedZ, this.frequency);
        if (!NoiseRange.within(boxX, 1 << 20) || !NoiseRange.within(boxZ, 1 << 20)) return false;
        int x0 = NoiseUtil.floor(NoiseRange.lo(boxX)), x1 = NoiseUtil.floor(NoiseRange.hi(boxX));
        int z0 = NoiseUtil.floor(NoiseRange.lo(boxZ)), z1 = NoiseUtil.floor(NoiseRange.hi(boxZ));
        if (x0 == x1 && z0 == z1) return this.heightBounds(boxX, boxZ, x0, z0, selector, heights, out);
        if (x1 - x0 > 2 || z1 - z0 > 2) return false;
        long selected = 0, edge = 0;
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                long pieceX = NoiseRange.intersect(boxX, NoiseRange.of(x, x + 1)), pieceZ = NoiseRange.intersect(boxZ, NoiseRange.of(z, z + 1));
                if (!this.heightBounds(pieceX, pieceZ, x, z, selector, heights, out)) return false;
                boolean first = x == x0 && z == z0;
                selected = first ? out.selected : NoiseRange.hull(selected, out.selected);
                edge = first ? out.edge : NoiseRange.hull(edge, out.edge);
            }
        }
        out.selected = selected;
        out.edge = edge;
        return true;
    }

    private boolean heightBounds(long boxX, long boxZ, int x0, int z0, RegionSelector selector, ToLongFunction<CellPopulator> heights, Heights out) {
        float firstLow = Float.MAX_VALUE, secondLow = Float.MAX_VALUE;
        float firstHigh = Float.MAX_VALUE, secondHigh = Float.MAX_VALUE;
        float[] nearest = out.nearest;
        for (int i = 0; i < nearest.length; i++) {
            int x = x0 - 1 + i % 3, z = z0 - 1 + i / 3;
            Vec2f v = NoiseUtil.cell(this.seed, x, z);
            long dx = NoiseRange.minus(NoiseRange.point(x + v.x() * 0.7F), boxX);
            long dz = NoiseRange.minus(NoiseRange.point(z + v.y() * 0.7F), boxZ);
            long distance = NoiseRange.plus(NoiseRange.plus(absolute(dx), absolute(dz)),
                NoiseRange.plus(NoiseRange.square(dx), NoiseRange.square(dz)));
            float low = NoiseRange.lo(distance), high = NoiseRange.hi(distance);
            nearest[i] = low;
            secondLow = Math.min(secondLow, Math.max(firstLow, low));
            firstLow = Math.min(firstLow, low);
            secondHigh = Math.min(secondHigh, Math.max(firstHigh, high));
            firstHigh = Math.min(firstHigh, high);
        }
        if (!(secondLow > 0)) return false;
        boolean found = false;
        long selected = 0;
        for (int i = 0; i < nearest.length; i++) {
            if (nearest[i] > firstHigh) continue;
            float id = this.cellValue(this.seed, x0 - 1 + i % 3, z0 - 1 + i / 3);
            long site = heights.applyAsLong(selector.get(id));
            selected = found ? NoiseRange.hull(selected, site) : site;
            found = true;
        }
        out.selected = selected;
        out.edge = NoiseRange.of(this.edgeValue(firstHigh, secondLow), this.edgeValue(firstLow, secondHigh));
        return true;
    }

    private static long absolute(long a) {
        float lo = NoiseRange.lo(a), hi = NoiseRange.hi(a);
        return NoiseRange.of(lo <= 0 && hi >= 0 ? 0 : Math.min(Math.abs(lo), Math.abs(hi)), Math.max(Math.abs(lo), Math.abs(hi)));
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
        edgeValue = power3Over2(edgeValue);
        if (edgeValue < this.edgeMin) {
            return 0.0F;
        }
        if (edgeValue > this.edgeMax) {
            return 1.0F;
        }
        return (edgeValue - this.edgeMin) / this.edgeRange;
    }

    /**
     * NoiseUtil.pow(value, 1.5F). Math.pow answers within one ulp of the exact power and value * sqrt(value) within two, so both
     * round to the same float unless a boundary between two floats lies within the margin.
     */
    static float power3Over2(float value) {
        double power = value * Math.sqrt(value);
        float low = (float) (power * (1.0 - 0x1p-49));
        return low == (float) (power * (1.0 + 0x1p-49)) ? low : NoiseUtil.pow(value, 1.5F);
    }
}
