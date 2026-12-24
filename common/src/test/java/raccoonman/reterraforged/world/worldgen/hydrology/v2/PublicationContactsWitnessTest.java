package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterColumnType;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterPlan;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockWindow.key;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

class PublicationContactsWitnessTest {
    private static final int STATIONS = 1432, ROWS = 4397;
    private record Station(int rank, long centre) {}
    private record Span(int bed, int top) {
        boolean overlaps(Span other) { return Math.max(bed, other.bed) < Math.min(top, other.top); }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RTF_CONTACT_FIXTURES", matches = ".+")
    void tree118LosesThirtyFiveFacesButOnlyTwentyFiveSplitTheMeasuredComponent() throws IOException {
        Path root = Path.of(System.getenv("RTF_CONTACT_FIXTURES"));
        Path capture = root.resolve("S1/captures/P1/attempt-1");
        Path results = root.resolve("S2P/R2/results");
        var profile = oneBank(capture, results);
        var stations = stations(capture);
        var levels = new Levels(256, 63);
        var index = new HashMap<Long, Integer>();
        long[] keys = new long[ROWS];
        int[] next = new int[ROWS], id = new int[ROWS], before = new int[ROWS], level = new int[ROWS];
        int[] bed = new int[ROWS], water = new int[ROWS];
        double[] rawBed = new double[ROWS], rawWater = new double[ROWS];
        try (var in = open(capture, "wet.bin")) {
            for (int i = 0; i < ROWS; i++) {
                keys[i] = key(in.readInt(), in.readInt());
                assertNull(index.put(keys[i], i));
                next[i] = i - 1;
                id[i] = in.readInt();
                Station station = stations.get(id[i]);
                in.skipNBytes(8); // segment and stream
                assertEquals(118, in.readInt());
                before[i] = in.readInt();
                level[i] = in.readInt();
                int lowest = in.readInt();
                in.skipNBytes(12); // absolute flag and parameter
                rawBed[i] = in.readDouble();
                rawWater[i] = in.readDouble();
                in.skipNBytes(16); // channel bed and width
                assertEquals(before[i], levels.scale((float) (rawBed[i] / levels.worldHeight)));
                assertEquals(level[i], WaterSurfaceResolver.topBlock((float) (rawWater[i] / levels.worldHeight), levels));
                water[i] = profile.waterY(station.rank);
                bed[i] = Math.min(before[i], water[i] - 1);
                if (station.centre == keys[i]) bed[i] = Math.min(bed[i], profile.bedY(station.rank));
                assertTrue(lowest <= bed[i] && bed[i] < water[i]);
            }
            assertEquals(-1, in.read());
        }

        var lost = new HashSet<Long>();
        int oldFaces = 0;
        for (int i = 0; i < ROWS; i++) {
            int x = BlockWindow.x(keys[i]), z = BlockWindow.z(keys[i]);
            for (long neighbour : new long[]{key(x + 1, z), key(x, z + 1)}) {
                int j = index.getOrDefault(neighbour, -1);
                if (j < 0 || Math.max(before[i], before[j]) >= Math.min(level[i], level[j])) continue;
                oldFaces++;
                if (Math.max(bed[i], bed[j]) >= Math.min(water[i], water[j])) lost.add(key(i, j));
            }
        }
        assertEquals(8085, oldFaces);
        assertEquals(35, lost.size());
        var placed = new Placement(guardedColumns(results));
        int[] required = level.clone();
        try (var gate = new PublicationContacts(BlockCompositionAssembly.Lease.none(), keys, next, before, required,
                bed, k -> index.getOrDefault(k, -1), SolveControl.NONE)) {
            assertFalse(gate.preserves(ROWS - 1, i -> water[i]), "reject the entire provisional tree");
            // Keep the complete proposed graph. Isolate one old contact obligation per call,
            // so the first severed pair cannot hide a missed split or an allowed detour.
            Arrays.fill(required, NO_Y);
            int split = 0, detour = 0;
            for (String row : Files.readAllLines(results.resolve("one-bank-contacts-118.tsv"))) {
                if (row.startsWith("x\t")) continue;
                String[] f = row.split("\t");
                int[] v = Arrays.stream(f, 0, 14).mapToInt(Integer::parseInt).toArray();
                int a = index.get(key(v[0], v[1])), b = index.get(key(v[2], v[3]));
                assertEquals(1, Math.abs(v[0] - v[2]) + Math.abs(v[1] - v[3]), row);
                assertTrue(lost.remove(key(a, b)), row);
                assertTrue(Math.max(rawBed[a], rawBed[b]) < Math.min(rawWater[a], rawWater[b]), row);
                assertArrayEquals(Arrays.copyOfRange(v, 4, 14), new int[]{id[a], id[b], before[a], level[a],
                    before[b], level[b], bed[a], water[a], bed[b], water[b]}, row);
                assertTrue(new Span(before[a], level[a]).overlaps(new Span(before[b], level[b])), row);
                assertFalse(new Span(bed[a], water[a]).overlaps(new Span(bed[b], water[b])), row);
                required[a] = level[a];
                required[b] = level[b];
                boolean preserved = gate.preserves(ROWS - 1, i -> water[i]);
                required[a] = required[b] = NO_Y;
                assertEquals(f[14], Boolean.toString(!preserved), row);
                if (preserved) detour++;
                else split++;

                // B.tsv is the published result after refusal, distinct from the provisional solve.
                assertEquals(new Span(before[a], level[a]), placed.columns.get(keys[a]), row);
                assertEquals(new Span(before[b], level[b]), placed.columns.get(keys[b]), row);
                assertTrue(placed.contact(keys[a], keys[b]), row);
            }
            assertTrue(lost.isEmpty());
            assertEquals(25, split);
            assertEquals(10, detour);
        }
    }

