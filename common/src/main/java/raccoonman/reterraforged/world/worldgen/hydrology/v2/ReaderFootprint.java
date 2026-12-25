package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** What previews and tile footprints ask of a rectangle of blocks, with the distance of a segment from a box. */
final class ReaderFootprint {
    private ReaderFootprint() {}

    /** See {@link FluvialReader#footprint}. */
    static void read(FluvialReader r, int minX, int minZ, int maxX, int maxZ, WaterFootprint out) {
        StoredForm.Header h = r.h;
        ChannelVectors v = r.v;
        double invSpacing = r.invSpacing;
        boolean[] dryAt = r.dryAt;
        out.owned = touches(r, minX, minZ, maxX, maxZ);
        out.channel = false;
        out.lake = false;
        out.water = BlockSample.NONE;
        out.level = Double.NaN;
        out.width = Double.NaN;
        out.stream = -1;
        out.lakeIndex = -1;
        if (!out.owned) return;
        double cx = 0.5 * (minX + maxX);
        double cz = 0.5 * (minZ + maxZ);
        // Lakes: lake nodes within 1.5 spacings of the square; the one nearest the centre gives the level.
        double half = 1.5 * h.spacing;
        int i0 = Math.max(0, (int) Math.ceil((minX - half - h.originX) * invSpacing));
        int i1 = Math.min(h.width - 1, (int) Math.floor((maxX + half - h.originX) * invSpacing));
        int j0 = Math.max(0, (int) Math.ceil((minZ - half - h.originZ) * invSpacing));
        int j1 = Math.min(h.height - 1, (int) Math.floor((maxZ + half - h.originZ) * invSpacing));
        double bestLake = Double.POSITIVE_INFINITY;
        var refinedShore = r.adaptiveFacts.lakeShore();
        if (refinedShore != null) {
            var shore = refinedShore.nearest(minX, minZ, maxX, maxZ, cx, cz);
            if (shore != null && r.owned(shore.x(), shore.z())) {
                out.lake = true;
                out.lakeIndex = shore.lake();
                double dx = shore.x() - cx, dz = shore.z() - cz;
                bestLake = dx * dx + dz * dz;
            }
        }
        for (int j = j0; j <= j1; j++) {
            for (int i = i0; i <= i1; i++) {
                StoredForm.Tile t = r.tiles.tile(i / StoredForm.TILE, j / StoredForm.TILE);
                if (t == null || t.lake == null) continue;
                int e = (j - (t.tz * StoredForm.TILE - StoredForm.APRON_LO)) * StoredForm.EDGE
                    + (i - (t.tx * StoredForm.TILE - StoredForm.APRON_LO));
                if ((t.flags[e] & StoredForm.LAKE) == 0 || t.lake[e] == 0) continue;
                double dx = h.originX + i * h.spacing - cx;
                double dz = h.originZ + j * h.spacing - cz;
                double d = dx * dx + dz * dz;
                if (d < bestLake && !Double.isNaN(v.lakeLevel[t.lake[e] - 1])) {
                    bestLake = d;
                    out.lake = true;
                    out.lakeIndex = t.lake[e] - 1;
                }
            }
        }
        // Channels: segments of the index cells under the square whose wetted band reaches it.
        int ca = Math.max(0, (int) Math.floor((minX - v.indexOriginX) / ChannelVectors.INDEX_CELL));
        int cb = Math.min(v.cellsX - 1, (int) Math.floor((maxX - v.indexOriginX) / ChannelVectors.INDEX_CELL));
        int za = Math.max(0, (int) Math.floor((minZ - v.indexOriginZ) / ChannelVectors.INDEX_CELL));
        int zb = Math.min(v.cellsZ - 1, (int) Math.floor((maxZ - v.indexOriginZ) / ChannelVectors.INDEX_CELL));
        double bestCentre = Double.POSITIVE_INFINITY;
        for (int cz2 = za; cz2 <= zb; cz2++) {
            for (int cx2 = ca; cx2 <= cb; cx2++) {
                int c = cz2 * v.cellsX + cx2;
                for (int k = v.cellStart[c], e = v.cellStart[c + 1]; k < e; k++) {
                    int q = v.cellSegment[k];
                    if (dryAt != null && dryAt[q]) continue;
                    double hw = Math.max(0.5 * Math.max(v.width[q], v.width[q + 1]), r.rp.minHalfWidth);
                    if (segmentToBox(v.x[q], v.z[q], v.x[q + 1], v.z[q + 1], minX, minZ, maxX, maxZ) >= hw) continue;
                    out.channel = true;
                    double ex = v.x[q + 1] - v.x[q];
                    double ez = v.z[q + 1] - v.z[q];
                    double len2 = ex * ex + ez * ez;
                    double tt = len2 > 0.0 ? ((cx - v.x[q]) * ex + (cz - v.z[q]) * ez) / len2 : 0.0;
                    tt = Math.max(0.0, Math.min(1.0, tt));
                    double px = v.x[q] + tt * ex - cx;
                    double pz = v.z[q] + tt * ez - cz;
                    double d = px * px + pz * pz;
                    double w = v.width[q] + tt * (v.width[q + 1] - v.width[q]);
                    if (Double.isNaN(out.width) || w > out.width) out.width = w;
                    if (d < bestCentre) {
                        bestCentre = d;
                        out.stream = v.streamOf(q);
                        out.level = v.water[q] + tt * (v.water[q + 1] - v.water[q]);
                    }
                }
            }
        }
        if (!out.channel && v.deltas != null) {
            double width = v.deltas.armWidth(minX, minZ, maxX, maxZ);
            if (width > 0) {
                out.channel = true;
                out.width = width;
                out.level = h.seaLevel;
            }
        }
        if (out.lake) {
            out.water = BlockSample.LAKE;
            out.level = v.lakeLevel[out.lakeIndex];
        } else if (out.channel) {
            out.water = BlockSample.CHANNEL;
        }
    }

