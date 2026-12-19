package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Quantizer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class PublicationColumnsTest {
    private static final Quantizer LEVELS = new Quantizer() {
        @Override public int solidTopY(double ground) { return (int) Math.floor(ground); }
        @Override public int waterTopY(double water) { return (int) Math.floor(water); }
    };

    @Test
    void shuffledDuplicatesKeepTheLastDoubleWithoutGrowingAndPackInSignedOrder() throws IOException {
        int count = 64 * 96;
        var account = new Account();
        try (var columns = new PublicationColumns(account); var reader = reader()) {
            assertSame(BlockFacts.EMPTY, columns.finish(BlockFacts.EMPTY, reader, LEVELS, SolveControl.NONE));
            for (int i = 0; i < count; i++) {
                int j = i * 2053 % count;
                columns.consume(j % 64 - 32, j / 64 - 48, 120.0);
            }
            long retained = 80 + Lease.array(8L * 8) + 6 * page(1024);
            assertEquals(retained, account.consumed);
            int grants = account.grants;
            var expected = new ArrayList<Column>();
            for (int j = 0; j < count; j++) {
                int x = j % 64 - 32, z = j / 64 - 48;
                columns.consume(x, z, Math.nextDown(86.0 + (j & 7)));
                expected.add(dry(x, z, 85 + (j & 7)));
            }
            assertEquals(grants, account.grants);
            var merged = columns.finish(BlockFacts.EMPTY, reader, LEVELS, SolveControl.NONE);
            assertArrayEquals(PackedBlockFactsTest.encoded(BlockFacts.of(expected)), PackedBlockFactsTest.encoded(merged));
            assertEquals(retained, account.consumed);
            assertEquals(merged.columnBytes(), account.material);
        }
        assertEquals(0, account.consumed);
        assertEquals(0, account.pending);
    }

    @Test
    @ResourceLock(Resources.SYSTEM_ERR)
    void promotionsKeepAcceptedFactsAndOnlyChangedChunksAreReported() throws IOException {
        var account = new Account();
        var first = dry(Integer.MIN_VALUE, Integer.MIN_VALUE, 97);
        var last = dry(Integer.MAX_VALUE, Integer.MAX_VALUE, 103);
        var untouched = section(0, -1, true);
        var accepted = dry(2, -1, 104);
        var input = pack(account, first, sediment(true), section(-1, -1, true), untouched, accepted, last);
        var expected = BlockFacts.of(List.of(first, dry(-16, -16, 88), sediment(false),
            new Column(-2, -3, 50, 63, WetKind.SEA, Material.BASE, 0, NO_KEY, false, NO_KEY, null, List.of()),
            section(-1, -1, false), untouched, accepted, dry(2, 1, 87), dry(1, 2, 83), last));
        var log = new ByteArrayOutputStream();
        var original = System.err;
        String property = "rtf.fluvial.publicationMetrics";
        String previous = System.getProperty(property);
        try (var columns = new PublicationColumns(account); var reader = reader();
             var capture = new PrintStream(log, true, StandardCharsets.UTF_8)) {
            System.setErr(capture);
            columns.consume(last.x(), last.z(), 112);
            columns.consume(2, 1, 87.25);
            columns.consume(-1, -1, 109);
            columns.consume(-16, -16, 99);
            columns.consume(-15, -16, 96);
            columns.consume(2, -1, 107);
            columns.consume(-2, -3, 50.5);
            columns.consume(first.x(), first.z(), 113);
            columns.consume(-16, -16, 88.75);
            columns.consume(1, 2, 83.25);
            System.setProperty(property, "false");
            var plain = columns.finish(input, reader, LEVELS, SolveControl.NONE);
            assertEquals(0, log.size());
            assertEquals(plain.columnBytes(), account.material);
            assertArrayEquals(PackedBlockFactsTest.encoded(expected), PackedBlockFactsTest.encoded(plain));

            System.setProperty(property, "true");
            var again = pack(account, first, sediment(true), section(-1, -1, true), untouched, accepted, last);
            var reported = columns.finish(again, reader, LEVELS, SolveControl.NONE);
            assertEquals(account.peak, PublicationColumns.storageBound(8));
            assertEquals(plain.columnBytes() + reported.columnBytes(), account.material);
            assertArrayEquals(PackedBlockFactsTest.encoded(plain), PackedBlockFactsTest.encoded(reported));
            assertEquals(List.of("RTF_FROZEN_CHUNK -1 -1 1 1 1 1", "RTF_FROZEN_CHUNK 0 0 2 0 0 0"),
                log.toString(StandardCharsets.UTF_8).lines().toList());
        } finally {
            System.setErr(original);
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
        assertEquals(0, account.consumed);
        assertEquals(0, account.pending);
    }

    @Test
    void cancelledRehashRetriesFromDenseRowsBeforeUpdatingADuplicate() {
        var account = new Account();
        var control = new SolveControl() {
            int remaining;
            @Override public boolean cancelled() { return remaining > 0 && --remaining == 0; }
            @Override public void progress(String stage, double fraction) {}
        };
        try (var columns = new PublicationColumns(account, control); var reader = reader()) {
            int count = 15 * 1024;
            for (int i = 0; i < count; i++) columns.consume(i % 128 - 64, i / 128 - 64, 86.25);
            // Page 16 needs two checks to clear the heads and two to relink the old rows.
            control.remaining = 4;
            assertThrows(CancellationException.class, () -> columns.consume(-64, 56, 91));
            int grants = account.grants;
            // The last row was not relinked. Even a duplicate must rebuild before lookup.
            control.remaining = 2;
            assertThrows(CancellationException.class, () -> columns.consume(63, 55, 92));
            columns.consume(63, 55, 93);
            assertEquals(grants, account.grants);
            var result = columns.finish(BlockFacts.EMPTY, reader, LEVELS, SolveControl.NONE);
            assertEquals(count, result.columns().size());
            assertEquals(93, result.column(63, 55).solidTopY());
            assertNull(result.column(-64, 56));
            control.remaining = 2;
            assertThrows(CancellationException.class, () -> columns.consume(-64, -64, 94));
        }
        assertEquals(0, account.pending);
        assertEquals(0, account.consumed);
    }

    @Test
    void boundsCoverPageAndDirectoryGrowthAndTheSecondMaterialTable() {
        var account = new Account();
        var input = pack(account, sediment(false));
        try (var columns = new PublicationColumns(account); var reader = reader()) {
            assertEquals(account.peak, PublicationColumns.storageBound(0));
            for (int i = 0; i < 513; i++) columns.consume(i % 32 - 16, i / 32, 86.25);
            assertEquals(account.peak, PublicationColumns.storageBound(513));
            var merged = columns.finish(input, reader, LEVELS, SolveControl.NONE);
            long writer = PublicationColumns.mergeBound(merged.columns().size(), merged.encodedBytes() - Integer.BYTES);
            assertTrue(account.materialPeak >= input.columnBytes() + merged.columnBytes());
            assertTrue(account.materialPeak <= input.columnBytes() + writer);
        }
        // At page 1025 the old directory alone is larger than the sort or report workspace.
        long doubling = 80 + Lease.array(8L * 1024) + Lease.array(8L * 2048) + 1025 * page(1024);
        assertEquals(doubling, PublicationColumns.storageBound(1024L * 1024 + 1));
    }

    @Test
    void boundsRespectTheSlotAndFrameLimitsWithoutDroppingMaterialSpans() {
        assertThrows(IllegalArgumentException.class, () -> PublicationColumns.storageBound(-1));
        assertThrows(IllegalArgumentException.class, () -> PublicationColumns.mergeBound(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> PublicationColumns.mergeBound(0, -1));
        assertEquals(PublicationColumns.storageBound(Integer.MAX_VALUE), PublicationColumns.storageBound(Long.MAX_VALUE));
        assertEquals(0, PublicationColumns.mergeBound(0, Integer.MAX_VALUE));
        assertEquals(0, PublicationColumns.mergeBound(Long.MAX_VALUE, 0));
        assertEquals(BlockFacts.packedBound(Integer.MAX_VALUE / 47, Integer.MAX_VALUE),
            PublicationColumns.mergeBound(Long.MAX_VALUE, Long.MAX_VALUE));
        assertTrue(PublicationColumns.mergeBound(4096, 4096L * 225) > PublicationColumns.mergeBound(4096, 4096L * 47));
    }

    @Test
    void growthAndSortRefusalLeaveExistingRowsAndInputFunded() {
        var account = new Account();
        var input = pack(account, dry(32, 0, 95));
        var columns = new PublicationColumns(account);
        try (columns; var reader = reader()) {
            for (int x = 15; x >= 0; x--) columns.consume(x, 0, 81.5);
            long before = account.consumed;
            account.deny = true;
            assertThrows(CancellationException.class, () -> columns.consume(16, 0, 90));
            assertEquals(before, account.consumed);
            columns.consume(0, 0, 84);
            account.deny = false;
            columns.consume(16, 0, 90);
            assertEquals(before + page(32), account.peak);
            assertEquals(before + page(32) - page(16), account.consumed);

            long held = account.consumed;
            account.deny = true;
            assertThrows(CancellationException.class, () -> columns.finish(input, reader, LEVELS, SolveControl.NONE));
            account.deny = false;
            var cancel = new SolveControl() {
                @Override public boolean cancelled() { return account.consumed > held; }
                @Override public void progress(String stage, double fraction) {}
            };
            assertThrows(CancellationException.class, () -> columns.finish(input, reader, LEVELS, cancel));
            assertEquals(held, account.consumed);
            assertEquals(input.columnBytes(), account.material);
            columns.consume(1, 0, 88);
            var result = columns.finish(input, reader, LEVELS, SolveControl.NONE);
            assertEquals(18, result.columns().size());
            assertEquals(84, result.column(0, 0).solidTopY());
            assertEquals(88, result.column(1, 0).solidTopY());
            assertEquals(90, result.column(16, 0).solidTopY());
            assertEquals(result.columnBytes(), account.material);
        }
        columns.close();
        assertThrows(IllegalStateException.class, () -> columns.consume(0, 0, 91));
        assertEquals(0, account.consumed);
        assertEquals(0, account.pending);
    }

    @Test
    void descriptiveBedsCanBeDressedDuringTheMergeButAnEditRequiresAllContacts() {
        var account = new Account();
        var bed = new Column(0, 0, 80, 83, WetKind.RIVER, Material.BASE, 0, NO_KEY, false, 6,
            new BlockFacts.Section(90, 81, -0.0, 1.5), List.of(), true);
        try (var columns = new PublicationColumns(account); var reader = reader()) {
            columns.consume(-15, -16, 93);
            columns.consume(3, 1, 98);
            assertNull(columns.descriptions(BlockFacts.of(List.of(dry(-1, -1, 89))), reader, LEVELS, SolveControl.NONE));
            var facts = columns.descriptions(BlockFacts.of(List.of(sediment(true), bed)), reader, LEVELS, SolveControl.NONE);
            assertEquals(sediment(false), facts.column(-15, -16));
            assertEquals(Material.BED_GRAVEL, facts.column(0, 0).material());
            assertTrue(facts.column(0, 0).sectionOnly());
            assertEquals(98, facts.column(3, 1).solidTopY());
            assertEquals(facts.columnBytes(), account.material);
        }
    }

    private static FluvialReader reader() {
        var header = new StoredForm.Header(StoredForm.VERSION, -64, -64, 1, 128, 128, 63, new ReadParameters());
        byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
        var channels = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0],
            new float[0], new int[0], new int[0], new byte[0], new float[0], new int[0], -64, -64, 4, 4, new int[17], new int[0]);
        return new FluvialReader(new StoredForm(header, new StoredForm.Tile[]{tile}, channels));
    }

    private static Column dry(int x, int z, int y) {
        return new Column(x, z, y, NO_Y, WetKind.DRY, Material.BASE, 0, NO_KEY, false, NO_KEY, null, List.of());
    }

    private static Column sediment(boolean descriptive) {
        return new Column(-15, -16, 93, NO_Y, WetKind.DRY, Material.TALUS, 2, 7, false, NO_KEY, null,
            List.of(new BlockFacts.Face(0, 92, 93, Material.TALUS, 7)),
            List.of(new BlockFacts.Layer(Material.TALUS, 7, 92, 93)), false, descriptive);
    }

    private static Column section(int x, int z, boolean descriptive) {
        return new Column(x, z, 80, 83, WetKind.RIVER, Material.BASE, 0, NO_KEY, true, 6,
            new BlockFacts.Section(90, 81, -0.0, 1.5), List.of(), descriptive);
    }

    private static BlockFacts pack(Account account, Column... rows) {
        try (var output = new BlockFacts.Packer(rows.length, account, "block-material")) {
            for (var row : rows) output.add(row);
            return output.finish();
        }
    }

    private static long page(int slots) {
        return 64 + 2 * Lease.array(8L * slots) + 2 * Lease.array(4L * slots);
    }

    private static final class Account implements Lease {
        long pending, consumed, material, peak, materialPeak;
        int grants;
        boolean deny;

        @Override public void reserveRequired(String part, long bytes) {
            assertEquals(0, pending);
            assertTrue(bytes > 0);
            if (deny) throw new CancellationException();
            pending = bytes;
            grants++;
        }

        @Override public void allocated(String part, long bytes) {
            assertEquals(pending, bytes);
            pending = 0;
            change(part, bytes);
        }

        @Override public void retire(String part, long bytes) {
            assertTrue(bytes > 0);
            change(part, -bytes);
        }

        private void change(String part, long delta) {
            switch (part) {
                case "publication-consumed" -> consumed += delta;
                case "block-material" -> material += delta;
                default -> fail(part);
            }
            peak = Math.max(peak, consumed);
            materialPeak = Math.max(materialPeak, material);
            assertTrue(consumed >= 0 && material >= 0);
        }
    }
}