    private static DataInputStream open(Path root, String name) throws IOException {
        return new DataInputStream(new BufferedInputStream(Files.newInputStream(root.resolve(name))));
    }

    private static ExactChannelProfile.Profile oneBank(Path capture, Path results) throws IOException {
        var c = new ExactChannelProfile.Columns(new int[STATIONS], new int[STATIONS], new int[STATIONS],
            new int[STATIONS], new int[STATIONS], new int[STATIONS], new int[STATIONS]);
        try (var in = open(capture, "solve.bin")) {
            assertEquals(118, in.readInt());
            assertEquals(STATIONS, in.readInt());
            for (int i = 0; i < STATIONS; i++) {
                c.receiver()[i] = in.readInt();
                c.lowestBed()[i] = in.readInt();
                c.lowerEnvelopeBed()[i] = in.readInt();
                c.minimumWater()[i] = in.readInt();
                c.targetWater()[i] = in.readInt();
                c.bank()[i] = in.readInt();
                c.fixedWater()[i] = in.readInt();
            }
            assertEquals(-1, in.read());
        }
        assertEquals(323, c.receiver()[324]);
        assertEquals(244, c.fixedWater()[323]);
        var rejected = assertThrows(ExactChannelProfile.Infeasible.class, () -> ExactChannelProfile.solve(c, SolveControl.NONE));
        assertEquals(ExactChannelProfile.Constraint.WATER_BOUNDS, rejected.constraint);
        assertEquals(323, rejected.column);

        // Use the recorded dry top of the changed input, keeping all other bank readings.
        var diff = Files.readAllLines(results.resolve("diff.tsv"));
        assertTrue(diff.contains("base\t6019\t9659\t0.96303284\t0.9671792"));
        var tops = diff.stream().filter(s -> s.startsWith("dry_top\t6019\t9659\t")).findFirst().orElseThrow().split("\t");
        int original = NO_Y, changed = NO_Y, replacements = 0;
        try (var in = open(capture, "frontier.bin")) {
            for (int i = 0; i < 4 * ROWS; i++) {
                int x = in.readInt(), z = in.readInt(), id = in.readInt(), side = in.readInt();
                int present = in.readInt();
                in.skipNBytes(5 * 4 + 8); // neighbour kind, stream, lake, segment, absolute flag and parameter
                double ground = in.readDouble(), water = in.readDouble();
                if (id != 118641 || Double.isFinite(water)) continue;
                assertEquals(1, present);
                int bank = (int) (float) ground;
                original = ActiveBankFrontier.includeDryBank(original, bank);
                if (x == 6018 && z == 9659 && side == 2) { // east face at (6019, 9659)
                    assertEquals(Integer.parseInt(tops[3]), bank);
                    bank = Integer.parseInt(tops[4]);
                    replacements++;
                }
                changed = ActiveBankFrontier.includeDryBank(changed, bank);
            }
            assertEquals(-1, in.read());
        }
        assertEquals(1, replacements);
        assertEquals(original, c.bank()[324]);
        assertEquals(244, c.bank()[324]);
        c.bank()[324] = changed;
        assertEquals(245, c.bank()[324]);
        return ExactChannelProfile.solve(c, SolveControl.NONE);
    }

