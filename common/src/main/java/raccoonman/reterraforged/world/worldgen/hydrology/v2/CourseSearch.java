package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.Grid;

/** Adjacent vertices usually share a search cell. Keep candidate indices, never positions or verdicts. */
final class CourseSearch {
    private int x, z, line;
    private boolean ready;
    private int[] moving, fixed;
    int movingCount, fixedCount, otherStart;
    boolean held, canCut;
    double bestDistance;

    void begin() { ready = false; }

    void collect(Grid mesh, Grid banks, int cx, int cz, int window) {
        collect(mesh, banks, cx, cz, window, 0, 0);
    }

    void collect(Grid mesh, Grid banks, int cx, int cz, int window, int base, int first) {
        if (ready && x == cx && z == cz && line == window) return;
        ready = true;
        x = cx;
        z = cz;
        line = window;
        // A mesh vertex's local number follows from its insertion position. Fixed points
        // have no window number. Each point visits one cell, so these columns always fit.
        moving = mesh.index;
        fixed = banks.line;
        otherStart = moving.length;
        movingCount = fixedCount = 0;
        for (int j = cz - 1; j <= cz + 1; j++) for (int i = cx - 1; i <= cx + 1; i++) {
            for (int e = mesh.first(i, j); e >= 0; e = mesh.next[e]) {
                if (mesh.cx[e] != i || mesh.cz[e] != j) continue;
                if (mesh.line[e] != window) moving[--otherStart] = e;
                // We visit this window downstream. Keep its upstream anchor, which has no
                // turn of its own, but none of the pairs already tested above this cell.
                else if (e == base || e > base + first) moving[movingCount++] = e;
            }
            for (int e = banks.first(i, j); e >= 0; e = banks.next[e]) {
                if (banks.cx[e] != i || banks.cz[e] != j) continue;
                fixed[fixedCount++] = banks.index[e];
            }
        }
    }

    int moving(int at) { return moving[at]; }
    int otherEnd() { return moving.length; }
    int fixed(int at) { return fixed[at]; }
}
