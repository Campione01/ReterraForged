package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.rounded;

import java.util.ArrayList;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.Grid;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.Rows;

/** The old channels that the cutoffs of one stream leave beside it (see {@link PlanformStream}). */
final class PlanformRelicts {
    final Planform.Run run;
    final Planform.Parameters p;
    final ChannelNetwork.Parameters np;
    final int k;
    final Planform.StreamResult res;
    /** Width of every drawn vertex. */
    final double[] w0;
    double widest;

    PlanformRelicts(Planform.Run run, int k, double[] w0, Planform.StreamResult res) {
        this.run = run;
        this.p = run.p;
        this.np = run.np;
        this.k = k;
        this.res = res;
        this.w0 = w0;
        for (double width : w0) widest = Math.max(widest, width);
    }

    /**
     * Relict reaches from the cutoff records, youngest first. A loop is rounded like the line; its points are dropped on
     * lake, sea or wall nodes, within (half band + bank zone of the stream line at its widest drawn width + own half width
     * + 1) of the stream line as it ends, and within (half band + bank zone + own half width + 1) of a younger relict; runs of at least relictMinWidths widths are kept. A
     * cut younger than openAge whose downstream neck is still within one width of the line keeps its downstream end and
     * joins the line on a vertex (open branch, at that vertex level). The others: fill = age / relictLife; from 1 on the
     * loop has no form left and gives no relict; dryness = fill / rain decides oxbow lake, wetland or dry paleochannel;
     * the level of a wetted one is the downstream neck level at the cut, at most the lowest ground along the piece
     * (centre and both band edges) less the freeboard.
     */
    static void finishRelicts(Planform.Run run, int stream, Planform.StreamResult res) {
        if (res.relictWidths == null) return;
        new PlanformRelicts(run, stream, res.relictWidths, res).relicts(res.line);
        res.relictWidths = null;
    }

