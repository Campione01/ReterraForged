package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls.Biome;

class BankMarksTest {
    private record Place(double rise, boolean wooded, boolean grazed) implements BankMarks.Bank {}

    private static int[] marks(int type, double width, double bend, boolean gorge, boolean steep, Place place) {
        var marks = new BankMarks(42);
        int[] rows = new int[20_000];
        for (int i = 0; i < rows.length; i++) rows[i] = marks.at(i, type, width, bend, gorge, steep, place);
        return rows;
    }

    private static TreeSet<Integer> causes(int[] rows) {
        var found = new TreeSet<Integer>();
        for (int cause : rows) if (cause != RiverTable.CAUSE_NONE) found.add(cause);
        return found;
    }

    /** First rows of the groups. A group ends where more than two rows stay clear. */
    private static List<Integer> groups(int[] rows) {
        var groups = new ArrayList<Integer>();
        int last = -10;
        for (int i = 0; i < rows.length; i++) {
            if (rows[i] == RiverTable.CAUSE_NONE) continue;
            if (i - last > 3) groups.add(i);
            last = i;
        }
        return groups;
    }

    @Test void everyMarkHasItsCauseAndNoCauseLeavesTheBankAlone() {
        var bare = new Place(1, false, false);
        assertTrue(causes(marks(RiverTypes.MEANDERING, 20, 0, false, false, bare)).isEmpty());
        assertTrue(causes(marks(RiverTypes.DESERT_GUEST, 20, 1, false, false, bare)).isEmpty());
        assertEquals(new TreeSet<>(List.of(RiverTable.CAUSE_ROOTS)),
            causes(marks(RiverTypes.MEANDERING, 20, 0, false, false, new Place(4, true, false))));
        assertEquals(new TreeSet<>(List.of(RiverTable.CAUSE_SCAR, RiverTable.CAUSE_SLUMP)),
            causes(marks(RiverTypes.MEANDERING, 20, 1, false, false, new Place(4, false, false))));
        assertEquals(new TreeSet<>(List.of(RiverTable.CAUSE_WATERING_PLACE)),
            causes(marks(RiverTypes.DESERT_GUEST, 20, 1, false, false, new Place(1, false, true))));
        assertTrue(causes(marks(RiverTypes.DESERT_GUEST, 20, 0, false, false, new Place(5, false, true))).isEmpty(), "no way down a high bank");
        for (int type : new int[] {RiverTypes.STEP_POOL, RiverTypes.BEDROCK, RiverTypes.SNOW, RiverTypes.KARST}) {
            assertEquals(new TreeSet<>(List.of(RiverTable.CAUSE_ROCK)), causes(marks(type, 20, 1, false, true, new Place(4, true, true))));
        }
        assertEquals(new TreeSet<>(List.of(RiverTable.CAUSE_ROCK)), causes(marks(RiverTypes.MEANDERING, 20, 1, true, false, new Place(4, true, true))));
        assertTrue(causes(marks(RiverTypes.POOL_RIFFLE, 20, 1, false, true, new Place(4, true, true))).isEmpty(), "a steep river cuts down");
        assertTrue(causes(marks(RiverTypes.MEANDERING, 20, 1, false, false, new Place(Double.NaN, false, true))).isEmpty(), "unknown ground");
    }

    @Test void theDistancesOfTheGroupsAndWithinThemAreDrawn() {
        var places = List.of(new Place(4, true, false), new Place(4, false, false), new Place(1, false, true));
        // Longest gap and longest group of each kind together.
        double[] least = {16, 16, 84}, most = {144, 124, 284};
        for (int k = 0; k < 3; k++) {
            int[] rows = marks(RiverTypes.MEANDERING, 20, k == 1 ? 1 : 0, false, false, places.get(k));
            var groups = groups(rows);
            double sum = 0, square = 0;
            for (int i = 1; i < groups.size(); i++) {
                double blocks = (groups.get(i) - groups.get(i - 1)) * RiverTable.ROW_BLOCKS;
                assertTrue(blocks >= least[k] && blocks <= most[k], k + ": " + blocks);
                sum += blocks;
                square += blocks * blocks;
            }
            int n = groups.size() - 1;
            double mean = sum / n, spread = Math.sqrt(square / n - mean * mean) / mean;
            assertTrue(spread > 0.25, "group " + k + " every " + mean + " blocks, spread " + spread);
            if (k == 2) assertTrue(mean >= 80 && mean <= 200, "a place to drink every " + mean);
            if (k == 2) continue;
            var steps = new TreeSet<Integer>();
            var sizes = new TreeSet<Integer>();
            for (int first : groups) {
                int count = 0, last = -1;
                for (int i = first; i < Math.min(rows.length, first + 24); i++) {
                    if (rows[i] == RiverTable.CAUSE_NONE) {
                        if (last >= 0 && i - last > 3) break;
                        continue;
                    }
                    if (last >= 0) steps.add(i - last);
                    last = i;
                    count++;
                }
                sizes.add(count);
            }
            assertTrue(steps.size() >= 3 && sizes.size() >= 3, steps + " " + sizes);
        }
    }

