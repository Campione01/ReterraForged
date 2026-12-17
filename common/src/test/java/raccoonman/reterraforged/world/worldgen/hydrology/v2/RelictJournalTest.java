package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Ordered;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.RelictJournal;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Rows;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

class RelictJournalTest {
    private static final int LEVEL = 8;

    @Test
    void rejectedMouthsRetireEveryPageAndOnlyAcceptedRowsReachTheLog() {
        var ledger = new Ledger();
        try (var rows = new Rows(new ExactProfileAssembly.Active(), ledger);
             var dry = new Ordered(ledger, "relict-dry");
             var mouths = new Ordered(ledger, "new-mouths");
             var registered = new Ordered(ledger, "mouths")) {
            var prior = branch(Long.MIN_VALUE, 2, 1);
            var replaced = branch(0, 5, 2);
            rows.put(Long.MIN_VALUE, prior);
            rows.put(0, replaced);
            registered.put(Long.MIN_VALUE, 1);
            mouths.put(-1, 1);
            long before = ledger.live, original = rows.bytes();
            // 8,192 slots on 14 pages. The 4- and 8-reference directories both retire during growth.
            long staged = 80L + 96 + 160 + 14 * 272 + 8192 * 29;
            for (int attempt = 0; attempt < 3; attempt++) {
                long retired = ledger.retired;
                int allocations = ledger.allocations;
                var placed = RelictJournal.open(ledger, WetKind.OPEN_BRANCH, LEVEL, Long.MAX_VALUE, dry);
                try (placed) {
                    for (int key = 4095; key >= -4096; key--) placed.wet(key, -1);
                    assertEquals(staged, placed.bytes());
                    assertEquals(before + staged, ledger.live);
                    assertEquals(allocations + 16, ledger.allocations);
                    assertFalse(placed.commit(rows, mouths, registered, () -> {
                        assertEquals(2, registered.size());
                        assertTrue(registered.contains(-1));
                        assertEquals(prior, rows.get(Long.MIN_VALUE));
                        assertEquals(branch(0, -1, Long.MAX_VALUE), rows.get(0));
                        assertTrue(rows.containsKey(-1));
                        assertEquals(branch(-1, -1, Long.MAX_VALUE), rows.get(-1));
                        assertEquals(original, rows.bytes());
                        return false;
                    }));
                    assertFalse(rows.containsKey(-1));
                    assertEquals(replaced, rows.get(0));
                }
                assertEquals(0, placed.bytes());
                assertEquals(original, rows.bytes());
                assertEquals(before, ledger.live);
                assertEquals(retired + staged + 64 + 96, ledger.retired);
                assertEquals(1, registered.size());
                assertTrue(registered.contains(Long.MIN_VALUE));
                assertIterableEquals(List.of(prior, replaced), rows);
            }
            try (var placed = RelictJournal.open(ledger, WetKind.OPEN_BRANCH, LEVEL, 4, dry)) {
                for (int key = 4095; key >= -4096; key--) placed.wet(key, -2);
                assertTrue(placed.commit(rows, mouths, registered, () -> registered.contains(-1)
                    && branch(-1, -2, 4).equals(rows.get(-1))));
            }
            assertEquals(2, registered.size());
            assertEquals(0, dry.size());
            // 8,193 unique keys. The 8,194 accepted writes occupy two edit pages.
            long addresses = 96L + 160 + 15 * 272 + 9216 * 29;
            long payload = 192L + 48 + 2 * (96 + 32 + 262144);
            assertEquals(addresses + payload, rows.bytes());
            assertEquals(before - original + rows.bytes(), ledger.live);
            var ordered = rows.iterator();
            assertEquals(prior, ordered.next());
            for (int key = -4096; key <= 4095; key++) assertEquals(branch(key, -2, 4), ordered.next());
            assertFalse(ordered.hasNext());
        }
        assertEquals(0, ledger.live);
    }

