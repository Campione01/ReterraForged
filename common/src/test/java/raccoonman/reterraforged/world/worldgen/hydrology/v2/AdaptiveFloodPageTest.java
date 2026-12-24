package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;

class AdaptiveFloodPageTest {
    @Test
    void palettesDecodeCrossWordIndicesAndKeepPortAndFixedFlags() {
        int size = 256;
        ByteBuffer raw = ByteBuffer.allocate(12 * size);
        var encoder = new AdaptiveCrossingPalette.Encoder(size);
        for (int count : new int[]{1, 5, 73, 253}) {
            int[] expected = new int[size];
            for (int i = 0; i < size; i++) {
                int key = i % count;
                expected[i] = (1 << 21) | ((key & 1) << 20) | key;
                raw.putInt(12 * i + 4, expected[i] | ((i & 127) << CompactAdaptiveGraph.CROSS_BITS));
            }
            long bytes = encoder.index(raw.array());
            var page = encoder.finish();
            assertTrue(bytes >= page.payload());
            for (int i = 0; i < size; i++) assertEquals(expected[i], page.get(i));
        }
    }

    @Test
    void preservesEveryDirectedWordAcrossRunsWidthsAndSkippedOwners() {
        int[] anchors = {0, 64, 128, 192, 256};
        ByteBuffer raw = ByteBuffer.allocate(anchors.length * 64 * 12);
        for (int group = 0; group < anchors.length; group++) {
            for (int slot = 0; slot < 64; slot++) {
                int ownerDelta = slot / 8;
                if (group == 3 && slot >= 32) ownerDelta = CompactAdaptiveGraph.WIDE_ANCHOR;
                int pair = slot / 2;
                int other = anchors[group] + 1 + (pair << (group * 5));
                int tagged = (slot % 3 == 0) ? ~other : other;
                int height = switch (group) {
                    case 0 -> 0x43210000;
                    case 1 -> 0x43210000 + pair;
                    case 2 -> 0x43210000 + (pair << 8);
                    case 3 -> 0x43210000 + (pair << 16);
                    default -> (slot & 1) == 0 ? 0x80000000 : 0;
                };
                raw.putInt(tagged).putInt(ownerDelta << CompactAdaptiveGraph.CROSS_BITS).putInt(height);
            }
        }
        var page = AdaptiveFloodPage.encode(raw.array(), anchors, AdaptiveFloodPage.limitBytes(raw.capacity() / 12));
        assertNotNull(page);
        assertTrue(page.payload() < raw.capacity() / 2);
        assertNull(AdaptiveFloodPage.encode(raw.array(), anchors, page.bytes() - 1));
        for (int edge = 0; edge < raw.capacity() / 12; edge++) {
            int group = edge / 64, tagged = raw.getInt(12 * edge);
            assertEquals(tagged < 0, page.incoming(edge));
            int delta = (tagged ^ (tagged >> 31)) - anchors[group];
            long words = ((long) delta << 32) | Integer.toUnsignedLong(raw.getInt(12 * edge + 8));
            assertEquals(words, page.otherAndPass(edge));
            assertEquals((int) words, page.passBits(edge));
            assertEquals((edge & 1) == 1 && group < 3, page.repeatsContact(edge));
            assertEquals(group == 3 ? -1 : ((edge % 64) / 8), page.anchorDelta(edge));
        }
    }
}
