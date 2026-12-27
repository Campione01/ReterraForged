package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

/** Diagnostic footprint of the proposed crest, retained with the network until rill fitting. */
public final class LeveeGaps {
    private static final int RAISED = 1, TRIBUTARY = 2, CREEK = 4;
    private final int[] keys;
    private final byte[] flags;
    private int size;

    LeveeGaps(int count) {
        keys = new int[count];
        flags = new byte[count];
    }

    static long bytes(int count) {
        return 48 + AdaptiveLeaves.arrayBytes(4L * count) + AdaptiveLeaves.arrayBytes(count);
    }

    void add(int key) { keys[size++] = key; }
    void sort() { Arrays.sort(keys); }
    void raised(int key) { flags[Arrays.binarySearch(keys, key)] |= RAISED; }
    void tributary(int key) { flags[Arrays.binarySearch(keys, key)] |= TRIBUTARY; }

    record Count(int tributaries, int openTributaries, int creeks, int openCreeks) {}

    Count count(HydrologyInput in, RillPlan plan) {
        // Count a crossed crest cell once, even when several adjacent wet columns occupy it.
        for (var col : plan.columns()) {
            if (col.role() != RillPlan.Role.CREEK && col.role() != RillPlan.Role.TARN_CREEK) continue;
            int x = (int) Math.round((col.x() - in.originX) / in.spacing);
            int z = (int) Math.round((col.z() - in.originZ) / in.spacing);
            if (x < 0 || x >= in.width || z < 0 || z >= in.height) continue;
            int at = Arrays.binarySearch(keys, z * in.width + x);
            if (at >= 0) flags[at] |= CREEK;
        }
        int mouths = 0, creeks = 0, openMouths = 0, openCreeks = 0;
        for (byte mark : flags) {
            if ((mark & TRIBUTARY) != 0) {
                mouths++;
                if ((mark & RAISED) == 0) openMouths++;
            }
            if ((mark & CREEK) != 0) {
                creeks++;
                if ((mark & RAISED) == 0) openCreeks++;
            }
        }
        return new Count(mouths, openMouths, creeks, openCreeks);
    }

    public static void report(HydrologyInput in, ChannelNetwork net, RillPlan plan) {
        LeveeGaps gaps = net.leveeGaps;
        if (gaps == null) return;
        Count result = gaps.count(in, plan);
        System.err.println("RTF_LEVEE_CROSSINGS unit=crestCell tributaries=" + result.openTributaries + "/" + result.tributaries
            + " creeks=" + result.openCreeks + "/" + result.creeks + " bytes=" + bytes(gaps.size));
        net.leveeGaps = null;
        in.control.riverLease().retire(RiverLevees.PART, bytes(gaps.size));
    }
}