    void relicts(double[][] out) {
        if (res.cutoffs.isEmpty()) return;
        int m = out[0].length;
        double cell = Math.max(16.0, 2.5 * widest + 8.0);
        Grid lineGrid = new Grid(cell, m);
        for (int q = 0; q < m; q++) lineGrid.add(out[0][q], out[1][q], 0, q);
        Grid younger = new Grid(cell, 256);
        List<double[]> youngerWidth = new ArrayList<>();
        double[] pt = new double[2];
        List<Planform.Relict> found = new ArrayList<>();
        for (int ci = res.cutoffs.size() - 1; ci >= 0; ci--) {
            Planform.Cutoff c = res.cutoffs.get(ci);
            int cm = c.loopX.length;
            double ax = 2.0 * c.loopX[0] - c.loopX[1];
            double az = 2.0 * c.loopZ[0] - c.loopZ[1];
            double bx = 2.0 * c.loopX[cm - 1] - c.loopX[cm - 2];
            double bz = 2.0 * c.loopZ[cm - 1] - c.loopZ[cm - 2];
            Rows dense = new Rows();
            dense.add(c.loopX[0], c.loopZ[0], 0, Planform.lerp(w0, c.loopT[0]), 0, 0);
            for (int i = 0; i + 1 < cm; i++) {
                double dx = c.loopX[i + 1] - c.loopX[i];
                double dz = c.loopZ[i + 1] - c.loopZ[i];
                int parts = Math.max(1, (int) Math.ceil(Math.sqrt(dx * dx + dz * dz) / p.outSpacing));
                for (int s = 1; s <= parts; s++) {
                    double u = (double) s / parts;
                    rounded(c.loopX, c.loopZ, cm, i, u, ax, az, bx, bz, pt);
                    dense.add(pt[0], pt[1], 0, Planform.lerp(w0, c.loopT[i] + u * (c.loopT[i + 1] - c.loopT[i])), 0, 0);
                }
            }
            int dm = dense.m;
            double[] rx = dense.v[0];
            double[] rz = dense.v[1];
            double[] rw = dense.v[3];
            boolean[] keep = new boolean[dm];
            boolean[] soft = new boolean[dm];
            int[] nearest = new int[dm];
            java.util.Arrays.fill(nearest, -1);
            for (int i = 0; i < dm; i++) {
                int node = run.nodeAt(rx[i], rz[i]);
                if (node < 0 || (run.flags[node] & (NodeFlags.WALL | NodeFlags.LAKE | NodeFlags.BASE)) != 0) continue;
                nearest[i] = -1;
                double nd = Double.MAX_VALUE;
                boolean clipped = false;
                boolean other = false;
                int gx = lineGrid.cellOf(rx[i]);
                int gz = lineGrid.cellOf(rz[i]);
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int e = lineGrid.first(gx + dx, gz + dz); e >= 0; e = lineGrid.next[e]) {
                            if (lineGrid.cx[e] != gx + dx || lineGrid.cz[e] != gz + dz) continue;
                            int q = lineGrid.index[e];
                            double ex = out[0][q] - rx[i];
                            double ez = out[1][q] - rz[i];
                            double dist = Math.sqrt(ex * ex + ez * ez);
                            if (dist < nd || (dist == nd && q < nearest[i])) {
                                nd = dist;
                                nearest[i] = q;
                            }
                            // the widest the band can be drawn there (the width variation of revision 4)
                            double wa = (1.0 + np.widthVariation) * run.baseWidth(out[3][q]);
                            if (dist < 0.5 * wa + run.bankZone(wa) + 0.5 * rw[i] + 1.0) clipped = true;
                        }
                        for (int e = younger.first(gx + dx, gz + dz); e >= 0; e = younger.next[e]) {
                            if (younger.cx[e] != gx + dx || younger.cz[e] != gz + dz) continue;
                            double wy = youngerWidth.get(younger.line[e])[younger.index[e]];
                            double ex = younger.x[e] - rx[i];
                            double ez = younger.z[e] - rz[i];
                            if (Math.sqrt(ex * ex + ez * ez) < 0.5 * wy + run.bankZone(wy) + 0.5 * rw[i] + 1.0) other = true;
                        }
                    }
                }
                clipped |= other;
                keep[i] = !clipped;
                soft[i] = clipped && !other;
            }
            shortClips(keep, soft, rx, rz, rw, p.outSpacing);
            double age = (double) (run.iterations - c.iteration) / run.iterations;
            if (!(age < p.relictLife)) continue;
            // An open branch: young, and the line still passes the downstream neck.
            int tail = -1;
            int join = -1;
            if (age <= p.openAge) {
                int e = dm - 1;
                // The attached suffix may recover only points clipped by the active bank alone.
                while (e >= 0 && !keep[e] && soft[e]) e--;
                if (e >= 0 && keep[e] && nearest[dm - 1] >= 0) {
                    int q = nearest[dm - 1];
                    double ex = out[0][q] - rx[dm - 1];
                    double ez = out[1][q] - rz[dm - 1];
                    if (Math.sqrt(ex * ex + ez * ez) <= c.width) {
                        tail = e;
                        join = q;
                    }
                }
            }
            List<Planform.Relict> pieces = new ArrayList<>();
            int i = 0;
            while (i < dm) {
                if (!keep[i]) {
                    i++;
                    continue;
                }
                int from = i;
                while (i < dm && keep[i]) i++;
                int to = i - 1;
                boolean open = tail >= 0 && to == tail;
                int count = to - from + 1 + (open ? dm - 1 - tail + 1 : 0);
                double[] x = new double[count];
                double[] z = new double[count];
                double[] w = new double[count];
                int o = 0;
                for (int q = from; q <= to; q++, o++) {
                    x[o] = rx[q];
                    z[o] = rz[q];
                    w[o] = rw[q];
                }
                if (open) {
                    for (int q = tail + 1; q < dm; q++, o++) {
                        x[o] = rx[q];
                        z[o] = rz[q];
                        w[o] = rw[q];
                    }
                    x[o] = out[0][join];
                    z[o] = out[1][join];
                    w[o] = rw[dm - 1];
                }
                double length = 0.0;
                for (int q = 1; q < count; q++) length += Math.sqrt((x[q] - x[q - 1]) * (x[q] - x[q - 1]) + (z[q] - z[q - 1]) * (z[q] - z[q - 1]));
                if (length < p.relictMinWidths * c.width) continue;
                Planform.Relict rel = new Planform.Relict();
                rel.stream = k;
                rel.cutoff = c.index;
                rel.age = age;
                rel.x = x;
                rel.z = z;
                rel.width = w;
                rel.length = length;
                rel.depth = new double[count];
                int mid = run.nodeAt(x[count / 2], z[count / 2]);
                double rain = mid >= 0 ? run.rain[mid] : 1.0;
                rel.fill = age / p.relictLife;
                double dryness = rel.fill / rain;
                if (open) {
                    rel.kind = Planform.OPEN_BRANCH;
                    rel.joinVertex = join;
                    rel.level = out[2][join];
                } else {
                    rel.kind = dryness < p.oxbowFill ? Planform.OXBOW : dryness < p.wetlandFill ? Planform.WETLAND : Planform.PALEOCHANNEL;
                    rel.level = c.level;
                }
                double lowest = Double.MAX_VALUE;
                for (int q = 0; q < count; q++) {
                    int a = Math.max(0, q - 1);
                    int b = Math.min(count - 1, q + 1);
                    double tx = x[b] - x[a];
                    double tz = z[b] - z[a];
                    double tl = Math.sqrt(tx * tx + tz * tz);
                    lowest = Math.min(lowest, groundAt(x[q], z[q]));
                    if (tl > 0.0) {
                        double e = 0.5 * w[q] + 1.0;
                        lowest = Math.min(lowest, groundAt(x[q] - tz / tl * e, z[q] + tx / tl * e));
                        lowest = Math.min(lowest, groundAt(x[q] + tz / tl * e, z[q] - tx / tl * e));
                    }
                }
                if (rel.kind != Planform.OPEN_BRANCH) rel.level = Math.min(rel.level, lowest - np.freeboard);
                // Q9: one block of water only in a closed hollow. A wetland the ground no longer holds near the level it
                // was cut at is no hollow: dry ground with a wetland surface (depth 0).
                boolean dryWetland = rel.kind == Planform.WETLAND && c.level - rel.level > p.wetlandMaxLower;
                for (int q = 0; q < count; q++) {
                    double full = run.depthOf(w[q]);
                    rel.depth[q] = rel.kind == Planform.WETLAND ? (dryWetland ? 0.0 : 1.0)
                        : rel.kind == Planform.PALEOCHANNEL ? Math.max(1.0, Math.min(2.0, p.grooveShare * full)) : full;
                }
                pieces.add(rel);
            }
            for (Planform.Relict rel : pieces) {
                int id = youngerWidth.size();
                youngerWidth.add(rel.width);
                for (int q = 0; q < rel.x.length; q++) younger.add(rel.x[q], rel.z[q], id, q);
            }
            // Pieces of one loop upstream first; loops oldest first in the result.
            for (int q = pieces.size() - 1; q >= 0; q--) found.add(pieces.get(q));
        }
        for (int q = found.size() - 1; q >= 0; q--) res.relicts.add(found.get(q));
    }

    /**
     * A clip shorter than one band width does not split a loop. A clip is known to one vertex spacing: its length is the
     * distance between the kept vertices around it less one spacing, the band width the mean of theirs. The vertices of
     * such a clip are kept where all are soft (clipped by the bank zone of the line alone); else the clip is widened at
     * its downstream end until it is as long as the band is wide. Pieces a clip leaves have a spacing of ground between.
     */
    static void shortClips(boolean[] keep, boolean[] soft, double[] x, double[] z, double[] w, double spacing) {
        boolean changed = true;
        while (changed) {
            changed = false;
            int lo = -1;
            for (int i = 0; i < keep.length && !changed; i++) {
                if (!keep[i]) continue;
                if (lo >= 0 && i > lo + 1 && Math.hypot(x[i] - x[lo], z[i] - z[lo]) - spacing < 0.5 * (w[lo] + w[i])) {
                    boolean all = true;
                    for (int q = lo + 1; q < i; q++) all &= soft[q];
                    if (all) {
                        for (int q = lo + 1; q < i; q++) keep[q] = true;
                    } else {
                        keep[i] = false;
                        soft[i] = false;
                    }
                    changed = true;
                }
                lo = i;
            }
        }
    }

    private double groundAt(double x, double z) {
        return run.nodeAt(x, z) < 0 ? Double.MAX_VALUE : run.ground(x, z);
    }
}