    private static Map<Integer, Station> stations(Path capture) throws IOException {
        var stations = new HashMap<Integer, Station>();
        try (var in = open(capture, "trees.bin")) {
            assertEquals(118, in.readInt());
            assertEquals(STATIONS, in.readInt());
            assertEquals(0, in.readInt()); // unmodified tree was refused
            for (int rank = 0; rank < STATIONS; rank++) {
                int id = in.readInt();
                in.skipNBytes(7 * 4); // STREAM through HIGH_WATER
                long centre = key(in.readInt(), in.readInt());
                in.skipNBytes(7 * 4); // TARGET through BANK, including unused solution slots
                assertEquals(rank, in.readInt());
                in.skipNBytes(8 + 6 * 8); // links and continuous section measurements
                assertNull(stations.put(id, new Station(rank, centre)));
            }
            assertEquals(-1, in.read());
        }
        assertEquals(324, stations.get(118641).rank);
        return stations;
    }

    private static Map<Long, Span> guardedColumns(Path results) throws IOException {
        var columns = new HashMap<Long, Span>();
        for (String row : Files.readAllLines(results.resolve("B.tsv"))) {
            if (row.startsWith("x\t")) continue;
            String[] f = row.split("\t", 10);
            if (!f[2].equals("1") || Integer.parseInt(f[4]) == NO_Y) continue;
            assertEquals(BlockSample.CHANNEL, Integer.parseInt(f[7]));
            assertEquals(118, Integer.parseInt(f[8]));
            int bed = Integer.parseInt(f[3]);
            assertEquals(bed + 1, Integer.parseInt(f[5]));
            assertNull(columns.put(key(Integer.parseInt(f[0]), Integer.parseInt(f[1])), new Span(bed, Integer.parseInt(f[4]))));
        }
        assertEquals(3778, columns.size());
        return columns;
    }

    private static final class Placement {
        final Map<Long, Span> columns;
        final Map<Long, WaterPlan> chunks = new HashMap<>();
        final Levels levels = new Levels(256, 63);
        final Cell cell = new Cell();

        Placement(Map<Long, Span> columns) { this.columns = columns; }

        WaterPlan plan(long at) {
            int x = BlockWindow.x(at) & ~15, z = BlockWindow.z(at) & ~15;
            return chunks.computeIfAbsent(key(x, z), chunk -> FluvialWaterPlanner.plan(levels, this::sample, x, z));
        }

        private Cell sample(int x, int z) {
            cell.reset();
            Span span = columns.get(key(x, z));
            if (span != null) {
                cell.height = levels.scale(span.bed);
                cell.fluvialWaterLevel = levels.scale(span.top);
                cell.fluvialLandform = FluvialLandform.CHANNEL;
            }
            return cell;
        }

        int column(long at) { return WaterPlan.column(BlockWindow.x(at) & 15, BlockWindow.z(at) & 15); }

