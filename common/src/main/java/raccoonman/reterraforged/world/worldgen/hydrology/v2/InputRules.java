package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * The one rule for building node kinds and ownership from the raw sampled fields, used by the lab and the mod alike.
 * Land = the island's land test (the pipeline's flood from its anchor); other ground above sea level is OUTSIDE (it is not
 * sea, and the island must not drain into it); everything else is OCEAN. Owned = LAND plus OCEAN within OWN_RING nodes of
 * LAND, the ring grown through ocean only (8-neighbour steps); never OUTSIDE.
 */
public final class InputRules {
    /** Width of the owned sea ring around the land, in nodes. */
    public static final int OWN_RING = 8;

    private InputRules() {
    }

    /** Node kinds: land != 0 is LAND; otherwise base elevation above seaLevel is OUTSIDE; else OCEAN. */
    public static byte[] nodeKinds(float[] baseElevation, byte[] land, double seaLevel) {
        if (land.length != baseElevation.length) throw new IllegalArgumentException("array sizes");
        byte[] kind = new byte[land.length];
        for (int i = 0; i < kind.length; i++) {
            kind[i] = land[i] != 0 ? HydrologyInput.LAND : baseElevation[i] > seaLevel ? HydrologyInput.OUTSIDE : HydrologyInput.OCEAN;
        }
        return kind;
    }

    /** Owned: LAND and OCEAN within {@code ring} 8-neighbour steps of LAND through OCEAN; OUTSIDE never. */
    public static byte[] ownership(byte[] kind, int width, int height, int ring) {
        int n = kind.length;
        if (n != width * height) throw new IllegalArgumentException("array size");
        byte[] owned = new byte[n];
        if (ring < 0) return owned;
        // Each step grows the ring from the nodes the step before added. Inland LAND touches no ocean and never waits here.
        int[] queue = new int[1024];
        int head = 0;
        int tail = 0;
        for (int z = 0, i = 0; z < height; z++) {
            for (int x = 0; x < width; x++, i++) {
                if (kind[i] != HydrologyInput.LAND) continue;
                owned[i] = 1;
                if (!besideOcean(kind, width, height, x, z)) continue;
                if (tail == queue.length) queue = java.util.Arrays.copyOf(queue, tail + (tail >> 1));
                queue[tail++] = i;
            }
        }
        for (int step = 0; step < ring && head < tail; step++) {
            for (int end = tail; head < end; head++) {
                int x = queue[head] % width;
                int z = queue[head] / width;
                for (int zz = Math.max(0, z - 1); zz <= Math.min(height - 1, z + 1); zz++) {
                    for (int xx = Math.max(0, x - 1); xx <= Math.min(width - 1, x + 1); xx++) {
                        int j = zz * width + xx;
                        if (owned[j] != 0 || kind[j] != HydrologyInput.OCEAN) continue;
                        owned[j] = 1;
                        if (tail == queue.length) queue = java.util.Arrays.copyOf(queue, tail + (tail >> 1));
                        queue[tail++] = j;
                    }
                }
            }
        }
        return owned;
    }

    private static boolean besideOcean(byte[] kind, int width, int height, int x, int z) {
        for (int zz = Math.max(0, z - 1); zz <= Math.min(height - 1, z + 1); zz++) {
            for (int xx = Math.max(0, x - 1); xx <= Math.min(width - 1, x + 1); xx++) {
                if (kind[zz * width + xx] == HydrologyInput.OCEAN) return true;
            }
        }
        return false;
    }
}
