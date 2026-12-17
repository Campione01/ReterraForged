package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;

class FrozenCoverageTest {
    @Test void leafGrantsCountCapacityAndOnlyTransferFrozenColumnsOnce() {
        var frame = new Bounds(-65536, -8, 0, 0);
        long dir = 64 + AdaptiveLeaves.arrayBytes(32);
        long page = AdaptiveLeaves.arrayBytes(8192);
        assertEquals(0, AdaptiveCoverage.aprioriLeafViewBytes(0, frame, false));
        assertEquals(dir, AdaptiveCoverage.aprioriLeafViewBytes(2049, frame, true));
        assertEquals(dir + 4 * page, AdaptiveCoverage.aprioriLeafViewBytes(2049, frame, false));
        assertEquals(dir + 2 * (page + AdaptiveLeaves.arrayBytes(20)),
            AdaptiveCoverage.actualLeafViewBytes(2049, frame, 5, false));
        assertEquals(64 + AdaptiveLeaves.arrayBytes(48) + 6 * page,
            AdaptiveCoverage.aprioriLeafViewBytes(2049, new Bounds(-65537, -8, 0, 0), false));
        assertThrows(IllegalArgumentException.class, () -> AdaptiveCoverage.actualLeafViewBytes(2050, frame, 1, true));
    }

    @Test void canonicalLeafRows() throws IOException {
        compare(new Bounds(-8, -65536, 0, 0), 2, 8);
        compare(new Bounds(-65536, -256, 0, 0), 0, 256);
        compare(new Bounds(Integer.MAX_VALUE - 65537, -256, Integer.MAX_VALUE, 0), 0, 256);
    }

    private static void compare(Bounds frame, int level, int step) throws IOException {
        var profile = new Profile(256, 64, 8);
        var leaves = new AdaptiveLeaves(frame, profile, 5, 9000);
        var total = new Coverage(0, 0, 0, 0);
        for (int z = frame.z0(); z < frame.z1(); z += step) {
            for (int x = frame.x0(); x < frame.x1();) {
                int end = (int) Math.min(frame.x1(), (long) (x & -step) + step);
                var box = new Bounds(x, z, end, z + step);
                boolean mixed = level == 2 && z == -8;
                var area = mixed ? new Coverage(63, 0, 0, 1) : new Coverage(0, 0, box.area(), 0);
                total = total.plus(area);
                var site = new Site(end - 1, z + step - 1, new Sample(0, 0), mixed ? Kind.OWNED : Kind.FOREIGN,
                    Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
                leaves.append(level, box, area, site, ignored -> {});
                x = end;
            }
        }
        var expected = new ByteArrayOutputStream();
        var old = new DataOutputStream(expected);
        for (int value : new int[]{frame.x0(), frame.z0(), frame.x1(), frame.z1(), 256, 64, 8, leaves.size()}) old.writeInt(value);
        var result = new AdaptiveCoverage(frame, profile, leaves.size(), total, leaves.frozenView());
        for (int i = 0; i < leaves.size(); i++) {
            var row = leaves.get(i);
            var b = row.bounds();
            var c = row.coverage();
            int x = row.site().x(), z = row.site().z();
            for (int value : new int[]{b.x0(), b.z0(), b.x1(), b.z1(), row.spacing(), (int) c.owned(),
                    (int) c.sea(), (int) c.foreign(), (int) c.guard(), x, z}) old.writeInt(value);
            assertEquals(new AdaptiveCoverage.Leaf(b, step, c, x, z), result.leaf(i));
            assertEquals(c.owned(), result.ownedAtAnchor(i, x, z));
        }
        var actual = new ByteArrayOutputStream();
        result.write(new DataOutputStream(actual));
        assertArrayEquals(expected.toByteArray(), actual.toByteArray());
        assertEquals(AdaptiveCoverage.encodedBytes(leaves.size()), actual.size());
        int d = (long) frame.x1() - frame.x0() == 65537 ? 3 : 2;
        int pages = Math.ceilDiv(leaves.size(), 2048);
        assertEquals(64 + AdaptiveLeaves.arrayBytes(8L * d * pages), result.additionalBytes());
        assertEquals(result.additionalBytes() + d * pages * AdaptiveLeaves.arrayBytes(8192), result.bytes());
        assertEquals(result.bytes(), AdaptiveCoverage.actualLeafViewBytes(result, false));
        assertEquals(result.additionalBytes(), AdaptiveCoverage.actualLeafViewBytes(result, true));
        assertEquals(result.bytes(), AdaptiveCoverage.aprioriLeafViewBytes(result.size(), frame, false));
        var input = FactsInput.open(new ByteArrayInputStream(actual.toByteArray()), actual.size());
        assertEquals(total, AdaptiveCoverage.read(input, result.size()).coverage());
    }
}
