package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4CertificateTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate.*;

class RillExclusionTest {
    private static Admission receipt(Set<Column> paid, Set<Column> support, Column protectedPoint) {
        var wet = new Column(-200, -200);
        var protection = protectedPoint == null ? Map.<Column, ProtectedColumn>of()
            : Map.of(protectedPoint, new ProtectedColumn(5, 8, (byte) 1));
        return new Admission(1, 2, wet, wet, wet, wet, 4, 16, paid.size(), 21, 80, 80, 8,
            paid, null, Set.of(wet), protection, support, 1);
    }

    @Test void nineNeighboursMatchTheOldDilation() {
        var skipped = receipt(Set.of(new Column(300, 300)), Set.of(new Column(301, 300)), null);
        var empty = new RillIndex(List.of(skipped));
        assertTrue(empty.isEmpty());
        assertEquals(48, empty.bytes());
        var far = new Column(-98, 31);
        var edge = new Column(Integer.MAX_VALUE, Integer.MIN_VALUE);
        var local = Q4CertificateTest.receipt();
        var receipts = List.of(skipped, local, receipt(Set.of(), Set.of(new Column(-33, -32)), far),
            receipt(Set.of(new Column(64, -9), new Column(1, 0)), Set.of(far), edge),
            receipt(Set.of(), Set.of(new Column(8, 8)), new Column(7, 7)));
        var index = new RillIndex(receipts);
        var old = new HashSet<Column>();
        for (var a : receipts) {
            if (a.protectedBlocks().isEmpty()) continue;
            var sources = new HashSet<>(a.protectedBlocks().keySet());
            sources.addAll(a.paidBlocks());
            sources.addAll(a.drySupport());
            for (var c : sources) {
                for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                    old.add(new Column(c.x() + dx, c.z() + dz));
                }
            }
        }
        for (var c : old) {
            for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                int x = c.x() + dx, z = c.z() + dz;
                assertEquals(old.contains(new Column(x, z)), RillPreparation.excluded(index, x, z), () -> x + "," + z);
            }
        }
        assertFalse(RillPreparation.excluded(index, 300, 300));
        assertFalse(RillPreparation.excluded(index, -200, -200));
        assertFalse(RillPreparation.excluded(index, 12, 4));
        assertTrue(RillPreparation.excluded(index, Integer.MIN_VALUE, Integer.MAX_VALUE));
        assertTrue(RillPreparation.excluded(index, -34, -33));
        assertTrue(index.bytes() > empty.bytes());
    }
}
