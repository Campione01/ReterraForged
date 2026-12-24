package raccoonman.reterraforged.world.worldgen.cell.continent.advanced;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.module.CensusNoiseBatch;
import raccoonman.reterraforged.world.worldgen.noise.module.LaneCells;
import raccoonman.reterraforged.world.worldgen.noise.module.LaneMath;
import raccoonman.reterraforged.world.worldgen.noise.module.NearestSites;

/**
 * AdvancedContinentGenerator.applyCensusWarped for the lanes of a batch. Lanes with the same nearest centre share its
 * eight bisectors, its centre and its size, so those are prepared once per centre.
 */
public final class ContinentLanes {
    private final AdvancedContinentGenerator continent;
    private final NearestSites sites;
    private final float[] nearest, along, edge, coastX, coastZ;
    private final int[] coastal;

    /** The arrays are scratch of one call and stay with the caller. */
    public ContinentLanes(AdvancedContinentGenerator continent, NearestSites sites, float[] nearest, float[] along, float[] edge,
                          float[] coastX, float[] coastZ, int[] coastal) {
        this.continent = continent;
        this.sites = sites;
        this.nearest = nearest;
        this.along = along;
        this.edge = edge;
        this.coastX = coastX;
        this.coastZ = coastZ;
        this.coastal = coastal;
    }

    /** The warp has moved cell i to (wx[i], wz[i]). */
    public void apply(Cell[] cells, float[] wx, float[] wz, int n, CensusNoiseBatch noise) {
        LaneMath.scale(wx, n, continent.frequency, coastX);
        LaneMath.scale(wz, n, continent.frequency, coastZ);
        if (!sites.group(coastX, coastZ, n)) {
            for (int i = 0; i < n; i++) continent.applyCensusWarped(cells[i], wx[i], wz[i]);
            return;
        }
        Arrays.fill(nearest, 0, n, Float.MAX_VALUE);
        LaneCells lanes = sites.cells();
        int coast = 0;
        for (int group = 0; group < lanes.groups(); group++) {
            for (int site = 0; site < 9; site++) {
                int x = lanes.cellX(group) + NearestSites.column(site), z = lanes.cellZ(group) + NearestSites.row(site);
                sites.place(site, continent.centreX(x, z), continent.centreZ(x, z));
            }
            sites.measure(group, false);
            for (int from = lanes.from(group), to; from < lanes.to(group); from = to) {
                int winner = sites.winner(from, -1);
                for (to = from + 1; to < lanes.to(group) && sites.winner(to, winner) == winner; to++);
                int x = lanes.cellX(group) + NearestSites.column(winner), z = lanes.cellZ(group) + NearestSites.row(winner);
                if (!centre(cells, x, z, from, to)) continue;
                for (int i = from; i < to; i++) if (continent.isRemapped(edge[i])) coastal[coast++] = i;
            }
        }
        if (coast == 0) return;
        for (int i = 0; i < coast; i++) {
            coastX[i] = lanes.x[coastal[i]];
            coastZ[i] = lanes.z[coastal[i]];
        }
        noise.eval(continent.cliffNoise, coastX, coastZ, 0, coast, along);
        for (int i = 0; i < coast; i++) {
            Cell cell = cells[lanes.lane(coastal[i])];
            cell.continentEdge = continent.remapCoast(coastX[i], coastZ[i], edge[coastal[i]], along[i]);
        }
    }

    /** The lanes from one place to another, whose nearest centre is that of cell (x, z). False when the continent is skipped. */
    private boolean centre(Cell[] cells, int x, int z, int from, int to) {
        LaneCells lanes = sites.cells();
        float centreX = continent.centreX(x, z), centreZ = continent.centreZ(x, z), sumX = 0.0F, sumZ = 0.0F;
        for (int cz = z - 1; cz <= z + 1; cz++) {
            for (int cx = x - 1; cx <= x + 1; cx++) {
                if (cx == x && cz == z) continue;
                float otherX = continent.centreX(cx, cz), otherZ = continent.centreZ(cx, cz);
                bisector(centreX, centreZ, otherX, otherZ, from, to);
                sumX += otherX;
                sumZ += otherZ;
            }
        }
        int cornerX = continent.getCorrectedContinentCenter(centreX, sumX / 8.0F);
        int cornerZ = continent.getCorrectedContinentCenter(centreZ, sumZ / 8.0F);
        boolean records = continent.recordsContinentCell(), skipped = continent.shouldSkip(x, z);
        float id = AbstractContinent.getCellValue(continent.seed, x, z);
        if (!skipped) continent.unshapedEdges(x, z, nearest, from, to, edge);
        for (int i = from; i < to; i++) {
            Cell cell = cells[lanes.lane(i)];
            cell.continentDistance = NoiseUtil.sqrt(nearest[i]);
            cell.continentX = cornerX;
            cell.continentZ = cornerZ;
            if (records) {
                cell.continentCellX = x;
                cell.continentCellZ = z;
            }
            if (skipped) continue;
            cell.continentId = id;
            cell.continentEdgeBeforeBay = edge[i];
            cell.continentEdge = edge[i];
        }
        return !skipped;
    }

    // AdvancedContinentGenerator.getDistance, whose line runs through the middle of the two centres.
    private void bisector(float ax, float az, float bx, float bz, int from, int to) {
        float x = AdvancedContinentGenerator.midPoint(ax, bx), z = AdvancedContinentGenerator.midPoint(az, bz);
        float dx = (x + -(bz - az)) - x, dz = (z + (bx - ax)) - z, length = dx * dx + dz * dz;
        // Without a direction the distance is not finite and never the lowest.
        if (!(length > 0.0F)) return;
        LaneMath.nearestLine(sites.cells().x, sites.cells().z, from, to, x, z, dx, dz, length, along, nearest);
    }
}