        boolean contact(long a, long b) {
            return plan(a).hasWater(column(a)) && plan(b).hasWater(column(b)) && wet(a).overlaps(wet(b));
        }

        Span wet(long at) {
            WaterPlan plan = plan(at);
            int i = column(at);
            assertTrue(plan.hasWater(i), () -> "dry column at " + BlockWindow.x(at) + "," + BlockWindow.z(at));
            return new Span(plan.bed(i), plan.waterTop(i));
        }
    }

    @Test
    void settledWaterIsReadAgainAfterTheJointBedEdit() {
        // S6P/R3 source intervals at 42/173 and 29/99, followed by the two-block fall
        // at 42/23. Supply each lip from one upstream still column in this bounded fixture.
        checkPlacement(3205, 11550, 0, 1, new Span(310, 311), new Span(308, 310), WaterColumnType.EDGE);
        checkPlacement(16300, 3198, 1, 0, new Span(235, 236), new Span(234, 235), WaterColumnType.EDGE);
        checkPlacement(32673, 94, 1, 0, new Span(90, 92), new Span(89, 90), WaterColumnType.WATERFALL);
    }

    private static void checkPlacement(int x, int z, int dx, int dz, Span high, Span low, WaterColumnType type) {
        long source = key(x - dx, z - dz), lip = key(x, z), pool = key(x + dx, z + dz);
        assertFalse(high.overlaps(low));
        var base = new JointBlockComposition.Ground() {
            @Override public double at(long column) { return column == pool ? low.bed - 1 : high.bed; }
            @Override public boolean writeAllowed(long column) { return column == pool; }
        };
        // The second funded lift fills the pool to its top. Reusing the first plan
        // would incorrectly retain the connection after this edit.
        for (int target : new int[]{low.bed, low.top}) {
            var group = new JointBlockComposition.Group(JointBlockComposition.Phase.DEPOSIT, 1,
                List.of(new JointBlockComposition.Lift(pool, 2, target)));
            try (var transaction = JointBlockComposition.compile(base, List.of(),
                    List.of(new JointBlockComposition.Allowance(2, 4)), List.of(group),
                    plan -> assertEquals(target, plan.at(pool, base)), SolveControl.NONE)) {
                var edited = new Span((int) transaction.at(pool, base), low.top);
                var placed = new Placement(Map.of(source, high, lip, high, pool, edited));
                assertEquals(target != low.top, placed.contact(lip, pool), "settled contact after joint composition");
                if (target == low.top) {
                    assertFalse(placed.plan(pool).hasWater(placed.column(pool)), "the completed lift dried the pool");
                    assertEquals(WaterColumnType.STILL, placed.plan(lip).type(placed.column(lip)));
                } else {
                    assertEquals(type, placed.plan(lip).type(placed.column(lip)));
                    assertEquals(low.top, placed.plan(pool).surface(placed.column(pool)));
                    assertEquals(new Span(low.bed, high.top), placed.wet(pool));
                }
            }
        }
    }

    @Test
    void adjoiningLakeOrSeaRequiresAnExplicitRegistration() {
        var window = new BlockWindow(0, 0, 3, 3);
        var station = new int[9];
        var solid = new int[9];
        var contact = new ActiveBankFrontier.Contact[9];
        Arrays.fill(station, -1);
        Arrays.fill(solid, 81);
        Arrays.fill(contact, ActiveBankFrontier.Contact.DRY);
        station[4] = 0;
        solid[4] = solid[5] = 78;
        contact[4] = ActiveBankFrontier.Contact.ACTIVE;
        for (var body : List.of(ActiveBankFrontier.Contact.LAKE, ActiveBankFrontier.Contact.SEA)) {
            contact[5] = body;
            var geometry = new ActiveBankFrontier.Geometry(window, station, solid, contact, 1);
            assertArrayEquals(new int[]{81}, ActiveBankFrontier.banks(geometry, (a, b) -> a == 4 && b == 5));
            assertThrows(IllegalStateException.class, () -> ActiveBankFrontier.banks(geometry, (a, b) -> false));
        }
    }
}
