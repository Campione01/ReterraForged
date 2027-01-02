package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce.*;

/** Test complete spans after the last fracture. A chain of caps may reach either wall. */
final class GlacierSupport {
    private GlacierSupport() {}

    // The survey leaves an empty rim. Reuse its shade plane and at most four bytes per column.
    static void anchor(long[] ice, int width, byte[] seen, int minY, int maxYExclusive, SolveControl control) {
        int top = maxYExclusive - 1;
        int gaps = 0;
        for (int i = 0; i < ice.length; i++) {
            if (has(ice[i], BRIDGE | TUNNEL)) {
                if (bottom(ice[i]) > top || roof(ice[i]) < minY) {
                    seen[i] = 1;
                    continue;
                }
                seen[i] = 0;
                gaps++;
            }
        }
        if (gaps == 0) return;
        int[] queue = new int[gaps];
        int[] faces = {-1, 1, -width, width};
        int close = 0;
        for (int i = 0; i < ice.length; i++) {
            if (!has(ice[i], BRIDGE | TUNNEL) || seen[i] != 0) continue;
            control.check();
            seen[i] = 1;
            queue[close] = i;
            int end = close + 1;
            boolean anchored = false;
            for (int j = close; j < end; j++) {
                int p = queue[j];
                int low = Math.max(minY, bottom(ice[p])), high = Math.min(top, roof(ice[p]));
                for (int face : faces) {
                    int n = p + face;
                    long other = ice[n];
                    if (other == 0) continue;
                    // The lower ice can still carry a neighbour even when its cap is above the ceiling.
                    if (high >= Math.max(minY, rock(other)) && low <= Math.min(top, groundedTop(other))) anchored = true;
                    if (has(other, BRIDGE | TUNNEL) && seen[n] == 0
                            && high >= Math.max(minY, bottom(other)) && low <= Math.min(top, roof(other))) {
                        seen[n] = 1;
                        queue[end++] = n;
                    }
                }
            }
            if (!anchored) close = end;
        }
        // No new support can affect a later test. Close only the void, preserving roof and dressing.
        for (int j = 0; j < close; j++) {
            int p = queue[j];
            long col = ice[p];
            ice[p] = pack(rock(col), rock(col) + 1, roof(col), cover(col), flags(col) & ~(BRIDGE | TUNNEL));
        }
    }

    private static int bottom(long col) {
        return has(col, BRIDGE) ? roof(col) - CAP_BLOCKS + 1 : base(col);
    }

    private static int groundedTop(long col) {
        if (has(col, BRIDGE)) return roof(col) - BRIDGE_FLOOR_DEPTH;
        return has(col, TUNNEL) ? rock(col) : roof(col);
    }
}
