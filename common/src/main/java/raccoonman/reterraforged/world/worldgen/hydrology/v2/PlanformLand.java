package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.Line;

/**
 * What the motion of one river (see {@link PlanformStream}) asks of the land, and what it leaves there. One object answers
 * for one river on one thread. Lengths are in blocks and (ux, uz) is a unit vector; q is a vertex of the drawn line, i one
 * of the moving line l, whose place in the valley is l.v[i].
 */
interface PlanformLand {
    /** Width of the river at q. */
    double width(int q);

    /** How readily the rock at q gives way, 0 .. 1. */
    double softness(int q);

    /** How readily ground gives way whose share of floodplain, 0 .. 1, is this; 0 .. 1. */
    double looseness(double floodplain);

    /** False where the ground at q gives the river no cause to leave its drawn line. */
    boolean mayMove(int q);

    /** True where the line at q is final: no window reaches over it. */
    boolean pinned(int q);

    /** Places along the river (row 5 of the drawn line) a tributary may join, where the line stays as it is drawn. */
    double[] junctions();

    /** Free floor from q along (ux, uz), as far as the motion looks at all. */
    double floor(int q, double ux, double uz);

    /** Share of its move, 0 .. 1, that vertex i of l may make along (ux, uz). */
    double room(Line l, int i, double ux, double uz);

    /** True when the river can break through the ground between the vertices i and j of l. */
    boolean neck(Line l, int i, int j);

    /** The band of l lies here now: called at every neck search. */
    void passes(Line l);

    /** The motion is over and res.line is the river: the ground its windows have swept, and the channels cut off from it
     * (widths: per drawn vertex). Not called for a river that keeps its drawing. */
    void leave(List<Line> lines, double[] widths, Planform.StreamResult res);

    /** The answers of the arrays over the lattice, for stream k of a run. */
    final class OnLattice implements PlanformLand {
        private final Planform.Run run;
        private final int k;
        private final double[][] drawn;

        OnLattice(Planform.Run run, int k, double[][] drawn) {
            this.run = run;
            this.k = k;
            this.drawn = drawn;
        }

        @Override
        public double width(int q) {
            return run.baseWidth(drawn[3][q]);
        }

        @Override
        public double softness(int q) {
            if (run.oldSurface) return 1.0;
            int node = run.nodeAt(drawn[0][q], drawn[1][q]);
            return node < 0 ? 0.0 : ChannelNetwork.clamp01((run.rock[node] - run.p.rockHard) / (run.p.rockSoft - run.p.rockHard));
        }

        @Override
        public double looseness(double floodplain) {
            if (run.oldSurface) return 1.0;
            return ChannelNetwork.clamp01((floodplain - 0.5 * run.p.alluvialShare) / (0.5 * run.p.alluvialShare));
        }

        @Override
        public boolean mayMove(int q) {
            if (run.eligible == null) return true;
            byte[] gate = run.eligible[k];
            int i = (int) Math.floor(drawn[5][q] + 0.5);
            return i >= 0 && i < gate.length && gate[i] != 0 && !(width(q) < 8.0);
        }

        @Override
        public boolean pinned(int q) {
            return run.pinnedVertices != null && run.pinnedVertices[k] != null && run.pinnedVertices[k][q];
        }

        @Override
        public double[] junctions() {
            return run.junctions[k];
        }

        @Override
        public double floor(int q, double ux, double uz) {
            double max = Math.min(run.p.corridorMaxNodes * run.spacing, Math.max(run.p.corridorMinBlocks, run.p.corridorWidths * width(q)));
            return run.reach(k, drawn[0][q], drawn[1][q], ux, uz, max);
        }

        @Override
        public double room(Line l, int i, double ux, double uz) {
            return run.room(k, l.x[i], l.z[i], ux, uz, l.wv[i]);
        }

        /** The shortcut crosses the neck: its middle must be floor of this stream (no wall, lake or other stream). */
        @Override
        public boolean neck(Line l, int i, int j) {
            double x = 0.5 * (l.x[i] + l.x[j]);
            double z = 0.5 * (l.z[i] + l.z[j]);
            int node = run.nodeAt(x, z);
            return node >= 0 && run.owner[node] == k && run.clear[node] > 0f;
        }

        /** Hand-over to 5d: adds the nodes of this stream's cell within half the band's width plus half a lattice spacing of
         * the window's coarse line to the window's set. */
        @Override
        public void passes(Line l) {
            if (run.swept == null) return;
            double s = run.spacing;
            for (int i = 0; i + 1 < l.m; i++) {
                double ax = l.x[i], az = l.z[i], bx = l.x[i + 1], bz = l.z[i + 1];
                double r = 0.5 * Math.max(l.wv[i], l.wv[i + 1]) + 0.5 * s;
                int u0 = Math.max(0, (int) Math.ceil((Math.min(ax, bx) - r - run.gridX) / s));
                int u1 = Math.min(run.width - 1, (int) Math.floor((Math.max(ax, bx) + r - run.gridX) / s));
                int v0 = Math.max(0, (int) Math.ceil((Math.min(az, bz) - r - run.gridZ) / s));
                int v1 = Math.min(run.height - 1, (int) Math.floor((Math.max(az, bz) + r - run.gridZ) / s));
                double dx = bx - ax, dz = bz - az, len2 = dx * dx + dz * dz;
                for (int v = v0; v <= v1; v++) {
                    for (int u = u0; u <= u1; u++) {
                        int node = v * run.width + u;
                        if (run.owner[node] != k) continue;
                        double px = run.gridX + u * s - ax, pz = run.gridZ + v * s - az;
                        double t = len2 > 0.0 ? Math.max(0.0, Math.min(1.0, (px * dx + pz * dz) / len2)) : 0.0;
                        double ex = px - t * dx, ez = pz - t * dz;
                        if (ex * ex + ez * ez <= r * r) l.swept.add(node);
                    }
                }
            }
        }

        @Override
        public void leave(List<Line> lines, double[] widths, Planform.StreamResult res) {
            if (run.swept != null) for (Line l : lines) {
                if (l.asDrawn) continue;
                passes(l);
                for (int v : l.swept.keys) if (v != 0) run.swept[v - 1] = 1;
            }
            if (run.oldSurface) {
                res.cutoffs.clear();
            } else if (run.deferRelicts) {
                if (!res.cutoffs.isEmpty()) res.relictWidths = widths;
            } else {
                new PlanformRelicts(run, k, widths, res).relicts(res.line);
            }
        }
    }
}