    @Test void largerRiversBreakLargerPiecesOutOfTheirBanks() {
        double before = 0;
        for (int width : new int[] {6, 16, 40}) {
            int[] rows = marks(RiverTypes.MEANDERING, width, 1, false, false, new Place(4, false, false));
            int scars = 0, runs = 0;
            for (int i = 1; i < rows.length; i++) {
                if (rows[i] != RiverTable.CAUSE_SCAR) continue;
                scars++;
                if (rows[i - 1] != RiverTable.CAUSE_SCAR) runs++;
            }
            double length = (double) scars / runs;
            assertTrue(length > before, width + " wide: " + length);
            before = length;
        }
    }

    /** Along a drawn river one wood, one steppe and one desert after the other, read through the rows that the solve stores. */
    @Test void rootsStandOnlyWhereTreesGrowAndHerdsDrinkOnlyInOpenLand() {
        try (var line = RiverLine.open()) {
            // Without kinds of rivers the climate keeps no biomes.
            System.setProperty("rtf.fluvial." + RiverPieces.TYPES.key(), "true");
            var climate = ClimateRunoffControls.build(1, "ab".repeat(32), "banks", new ClimateRunoffControls.ControlBounds(0, 0, 20, 20),
                (x, z, sample) -> sample.set(0.5f, x < 350 ? 0.9f : 0.3f, 65, x < 350 ? Biome.TEMPERATE_FOREST : x < 700 ? Biome.STEPPE : Biome.DESERT),
                SolveControl.NONE);
            assertTrue(climate.weightAt(200, 400) >= 0.8);
            var flat = GateFixtures.flatForm(0, null, 0, 0);
            float[] ground = new float[flat.header.width * flat.header.height];
            Arrays.fill(ground, 300);
            int roots = 0, drink = 0, falls = 0;
            for (int river = 0; river < 40; river++) {
                double z = 200 + 15 * river;
                for (int rise : new int[] {1, 6}) {
                    var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, z, 300 - rise, 14).to(940, z, 300 - rise, 14, 20));
                    var rows = RiverTable.neutral(v, 1);
                    Arrays.fill(rows.types.type(), (byte) RiverTypes.MEANDERING);
                    Arrays.fill(rows.types.strength(), (byte) 255);
                    RiverRows.write(rows, v, Collections.singletonList(new ChannelNetwork.Stream()), null, 1, null, SolveControl.NONE, null,
                        new BankMarks.Land(flat, ground, climate));
                    for (int row = 0; row < rows.rows(); row++) {
                        int x = 100 + row * RiverTable.ROW_BLOCKS;
                        for (int cause : new int[] {rows.causes[row] & 15, rows.causes[row] >> RiverTable.CAUSE_RIGHT_SHIFT & 15}) {
                            if (cause == RiverTable.CAUSE_ROOTS) {
                                roots++;
                                // Nearest site of the climate, and the length of one group.
                                assertTrue(x < 350 + ClimateRunoffControls.STEP / 2 + 48, "roots at " + x);
                            }
                            if (cause == RiverTable.CAUSE_WATERING_PLACE) {
                                drink++;
                                assertTrue(x > 350 - ClimateRunoffControls.STEP / 2 && rise == 1, "herd at " + x + ", bank of " + rise);
                            }
                            if (cause == RiverTable.CAUSE_SCAR) falls++;
                        }
                    }
                }
            }
            assertTrue(roots > 100, "roots " + roots);
            assertTrue(drink > 20, "places to drink " + drink);
            assertEquals(0, falls, "a straight river does not run against its bank");
        }
    }
}
