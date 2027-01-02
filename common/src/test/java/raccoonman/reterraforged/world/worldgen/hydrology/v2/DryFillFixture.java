package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Map;

/** Keep the solve's placement rules and channel network, adding a controlled dry spill away from its channels. */
public final class DryFillFixture {
    private DryFillFixture() {}

    public static HydrologyResult on(HydrologyResult solved) {
        var source = solved.stored;
        var h = source.header;
        var read = h.read.copy();
        read.confinedTerrainWrites = true;
        var header = new StoredForm.Header(h.version, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, read);
        int n = h.width * h.height;
        float[] rise = new float[n], floor = new float[n];
        byte[] flags = new byte[n], extra = new byte[n];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(floor, 332);
        for (int z = 8; z < 48; z++) {
            for (int x = 8; x < 48; x++) {
                int i = z * h.width + x;
                flags[i] |= StoredForm.FILLED;
                extra[i] = StoredForm.WRITE_SUPPORT;
                rise[i] = 18;
                floor[i] = 350;
            }
        }
        var tiles = StoredForm.buildTiles(header, rise, floor, flags, new short[n], new byte[n], null, extra);
        return new HydrologyResult(false, null, new StoredForm(header, tiles, source.vectors), Map.of(), 0);
    }
}
