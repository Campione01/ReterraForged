package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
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
    void boundsCoverPageAndDirectoryGrowthAndChargeSharedMaterialOnce() {
        var account = new Account();
        var input = pack(account, sediment(false));
        try (var columns = new PublicationColumns(account); var reader = reader()) {
            assertEquals(account.peak, PublicationColumns.storageBound(0));
            for (int i = 0; i < 513; i++) columns.consume(i % 32 - 16, i / 32, 86.25);
            assertEquals(account.peak, PublicationColumns.storageBound(513));
            var merged = columns.finish(input, reader, LEVELS, SolveControl.NONE);
            long writer = PublicationColumns.mergeBound(merged.columns().size(), merged.encodedBytes() - Integer.BYTES);
            long extra = PublicationColumns.pageMergeBytes(input.columns().size(), merged.columns().size());
            assertEquals(input.columnBytes() + extra, merged.columnBytes());
            assertEquals(merged.columnBytes(), account.materialPeak);
            assertEquals(account.materialPeak, account.material);
            assertTrue(account.materialPeak <= input.columnBytes() + writer);
        }
        // At page 1025 the old directory alone is larger than the sort or report workspace.
        long doubling = 80 + Lease.array(8L * 1024) + Lease.array(8L * 2048) + 1025 * page(1024);
        assertEquals(doubling, PublicationColumns.storageBound(1024L * 1024 + 1));
    }

    @Test
    void boundsRespectTheSlotAndFrameLimitsWithoutDroppingMaterialSpans() {
        assertThrows(IllegalArgumentException.class, () -> PublicationColumns.pageMergeBytes(2, 1));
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

    // The edge runs include complete 64-bit insertion words. In the interior alternate
    // insertions, accepted placements, promoted surveys and unchanged descriptive rows.
    private static boolean added(int i, int total) {
        return i < 128 || i >= total - 128 || (i & 1) != 0;
    }

    private static boolean consumed(int i, int total) {
        return added(i, total) || (i & 8) == 0;
    }

    private static Column dressed(int i) {
        int x = i % 120 - 60, z = i / 120 - 60;
        return switch (i & 6) {
            case 0 -> section(x, z, true);
            case 2 -> new Column(x, z, 93, NO_Y, WetKind.DRY, Material.TALUS, 2, 7, false, NO_KEY, null,
                List.of(new BlockFacts.Face(0, 92, 93, Material.TALUS, 7)),
                List.of(new BlockFacts.Layer(Material.COLLUVIAL_SLOPE, 8, 91, 91),
                    new BlockFacts.Layer(Material.TALUS, 7, 92, 93)), false, true);
            case 4 -> dry(x, z, 107);
            default -> section(x, z, false);
        };
    }

    private static StoredFormFiles.Written persist(HydrologyArtifactStore store, StoredForm form) throws IOException {
        return StoredFormFiles.write(store, 42L, ArtifactFingerprint.hashUtf8("merge input"),
            ArtifactFingerprint.hashUtf8("merge settings"), "1".repeat(32), 256,
            ArtifactFingerprint.hashUtf8("merge provenance"), form);
    }

    // Model the previous ordered Packer on the same input. Keep only its files and
    // release the temporary copy's charge before the production merge starts.
    private static long reference(HydrologyArtifactStore store, StoredForm core, BlockFacts input,
                                  Account account, int total) throws IOException {
        try (var full = new BlockFacts.Packer(total, account, "block-material")) {
            int j = 0;
            for (int i = 0; i < total; i++) {
                if (added(i, total)) {
                    full.add(dry(i % 120 - 60, i / 120 - 60, 88));
                    continue;
                }
                var row = input.columns().get(j);
                if (consumed(i, total) && !row.overridesPlacement()) {
                    full.add(new Column(row.x(), row.z(), row.solidTopY(), row.waterTopY(), row.wet(), row.material(),
                        row.materialDepth(), row.materialSource(), row.bareBedrock(), row.geometrySource(),
                        row.section(), row.faces(), row.layers()));
                } else full.copy(input, j);
                j++;
            }
            var copy = full.finish();
            long live = account.consumed + account.material;
            persist(store, core.withBlockFacts(copy));
            account.retire("block-material", copy.columnBytes());
            return live;
        }
    }

    @Test
    void pageMergePreservesPublishedFilesAndRejectsOneLostPromotion(
            @TempDir(cleanup = CleanupMode.NEVER) Path directory) throws IOException {
        var original = new HydrologyArtifactStore(directory.resolve("original"), ArtifactLimits.PREVIEW,
            HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
        var current = new HydrologyArtifactStore(directory.resolve("current"), ArtifactLimits.PREVIEW,
            HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
        var core = flat();
        int total = 120 * 120, n = (total - 256) / 2;
        var account = new Account();
        try (var publication = new PublicationColumns(account); var reader = new FluvialReader(core)) {
            BlockFacts input;
            try (var source = new BlockFacts.Packer(n, account, "block-material")) {
                for (int i = 0; i < total; i++) if (!added(i, total)) source.add(dressed(i));
                input = source.finish();
            }
            for (int i = total - 1; i >= 0; i--) {
                if (consumed(i, total)) publication.consume(i % 120 - 60, i / 120 - 60, 88.75);
            }
            long before = reference(original, core, input, account, total);
            assertEquals(input.columnBytes(), account.material);
            long stable = account.consumed;
            var merged = publication.finish(input, reader, LEVELS, SolveControl.NONE);
            long after = account.consumed + account.material;
            assertEquals(stable, account.consumed);
            assertEquals(total, merged.columns().size());
            assertEquals(input.columnBytes() + PublicationColumns.pageMergeBytes(n, total), account.material);
            assertEquals(merged.columnBytes(), account.material);
            assertEquals(0, account.pending);
            assertTrue(after < before);
            System.out.println("WP19 merge input=" + n + " union=" + total + " shared=" + input.columnBytes()
                + " consumed=" + stable + " directory=" + PageMerge.directoryBytes(total)
                + " before=" + before + " after=" + after + " delta=" + (after - before));

            var result = core.withBlockFacts(merged);
            var keys = persist(current, result);
            for (var key : List.of(keys.raster(), keys.vectors())) {
                assertEquals(-1L, Files.mismatch(original.directory().resolve(key.fileName()),
                    current.directory().resolve(key.fileName())), key.fileName());
            }
            var baseline = StoredFormFiles.read(original, ArtifactLimits.PREVIEW, keys.raster(), keys.vectors());
            var decoded = StoredFormFiles.read(current, ArtifactLimits.PREVIEW, keys.raster(), keys.vectors());
            assertEquals(ContentHash.of(baseline), ContentHash.of(result));
            assertEquals(ContentHash.of(result), ContentHash.of(decoded));
            assertEquals(baseline.blockFacts().columns(), decoded.blockFacts().columns());
            assertEquals(decoded.blockFacts().columns(), merged.columns());
            var sample = new BlockSample();
            for (int i = total - 1; i >= 0; i--) {
                var c = decoded.blockFacts().columns().get(i);
                assertEquals(c, merged.column(c.x(), c.z(), sample));
            }
            try (var raster = current.openRaster(keys.raster())) {
                var verified = StoredFormFiles.verificationView(current, raster, keys, result, () -> false,
                    StoredFormFiles.GrantObserver.NONE);
                assertEquals(keys.storedFormHash().value(), ContentHash.of(verified));
                // Undo the first sectionOnly promotion without changing its bed, water or material.
                var altered = new ArrayList<>(merged.columns());
                assertTrue(altered.set(128, input.columns().getFirst()).overridesPlacement());
                var wrong = core.withBlockFacts(BlockFacts.of(altered));
                var failure = assertThrows(RequiredArtifactException.class, () ->
                    StoredFormFiles.verificationView(current, raster, keys, wrong, () -> false, StoredFormFiles.GrantObserver.NONE));
                assertEquals("Stored fluvial form content hash does not match", failure.getMessage());
            }
        }
    }

    /** The additions from lanes belong to the way of the merge, not to its result. */
    private record Merge(byte[] first, byte[] second, List<String> report, long peak, String refusal, long fromLanes) {
        /** Added dry and wet columns over all reported chunks. */
        long additions() {
            return report.stream().map(line -> line.split(" ")).mapToLong(part -> Long.parseLong(part[3]) + Long.parseLong(part[4])).sum();
        }

        @Override public boolean equals(Object other) {
            return other instanceof Merge m && Arrays.equals(first, m.first) && Arrays.equals(second, m.second)
                && report.equals(m.report) && peak == m.peak && refusal.equals(m.refusal);
        }

        @Override public int hashCode() { return Arrays.hashCode(first); }
    }

    /** Two merges of one consumed set, the second after a late column, and one that has to refuse. */
    private static Merge merges(RowParallel rows, int lanes) throws IOException {
        int total = 120 * 120;
        var account = new Account();
        var log = new ByteArrayOutputStream();
        var original = System.err;
        byte[] first, second;
        long peak;
        try (var columns = new PublicationColumns(account); var reader = reader();
             var capture = new PrintStream(log, true, StandardCharsets.UTF_8)) {
            System.setErr(capture);
            for (int k = 0; k < total; k++) {
                int i = k * 7919 % total;
                if (i % 16 != 1) columns.consume(i % 120 - 60, i / 120 - 60, 60 + i % 97 + 0.5);
            }
            first = PackedBlockFactsTest.encoded(columns.finish(every4th(account), reader, LEVELS, SolveControl.NONE, rows, lanes));
            columns.consume(1 - 60, -60, 91.25);
            second = PackedBlockFactsTest.encoded(columns.finish(every4th(account), reader, LEVELS, SolveControl.NONE, rows, lanes));
            peak = account.peak;
        } finally {
            System.setErr(original);
        }
        assertEquals(0, account.consumed);
        assertEquals(0, account.pending);
        try (var columns = new PublicationColumns(account); var reader = reader()) {
            for (int x = -60; x < 60; x++) columns.consume(x, 7, 80);
            columns.consume(-300, 9, 80);
            columns.consume(200, 8, 80);
            var refusal = assertThrows(IllegalStateException.class,
                () -> columns.finish(every4th(account), reader, LEVELS, SolveControl.NONE, rows, lanes));
            String lanesLine = "RTF_MERGE_LANES additions=";
            var lines = log.toString(StandardCharsets.UTF_8).lines().collect(Collectors.partitioningBy(line -> line.startsWith(lanesLine)));
            return new Merge(first, second, lines.get(false), peak, refusal.getMessage(),
                lines.get(true).stream().mapToLong(line -> Long.parseLong(line.substring(lanesLine.length()))).sum());
        }
    }

    private static BlockFacts every4th(Account account) {
        try (var source = new BlockFacts.Packer(120 * 120 / 4, account, "block-material")) {
            for (int i = 0; i < 120 * 120; i += 4) source.add(dressed(i + (i >> 2 & 3)));
            return source.finish();
        }
    }

    @Test
    @ResourceLock(Resources.SYSTEM_ERR)
    void workersMergeTheSameBytesTheSameReportAndTheSameRefusal() throws IOException {
        String property = "rtf.fluvial.publicationMetrics";
        String previous = System.getProperty(property);
        System.setProperty(property, "true");
        try {
            var expected = merges(null, 0);
            assertEquals("Invalid resolved publication column at 200, 8", expected.refusal);
            assertFalse(Arrays.equals(expected.first, expected.second));
            assertTrue(expected.report.size() > 100);
            assertEquals(0, expected.fromLanes);
            for (int threads : new int[]{1, 16}) {
                try (var rows = new RowParallel(threads)) {
                    var merged = merges(rows, threads);
                    assertEquals(expected, merged);
                    assertEquals(expected.additions(), merged.fromLanes);
                }
            }
        } finally {
            if (previous == null) System.clearProperty(property);
            else System.setProperty(property, previous);
        }
    }

    /** Few consumed columns in 14,000 accepted rows, so whole index words and pages lie between two of them. */
    private static BlockFacts sparse(RowParallel rows, List<Integer> checks) throws IOException {
        int total = 120 * 120;
        var account = new Account();
        var asked = new AtomicInteger();
        var control = new SolveControl() {
            @Override public boolean cancelled() {
                asked.incrementAndGet();
                return false;
            }
            @Override public void progress(String stage, double fraction) {}
        };
        try (var columns = new PublicationColumns(account); var reader = reader()) {
            BlockFacts input;
            try (var source = new BlockFacts.Packer(total - 400, account, "block-material")) {
                for (int i = 100; i < total - 300; i++) source.add(dressed(i));
                input = source.finish();
            }
            // Two promotions in one word, one at both ends of a page, additions only before and behind all rows.
            for (int i : new int[] {4, 5, 99, 100, 101, 163, 164, 4195, 4196, 8291, 8292, 9000, total - 301, total - 300, total - 1}) {
                columns.consume(i % 120 - 60, i / 120 - 60, 88.75);
            }
            var merged = columns.finish(input, reader, LEVELS, control, rows, rows == null ? 0 : rows.threads());
            assertEquals(total - 400 + 5, merged.columns().size());
            assertEquals(merged.columnBytes(), account.material);
            for (int i = 0; i < merged.columns().size(); i++) {
                var row = merged.columns().get(i);
                assertEquals(row, merged.column(row.x(), row.z()));
            }
            checks.add(asked.get());
            return merged;
        }
    }

    @Test
    void longRunsBetweenConsumedColumnsKeepBytesAndCancellationPoints() throws IOException {
        var checks = new ArrayList<Integer>();
        var expected = sparse(null, checks);
        byte[] bytes = PackedBlockFactsTest.encoded(expected);
        for (int threads : new int[] {2, 16}) {
            try (var rows = new RowParallel(threads)) {
                var merged = sparse(rows, checks);
                assertArrayEquals(bytes, PackedBlockFactsTest.encoded(merged));
                // Rows by number and ranges use the ranks of the directory, which the full write does not need.
                assertEquals(expected.columns(), merged.columns());
                PackedBlockFactsTest.assertRanges(bytes, merged);
            }
        }
        // The scans before the merge belong to the workers, which leave the control to the coordinator.
        assertEquals(checks.get(1), checks.get(2));
        assertTrue(checks.get(1) >= 5 + 2, "one check for each addition and each 8,192 rows");
    }

    private static FluvialReader reader() {
        return new FluvialReader(flat());
    }

    private static StoredForm flat() {
        var header = new StoredForm.Header(StoredForm.VERSION, -64, -64, 1, 128, 128, 63, new ReadParameters());
        byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
        var channels = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0],
            new float[0], new int[0], new int[0], new byte[0], new float[0], new int[0], -64, -64, 5, 5, new int[26], new int[0]);
        return new StoredForm(header, new StoredForm.Tile[]{tile}, channels);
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
