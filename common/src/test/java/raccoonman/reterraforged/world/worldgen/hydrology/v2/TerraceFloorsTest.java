package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The packed stamps hold what a map with one entry per node holds, for every epoch table still in use. */
class TerraceFloorsTest {
    @Test
    void theLatestStampOfANodeWinsAndEarlierTablesStay() {
        var random = new Random(42);
        var map = new TreeMap<Integer, List<Number>>();
        var table = TerraceFloors.NONE;
        var tables = new ArrayList<TerraceFloors>();
        var expected = new ArrayList<List<List<Number>>>();
        for (int epoch = 1; epoch <= 24; epoch++) {
            var stamps = new TerraceFloors.Builder();
            // Sparse, dense and empty epochs, before, between and behind the nodes of earlier ones.
            int step = epoch % 6 == 0 ? 0 : 1 + random.nextInt(epoch % 3 == 0 ? 2 : 90);
            for (int node = random.nextInt(400); step != 0 && node < 3000 + 100 * epoch; node += 1 + random.nextInt(step)) {
                List<Number> row = List.of(node, random.nextInt(9999), random.nextInt(9999), epoch,
                    (long) random.nextInt() << 20, random.nextBoolean() ? 1 : -1, random.nextFloat() * 300);
                stamps.add(node, row.get(1).intValue(), row.get(2).intValue(), epoch, row.get(4).longValue(),
                    row.get(5).intValue(), row.get(6).floatValue());
                map.put(node, row);
            }
            table = table.with(stamps.build());
            tables.add(table);
            expected.add(List.copyOf(map.values()));
        }
        for (int i = 0; i < tables.size(); i++) assertEquals(expected.get(i), rows(tables.get(i)), "epoch " + (i + 1));

        var last = table;
        var odd = expected.getLast().stream().filter(row -> row.get(3).intValue() % 2 == 1).toList();
        assertEquals(odd, rows(last.only(i -> last.epoch(i) % 2 == 1)));
        assertEquals(0, last.only(i -> false).size());
        assertSame(last, last.with(TerraceFloors.NONE));
    }

    @Test
    void stampsMustAscend() {
        var stamps = new TerraceFloors.Builder();
        stamps.add(7, 1, 2, 1, 3, 1, 4);
        assertThrows(IllegalArgumentException.class, () -> stamps.add(7, 1, 2, 1, 3, 1, 4));
    }

    private static List<List<Number>> rows(TerraceFloors floors) {
        var rows = new ArrayList<List<Number>>();
        for (int i = 0; i < floors.size(); i++) {
            rows.add(List.of(floors.node(i), floors.source(i), floors.receiver(i), floors.epoch(i), floors.basin(i),
                floors.bank(i), floors.raw(i)));
        }
        return rows;
    }
}
