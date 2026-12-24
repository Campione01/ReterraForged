package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NodeRanksTest {
    @Test
    void membersAreNumberedInAscendingOrderWhateverTheOrderOfTheirAddition() {
        int n = 64 * 40 + 17;
        var random = new SplittableRandom(5);
        var ranks = new NodeRanks(n);
        assertEquals(12L * 41, NodeRanks.bytes(n));
        for (int round = 0; round < 3; round++) {
            var member = new boolean[n];
            member[0] = member[63] = member[64] = member[n - 1] = true;
            // Leave whole words empty as well.
            for (int i = 0; i < n; i++) if (i / 128 % 3 != 1 && random.nextInt(5) == 0) member[i] = true;
            for (int i = n - 1; i >= 0; i--) if (member[i]) ranks.add(i);
            int count = 0;
            for (boolean set : member) if (set) count++;
            assertEquals(count, ranks.number());
            int expected = 0;
            for (int i = 0; i < n; i++) assertEquals(member[i] ? ++expected : 0, ranks.at(i), "node " + i);
            ranks.clear();
            assertEquals(0, ranks.number());
            for (int i = 0; i < n; i++) assertEquals(0, ranks.at(i));
        }
    }
}
