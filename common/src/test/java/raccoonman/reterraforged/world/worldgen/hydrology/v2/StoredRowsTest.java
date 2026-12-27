package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Section;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.PackedBlockFactsTest.encoded;

/** The frames of a stored file give exactly the rows they were written from, and what is no such frame is found out. */
class StoredRowsTest {
    private static byte[] plain(StoredRows rows, int number, StoredRows.Frame frame) {
        assertTrue(rows.write(number, frame, Long.MAX_VALUE));
        var bytes = new ByteArrayOutputStream();
        bytes.writeBytes(frame.head());
        for (int part = 0; part < frame.parts(); part++) bytes.write(frame.part(part), 0, frame.length(part));
        assertEquals(bytes.size(), StoredRows.length(frame.head()));
        return bytes.toByteArray();
    }

    private static List<byte[]> frames(StoredRows rows) {
        var frames = new ArrayList<byte[]>();
        var frame = new StoredRows.Frame();
        for (int number = 0; number < rows.frames(); number++) frames.add(plain(rows, number, frame));
        return frames;
    }

    /** With a lattice the last frame goes first. */
    private static BlockFacts read(List<byte[]> frames, int rows, StoredForm.Header lattice) {
        var reader = new StoredRows.Reader(rows, frames.size(), lattice);
        for (int i = 0; i < frames.size(); i++) {
            int number = lattice == null ? i : frames.size() - 1 - i;
            byte[] plain = Arrays.copyOf(frames.get(number), frames.get(number).length + 5); // An array that was longer for another frame.
            reader.read(number, plain, plain.length - 5);
            Arrays.fill(plain, (byte) -1);
        }
        return reader.finish();
    }

    private static List<Column> everyKind(int west, int step) {
        var rows = new ArrayList<Column>();
        for (int kind = 0; kind < 8; kind++) {
            rows.add(BlockPagesTest.other(west + kind * step, -1, 70, kind));
            rows.add(BlockPagesTest.river(west + kind * step + 1, -1, 70, 2, new Section(80, 60, 1, 0.5), 4));
        }
        return rows;
    }

    @Test
    void theRowsOfEveryFrameComeBackBitForBit() throws IOException {
        // The ends of the range of blocks lie outside every lattice.
        var corners = List.of(BlockPagesTest.other(Integer.MIN_VALUE, Integer.MIN_VALUE, 70, 6), BlockPagesTest.other(Integer.MAX_VALUE, Integer.MIN_VALUE, 70, 7),
            BlockPagesTest.other(Integer.MIN_VALUE, Integer.MAX_VALUE, 70, 5), BlockPagesTest.other(Integer.MAX_VALUE, Integer.MAX_VALUE, 70, 0));
        var one = List.of(BlockPagesTest.other(-1, -1, 70, 6));
        for (var rows : List.of(BlockPagesTest.landmass(), BlockPagesTest.fullPages(), everyKind(0, 40), everyKind(-1, 2), one, corners)) {
            var facts = BlockFacts.of(rows);
            byte[] canonical = encoded(facts);
            var stored = StoredRows.of(facts);
            assertEquals(rows.size(), stored.size());
            var frames = frames(stored);
            assertTrue(frames.size() == 1 || rows.size() > 2 * BlockSection.Rows.STEP_ROWS && frames.size() > 2, frames.size() + " frames");
            assertArrayEquals(canonical, encoded(read(frames, rows.size(), null)));
            if (rows != corners) {
                var pages = read(frames, rows.size(), BlockPagesTest.LATTICE);
                assertInstanceOf(BlockPages.class, pages.columns());
                assertArrayEquals(canonical, encoded(pages));
                // The rows of an open landmass are written as the same bytes.
                var again = frames(StoredRows.of(pages));
                for (int i = 0; i < frames.size(); i++) assertArrayEquals(frames.get(i), again.get(i));
            }
            StoredRows.Pages counted = null;
            for (int i = 0; i < frames.size(); i++) {
                byte[] plain = frames.get(i);
                var pages = stored.matches(i, plain, plain.length);
                assertNotNull(pages);
                assertNull(stored.matches(i + 1, plain, plain.length));
                counted = counted == null ? pages : counted.and(pages);
            }
            if (rows != corners) assertEquals(read(frames, rows.size(), BlockPagesTest.LATTICE).bytes(), counted.bytes(), "as the open landmass holds them");
        }
        assertEquals(0, StoredRows.of(BlockFacts.EMPTY).frames());
    }

