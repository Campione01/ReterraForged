package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OwnedNodesTest {
    /** Tiles of random flags with few holes, so the aprons of neighbours disagree and every read has to pick the right tile. */
    private static FluvialReader reader(double originX, double originZ, double spacing, Random random) {
        int width = 2 * StoredForm.TILE + 40, height = StoredForm.TILE + 30;
        var header = new StoredForm.Header(StoredForm.VERSION, originX, originZ, spacing, width, height, 63, new ReadParameters());
        var tiles = new StoredForm.Tile[6];
        for (int i = 0; i < tiles.length; i++) {
            byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
            Arrays.fill(flags, (byte) StoredForm.OWNED);
            for (int k = 0; k < 12; k++) flags[random.nextInt(flags.length)] = 0;
            tiles[i] = new StoredForm.Tile(i % 3, i / 3, new short[flags.length], null, flags, null);
        }
        var channels = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0],
            new float[0], new int[0], new int[0], new byte[0], new float[0], new int[0], -64, -64, 5, 5, new int[26], new int[0]);
        return new FluvialReader(new StoredForm(header, tiles, channels));
    }

    @Test
    void aBoxIsOwnedByItsNodesExactlyWhenEveryBlockIs() {
        var random = new Random(7);
        int owned = 0, open = 0, outside = 0;
        for (double spacing : new double[]{1, 4, 8}) {
            double originX = -3 * spacing, originZ = 1000 + (spacing == 1 ? 0 : 0.5 * spacing);
            try (var reader = reader(originX, originZ, spacing, random)) {
                for (int box = 0; box < 300; box++) {
                    int side = 1 + random.nextInt(48);
                    int x = (int) originX - 8 + random.nextInt((int) (300 * spacing));
                    int z = (int) originZ - 8 + random.nextInt((int) (165 * spacing));
                    boolean every = true;
                    for (int dz = 0; dz < side; dz++) for (int dx = 0; dx < side; dx++) every &= reader.owned(x + dx, z + dz);
                    int[] checks = {0};
                    assertEquals(every, reader.ownsNodes(x, z, x + side, z + side, () -> checks[0]++));
                    assertTrue(checks[0] <= side);
                    if (every) owned++;
                    else if (reader.owned(x, z)) open++;
                    else outside++;
                }
            }
        }
        assertTrue(owned > 100 && open > 100 && outside > 20, owned + " " + open + " " + outside);
    }
}