    @Test
    void refusedGrowthAndCancelledFrontierRestoreThePrecedingRows() {
        var ledger = new Ledger();
        try (var rows = new Rows(new ExactProfileAssembly.Active(), ledger);
             var dry = new Ordered(ledger, "relict-dry");
             var mouths = new Ordered(ledger, "new-mouths");
             var registered = new Ordered(ledger, "mouths")) {
            var prior = branch(1, 0, 1);
            rows.put(1, prior);
            registered.put(1, 1);
            mouths.put(2, 1);
            long before = ledger.live;
            ledger.limit = before + 96;
            assertThrows(CancellationException.class, () -> RelictJournal.open(ledger, WetKind.OPEN_BRANCH, LEVEL, 2, dry));
            assertEquals(before, ledger.live);
            ledger.limit = before + 80 + 96 + 64 + 272 + 16 * 29;
            assertThrows(CancellationException.class, () -> {
                try (var placed = RelictJournal.open(ledger, WetKind.OPEN_BRANCH, LEVEL, 2, dry)) {
                    for (int key = 2; key <= 18; key++) placed.wet(key, 3);
                }
            });
            assertEquals(before, ledger.live);
            try (var placed = RelictJournal.open(ledger, WetKind.OPEN_BRANCH, LEVEL, 2, dry)) {
                placed.wet(2, 3);
                assertThrows(CancellationException.class, () -> placed.commit(rows, mouths, registered, () -> {
                    assertEquals(branch(2, 3, 2), rows.get(2));
                    throw new CancellationException();
                }));
                assertNull(rows.get(2));
                assertFalse(registered.contains(2));
                assertTrue(registered.contains(1));
            }
            assertEquals(before, ledger.live);
            assertIterableEquals(List.of(prior), rows);
        }
        assertEquals(0, ledger.live);
    }

    @Test
    void deferredDryKeepsFirstSourceAndYieldsToWetRowsInSignedOrder() {
        var ledger = new Ledger();
        try (var rows = new Rows(new ExactProfileAssembly.Active(), ledger);
             var dry = new Ordered(ledger, "relict-dry");
             var mouths = new Ordered(ledger, "new-mouths");
             var registered = new Ordered(ledger, "mouths")) {
            try (var wetland = RelictJournal.open(ledger, WetKind.WETLAND, LEVEL, 3, dry)) {
                wetland.wet(1, LEVEL - 1);
                wetland.legacyDry(0, -19);
                wetland.deferDry(-1, 10);
                wetland.deferDry(Long.MIN_VALUE, -5);
                assertTrue(wetland.commit(rows, mouths, registered, () -> fail("no mouths")));
            }
            assertNull(rows.get(Long.MIN_VALUE));
            assertEquals(-1L, dry.value(dry.first()), "wetland at log offset zero");
            try (var oxbow = RelictJournal.open(ledger, WetKind.OXBOW, LEVEL, 4, dry)) {
                oxbow.wet(-1, -3);
                assertTrue(oxbow.commit(rows, mouths, registered, () -> fail("no mouths")));
            }
            try (var channel = RelictJournal.open(ledger, WetKind.DRY, NO_Y, 5, dry)) {
                channel.deferDry(Long.MIN_VALUE, 10);
                channel.deferDry(Long.MAX_VALUE, Integer.MAX_VALUE);
                assertTrue(channel.commit(rows, mouths, registered, () -> fail("no mouths")));
            }
            assertEquals(3, dry.size());
            assertEquals(1, rows.installDry(dry));
            assertIterableEquals(List.of(
                surface(Long.MIN_VALUE, -5, WetKind.DRY, Material.OXBOW_WETLAND, 3),
                surface(-1, -3, WetKind.OXBOW, Material.OXBOW_WETLAND, 4),
                surface(0, -19, WetKind.DRY, Material.OXBOW_WETLAND, 3),
                surface(1, LEVEL - 1, WetKind.WETLAND, Material.WETLAND_MUD, 3),
                surface(Long.MAX_VALUE, Integer.MAX_VALUE, WetKind.DRY, Material.DRY_PALEOCHANNEL, 5)), rows);
        }
        assertEquals(0, ledger.live);
    }

    private static BlockFacts.Column branch(long key, int solid, long source) {
        return new BlockFacts.Column(BlockWindow.x(key), BlockWindow.z(key), solid, LEVEL, WetKind.OPEN_BRANCH,
            Material.BASE, 0, NO_KEY, false, source, null, List.of());
    }

    private static BlockFacts.Column surface(long key, int solid, WetKind kind, Material material, long source) {
        return new BlockFacts.Column(BlockWindow.x(key), BlockWindow.z(key), solid, kind == WetKind.DRY ? NO_Y : LEVEL,
            kind, material, 1, source, false, source, null, List.of());
    }

    private static final class Ledger implements Lease {
        long pending, live, retired, limit = Long.MAX_VALUE;
        int allocations;

        @Override public void reserveRequired(String part, long bytes) {
            assertEquals(0, pending);
            if (Math.addExact(live, bytes) > limit) throw new CancellationException();
            pending = bytes;
        }

        @Override public void allocated(String part, long bytes) {
            assertEquals(pending, bytes);
            pending = 0;
            live = Math.addExact(live, bytes);
            allocations++;
        }

        @Override public void retire(String part, long bytes) {
            assertEquals(0, pending);
            live = Math.subtractExact(live, bytes);
            retired = Math.addExact(retired, bytes);
            assertTrue(live >= 0);
        }
    }
}
