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
        int[] dist = new int[n];
        java.util.Arrays.fill(dist, Integer.MAX_VALUE);
        int[] queue = new int[n];
        int head = 0;
        int tail = 0;
        for (int i = 0; i < n; i++) {
            if (kind[i] == HydrologyInput.LAND) {
                dist[i] = 0;
                queue[tail++] = i;
            }
        }
        while (head < tail) {
            int c = queue[head++];
            if (dist[c] >= ring) continue;
            int x = c % width;
            int z = c / width;
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int xx = x + dx;
                    int zz = z + dz;
                    if (xx < 0 || zz < 0 || xx >= width || zz >= height) continue;
                    int j = zz * width + xx;
                    if (dist[j] != Integer.MAX_VALUE || kind[j] != HydrologyInput.OCEAN) continue;
                    dist[j] = dist[c] + 1;
                    queue[tail++] = j;
                }
            }
        }
        for (int i = 0; i < n; i++) owned[i] = (byte) (dist[i] <= ring && kind[i] != HydrologyInput.OUTSIDE ? 1 : 0);
        return owned;
    }
}
