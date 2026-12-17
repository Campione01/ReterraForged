package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.PriorityQueue;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdaptiveFloodQueueTest {
    private record Entry(float level, int slot) {}

    @Test
    void radixMatchesEveryLiveHeapPopAcrossDecreasesAndNewSmallerPlateauSlots() {
        int count = 131_117;
        var levels = new float[count];
        Arrays.fill(levels, Float.POSITIVE_INFINITY);
        var previous = new int[count];
        var next = new int[count];
        var bits = new int[count];
        Arrays.fill(bits, 0x5a5a5a5a); // Stable-surface classification occupies the scratch until the last sample.
        var queue = new AdaptiveFloodQueue.Radix(levels, previous, next, bits,
            new AdaptiveFlowStorage.Budget(ignored -> {}), SolveControl.NONE);
        var reference = new PriorityQueue<Entry>((a, b) -> a.level == b.level
            ? Integer.compare(a.slot, b.slot) : Float.compare(a.level, b.level));
        offer(queue, levels, reference, 32_769, +0.0f);
        offer(queue, levels, reference, 65_535, -0.0f);
        var random = new Random(0x5ca1ab1e);
        // This family exercises all four radix bytes, high-byte signed levels, subnormals and very wide plateaus.
        for (int slot = 2; slot < count; slot += 7) {
            if (slot == 32_769 || slot == 65_535) continue;
            int raw = random.nextInt();
            float value = Float.intBitsToFloat(raw);
            if (!Float.isFinite(value) || value == 0.0f) value = 1.0f;
            if (slot % 13 == 0) value = -19.5f;
            offer(queue, levels, reference, slot, value);
            if ((slot & 3) == 0) offer(queue, levels, reference, slot, Math.nextDown(value));
        }
        offer(queue, levels, reference, 31, Float.MAX_VALUE);
        offer(queue, levels, reference, 33, -Float.MAX_VALUE);
        queue.finishSamples();
        int popped = 0;
        boolean injected = false;
        while (!reference.isEmpty()) {
            Entry want = reference.remove();
            if (want.level != levels[want.slot]) continue;
            assertFalse(queue.isEmpty());
            int actual = queue.pop();
            assertEquals(want.slot, actual);
            assertEquals(Float.floatToRawIntBits(want.level), Float.floatToRawIntBits(levels[actual]));
            if (actual == 32_769) {
                offer(queue, levels, reference, 1, -0.0f);
                offer(queue, levels, reference, 31, +0.0f);
                injected = true;
            }
            int target = random.nextInt(count);
            if ((popped++ & 15) == 0 && levels[target] > want.level) offer(queue, levels, reference, target, want.level);
        }
        assertTrue(injected);
        assertTrue(queue.isEmpty());
        assertArrayEquals(new int[count], previous);
        assertArrayEquals(new int[count], next);
        assertEquals(0x5a5a5a5a, bits[count - 1]); // Only the hierarchical summary used a prefix.
        assertTrue(AdaptiveFloodQueue.Radix.BYTES <= 2 * AdaptiveFlowStorage.arrayBytes(4L * 1024));
    }

    private static void offer(AdaptiveFloodQueue queue, float[] levels, PriorityQueue<Entry> reference, int slot, float level) {
        float old = levels[slot];
        if (!(level < old)) return;
        levels[slot] = level;
        queue.push(slot, old, level);
        reference.add(new Entry(level, slot));
    }
}