    @Test
    void consecutiveRowsWithTheSameShapeStillComparePlaceAndBothLevels() {
        var section = new Section(80, 60, -0.0, 1.5);
        var a = BlockPagesTest.river(1, -1, 70, 2, section, 4);
        var b = BlockPagesTest.river(2, -1, 70, 2, section, 4);
        var expected = StoredRows.of(BlockFacts.of(List.of(a, b)));
        byte[] same = frames(expected).getFirst();
        assertNotNull(expected.matches(0, same, same.length));
        var moved = BlockPagesTest.river(3, -1, 70, 2, section, 4);
        byte[] shifted = frames(StoredRows.of(BlockFacts.of(List.of(a, moved)))).getFirst();
        assertNull(expected.matches(0, shifted, shifted.length));
        var higher = BlockPagesTest.river(2, -1, 70, 3, section, 4);
        byte[] raised = frames(StoredRows.of(BlockFacts.of(List.of(a, higher)))).getFirst();
        assertNull(expected.matches(0, raised, raised.length));
    }

    @Test
    void aFrameWithoutRoomIsNotWritten() {
        var rows = StoredRows.of(BlockFacts.of(BlockPagesTest.landmass()));
        var frame = new StoredRows.Frame();
        byte[] whole = plain(rows, 1, frame);
        long needed = frame.bytes();
        var second = new StoredRows.Frame();
        assertFalse(rows.write(1, second, needed / 4));
        assertTrue(second.bytes() <= needed / 4);
        assertArrayEquals(whole, plain(rows, 1, second));
    }

    @Test
    void aChangedByteIsRefusedOrFoundDifferent() throws IOException {
        var rows = everyKind(0, 40);
        var facts = BlockFacts.of(rows);
        byte[] canonical = encoded(facts);
        var stored = StoredRows.of(facts);
        byte[] plain = frames(stored).getFirst();
        int refused = 0, different = 0;
        for (int at = 0; at < plain.length; at++) {
            for (int value : new int[] {0, 1, 2, 127, 128, 255}) {
                byte[] damaged = plain.clone();
                damaged[at] = (byte) value;
                Boolean equal = null;
                try {
                    equal = stored.matches(0, damaged, damaged.length) != null;
                } catch (IllegalArgumentException | ArithmeticException invalid) {
                    refused++;
                }
                for (var lattice : new StoredForm.Header[] {null, BlockPagesTest.LATTICE}) {
                    try {
                        var read = read(List.of(damaged), rows.size(), lattice);
                        if (lattice != null) read.requireCompatible(lattice); // As every reader does before it asks for a row.
                        assertEquals(equal, Arrays.equals(canonical, encoded(read)), "byte " + at + " is " + value);
                        if (!equal) different++;
                    } catch (IllegalArgumentException | ArithmeticException invalid) {
                        assertNotEquals(true, equal, "byte " + at + " is " + value);
                    }
                }
            }
        }
        assertTrue(refused > 500 && different > 500, refused + " refused, " + different + " different");
        for (int length = 0; length < plain.length; length++) {
            byte[] cut = Arrays.copyOf(plain, length);
            assertThrows(IllegalArgumentException.class, () -> stored.matches(0, cut, cut.length));
        }
        var one = List.of(plain);
        assertThrows(IllegalArgumentException.class, () -> read(one, rows.size() + 1, null));
        assertThrows(IllegalArgumentException.class, () -> read(one, rows.size() - 1, null));
        assertThrows(IllegalArgumentException.class, () -> read(List.of(plain, plain), 2 * rows.size(), BlockPagesTest.LATTICE), "the same strip twice");
        for (int[] counts : new int[][] {{0, 1}, {-1, 1}, {1, 0}, {1, 2}, {100, StoredRows.MAX_FRAMES + 1}, {Integer.MAX_VALUE, 1}}) {
            assertThrows(IllegalArgumentException.class, () -> new StoredRows.Reader(counts[0], counts[1], null));
        }
    }
}
