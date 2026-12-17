package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import java.util.concurrent.CancellationException;
import java.util.function.LongPredicate;
import org.junit.jupiter.api.Test;

class AdaptiveOffsetPagesTest {
    @Test
    void shuffledReadsPreserveEveryPrefixAndChargeActualAllocatedWords() {
        int full = 1 << 14, length = 8 * full + 75;
        var offsets = new AdaptiveOffsetPages(length);
        int[] expected = new int[length];
        int value = 1_800_000_000;
        for (int i = 0; i < length; i++) {
            value += switch (i / full) {
                case 0, 1, 2, 3 -> 1800;
                case 4 -> i % 3 == 0 ? 1 : 0;
                case 5 -> 0;
                case 7 -> 3000;
                default -> 7;
            };
            expected[i] = value;
            offsets.set(i, value);
        }
        long retained = AdaptiveIntPages.bytes(length), payload = 4L * length;
        assertEquals(retained, offsets.retainedBytes());
        assertEquals(payload, offsets.payloadBytes());
        var contacts = new AdaptiveOffsetPages(length);
        long[] witness = new long[2];
        LongPredicate admission = workspace -> {
            witness[0]++;
            witness[1] = workspace;
            assertEquals(AdaptiveIntPages.bytes(length), offsets.retainedBytes());
            assertEquals(AdaptiveIntPages.bytes(length), contacts.retainedBytes());
            return true;
        };
        long overlap = AdaptiveLeaves.arrayBytes(4L * (1 + (full / 32) * 17));
        AdaptiveOffsetPages.seal(offsets, contacts, overlap, admission, SolveControl.NONE);
        assertEquals(1, witness[0]);
        assertEquals(overlap, witness[1]);
        assertTrue(contacts.payloadBytes() < payload);
        // Independent accounting for every chosen width and the partial tail.
        int[] bits = {16, 16, 16, 16, 4, 0, 8, 32, 8};
        for (int p = 0; p < bits.length; p++) {
            if (bits[p] == 32) continue;
            int raw = Math.min(full, length - p * full);
            long encoded = 4L * (1 + Math.ceilDiv(raw, 32) * (1 + bits[p]));
            retained -= AdaptiveLeaves.arrayBytes(4L * raw) - AdaptiveLeaves.arrayBytes(encoded);
            payload -= 4L * raw - encoded;
        }
        assertEquals(retained, offsets.retainedBytes());
        assertEquals(payload, offsets.payloadBytes());
        // 4096 is coprime to the odd length, so this visits each slot exactly once.
        int slot = length - 1;
        for (int i = 0; i < length; i++) {
            assertEquals(expected[slot], offsets.get(slot));
            slot = (slot + 4096) % length;
        }
    }

    @Test
    void smallTablesRemainMutableWithoutConversionWorkspace() {
        int length = 257;
        var offsets = new AdaptiveOffsetPages(length);
        for (int i = 0; i < length; i++) offsets.set(i, i);
        AdaptiveOffsetPages.seal(offsets, new AdaptiveOffsetPages(length), 0,
            total -> fail("small tables requested workspace"), SolveControl.NONE);
        assertEquals(AdaptiveIntPages.bytes(length), offsets.retainedBytes());
        assertEquals(4L * length, offsets.payloadBytes());
        offsets.set(128, 127);
        assertEquals(127, offsets.get(128));
        assertEquals(129, offsets.get(129));
    }

    @Test
    void insufficientSavingsAndDeclinedWorkspaceKeepRawTablesWhileCancellationPropagates() {
        int length = 4 << 14;
        var offsets = new AdaptiveOffsetPages(length);
        var contacts = new AdaptiveOffsetPages(length);
        long overlap = AdaptiveLeaves.arrayBytes(4L * (1 + (length / 4 / 32) * 17));
        long retained = 2 * offsets.retainedBytes(), payload = 2 * offsets.payloadBytes();
        AdaptiveOffsetPages.seal(offsets, contacts, overlap - 1,
            total -> fail("insufficient index savings"), SolveControl.NONE);
        int[] calls = {0};
        LongPredicate decline = workspace -> {
            calls[0]++;
            assertEquals(overlap, workspace);
            return false;
        };
        AdaptiveOffsetPages.seal(offsets, contacts, overlap, decline, SolveControl.NONE);
        assertEquals(1, calls[0]);
        assertEquals(retained, offsets.retainedBytes() + contacts.retainedBytes());
        assertEquals(payload, offsets.payloadBytes() + contacts.payloadBytes());
        offsets.set(1, 7);
        contacts.set(2, 9);
        assertEquals(7, offsets.get(1));
        assertEquals(9, contacts.get(2));
        assertThrows(CancellationException.class, () -> AdaptiveOffsetPages.seal(offsets, contacts, overlap,
            total -> { throw new CancellationException(); }, SolveControl.NONE));
        assertThrows(IllegalArgumentException.class, () -> AdaptiveOffsetPages.seal(offsets, contacts, overlap,
            total -> { throw new IllegalArgumentException("unrelated failure"); }, SolveControl.NONE));
    }
}
