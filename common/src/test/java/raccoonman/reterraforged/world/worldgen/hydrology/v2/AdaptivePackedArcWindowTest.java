package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AdaptivePackedArcWindowTest {
    @Test
    void secondSectorPublishesTheAdjacentRecordsAndParallelReadersRetainBothWords() {
        int shift = AdaptivePackedArcWindow.sectorShift(15, 6), sector = 1 << shift, sectors = 128;
        var source = new Words();
        var window = new AdaptivePackedArcWindow(source, sector * sectors, 32, shift, SolveControl.NONE);
        int base = 20 * sector;
        check(window, base + 2 * sector + 17);
        assertEquals(List.of(new Span(base + 2 * sector, sector)), source.transfers);
        check(window, base + 19);
        assertEquals(List.of(new Span(base + 2 * sector, sector), new Span(base, 4 * sector)), source.transfers);
        for (int i = 0; i < 4 * sector; i++) check(window, base + (i * 53 % (4 * sector)));
        assertEquals(2, source.transfers.size());
        check(window, 61 * sector + 7);
        assertEquals(new Span(61 * sector, sector), source.transfers.getLast());
        // Repeated stripe conflicts across mixed raw words and every pair of columns.
        try (var rows = new RowParallel(4)) {
            rows.forTasks(8, task -> {
                for (int i = 0; i < 512; i++) {
                    int edge = (((13 * i + 7 * task) % sectors) * sector) + ((11 * i + task) % sector);
                    check(window, edge);
                }
            });
        }
    }

    private static void check(AdaptivePackedArcWindow window, int edge) {
        for (int column = 0; column < 3; column++) {
            assertEquals(raw(edge, column), window.word(edge, column));
            int next = (column + 1) % 3;
            assertEquals(((long) raw(edge, column) << 32) | Integer.toUnsignedLong(raw(edge, next)),
                window.pair(edge, column, next));
        }
    }

    private static int raw(int edge, int column) {
        return Integer.rotateLeft(edge * 0x9e3779b9, 9 * column + 1) ^ (0x7fc01003 * (column + 1));
    }

    private record Span(int first, int count) {}

    private static final class Words implements AdaptiveArcStorage.Packed {
        final List<Span> transfers = new ArrayList<>();
        public int readBlockEdges() { return 64; }
        public long workspaceBytes() { return 0; }
        public boolean append(int first, int[] other, int[] geometry, float[] elevation) { throw new AssertionError(); }
        public void read(int first, int[] other, int[] geometry, float[] elevation) { throw new AssertionError(); }
        public void readPacked(int first, int count, byte[] destination) {
            transfers.add(new Span(first, count));
            var out = ByteBuffer.wrap(destination);
            for (int edge = first; edge < first + count; edge++) {
                out.putInt(raw(edge, 0)).putInt(raw(edge, 1)).putInt(raw(edge, 2));
            }
        }
    }
}