    /** Distance from segment (x0, z0)-(x1, z1) to the box [minX, maxX] x [minZ, maxZ]; 0 when they meet. */
    static double segmentToBox(double x0, double z0, double x1, double z1, double minX, double minZ, double maxX, double maxZ) {
        if (inside(x0, z0, minX, minZ, maxX, maxZ) || inside(x1, z1, minX, minZ, maxX, maxZ)) return 0.0;
        if (crosses(x0, z0, x1, z1, minX, minZ, minX, maxZ) || crosses(x0, z0, x1, z1, maxX, minZ, maxX, maxZ)
            || crosses(x0, z0, x1, z1, minX, minZ, maxX, minZ) || crosses(x0, z0, x1, z1, minX, maxZ, maxX, maxZ)) {
            return 0.0;
        }
        double d = Math.min(pointToBox(x0, z0, minX, minZ, maxX, maxZ), pointToBox(x1, z1, minX, minZ, maxX, maxZ));
        d = Math.min(d, pointToSegment(minX, minZ, x0, z0, x1, z1));
        d = Math.min(d, pointToSegment(maxX, minZ, x0, z0, x1, z1));
        d = Math.min(d, pointToSegment(minX, maxZ, x0, z0, x1, z1));
        return Math.min(d, pointToSegment(maxX, maxZ, x0, z0, x1, z1));
    }

    private static boolean inside(double x, double z, double minX, double minZ, double maxX, double maxZ) {
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    private static double pointToBox(double x, double z, double minX, double minZ, double maxX, double maxZ) {
        double dx = Math.max(Math.max(minX - x, 0.0), x - maxX);
        double dz = Math.max(Math.max(minZ - z, 0.0), z - maxZ);
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static double pointToSegment(double px, double pz, double x0, double z0, double x1, double z1) {
        double ex = x1 - x0;
        double ez = z1 - z0;
        double len2 = ex * ex + ez * ez;
        double t = len2 > 0.0 ? ((px - x0) * ex + (pz - z0) * ez) / len2 : 0.0;
        t = Math.max(0.0, Math.min(1.0, t));
        double dx = x0 + t * ex - px;
        double dz = z0 + t * ez - pz;
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static boolean crosses(double ax, double az, double bx, double bz, double cx, double cz, double dx, double dz) {
        double d1 = orient(cx, cz, dx, dz, ax, az);
        double d2 = orient(cx, cz, dx, dz, bx, bz);
        double d3 = orient(ax, az, bx, bz, cx, cz);
        double d4 = orient(ax, az, bx, bz, dx, dz);
        return ((d1 > 0) != (d2 > 0)) && ((d3 > 0) != (d4 > 0));
    }

    private static double orient(double ax, double az, double bx, double bz, double cx, double cz) {
        return (bx - ax) * (cz - az) - (bz - az) * (cx - ax);
    }

    /** See {@link FluvialReader#touches}. */
    static boolean touches(FluvialReader r, int minX, int minZ, int maxX, int maxZ) {
        StoredForm.Header h = r.h;
        double invSpacing = r.invSpacing;
        if (r.adaptiveFacts.blockFacts().touchesUnattached(minX, minZ,
                maxX == Integer.MAX_VALUE ? maxX : maxX + 1, maxZ == Integer.MAX_VALUE ? maxZ : maxZ + 1)) return true;
        int i0 = Math.max(0, (int) Math.floor((minX - h.originX) * invSpacing + 0.5));
        int i1 = Math.min(h.width - 1, (int) Math.floor((maxX - h.originX) * invSpacing + 0.5));
        int j0 = Math.max(0, (int) Math.floor((minZ - h.originZ) * invSpacing + 0.5));
        int j1 = Math.min(h.height - 1, (int) Math.floor((maxZ - h.originZ) * invSpacing + 0.5));
        for (int j = j0; j <= j1; j++) {
            for (int i = i0; i <= i1; i++) {
                StoredForm.Tile t = r.tiles.tile(i / StoredForm.TILE, j / StoredForm.TILE);
                if (t == null) continue;
                int e = (j - (t.tz * StoredForm.TILE - StoredForm.APRON_LO)) * StoredForm.EDGE
                    + (i - (t.tx * StoredForm.TILE - StoredForm.APRON_LO));
                if ((t.flags[e] & StoredForm.OWNED) != 0) return true;
            }
        }
        return false;
    }
}
