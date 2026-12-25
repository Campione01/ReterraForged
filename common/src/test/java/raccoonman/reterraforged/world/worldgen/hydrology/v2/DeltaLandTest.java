package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DeltaLandTest {
    private static final int SIDE = 64, MIDDLE = 32, RADIUS = 25;

    /** A bay in the east side of a round delta, nearly half as wide as the delta. */
    private static boolean bay(int x, int z) { return x > MIDDLE - 15 && Math.abs(z - MIDDLE) < 12; }

    private static double oneBody(boolean bay) {
        var land = new BitSet();
        for (int at = 0; at < SIDE * SIDE; at++) {
            int x = at % SIDE, z = at / SIDE;
            boolean disc = (x - MIDDLE) * (x - MIDDLE) + (z - MIDDLE) * (z - MIDDLE) <= RADIUS * RADIUS;
            if (disc && !(bay && bay(x, z))) land.set(at);
        }
        return DeltaLand.oneBody(SIDE, land, new BitSet(), new BitSet());
    }

    @Test void aWideBaySetsADeltaBackAndAFullDiscIsOneBody() {
        assertEquals(1.0, oneBody(false));
        double divided = oneBody(true);
        assertTrue(divided > 0 && divided < 0.9, () -> "a wide bay counts for nothing: " + divided);
    }
}
