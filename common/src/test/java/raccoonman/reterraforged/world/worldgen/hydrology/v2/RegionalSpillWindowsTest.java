package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static java.lang.Float.floatToRawIntBits;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.RegionalSpill.Grid;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RegionalSpill.Panel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RegionalSpill.Surface;

/** Replay fixed S1 drainageJoins windows. The fixture property names the captures directory. */
@EnabledIfSystemProperty(named = "rtf.fluvial.spillFixtures", matches = ".+")
class RegionalSpillWindowsTest {
    private static final int SIDE = 3, STRIDE = 512, EDGE = STRIDE + 1, CELLS = EDGE * EDGE, PORTS = 4 * STRIDE;

    @Test
    void seed42() throws Exception {
        replay("P2", 42, Set.of(), 12280, 5, 23);
    }

    @Test
    void seed29Basin() throws Exception {
        replay("P2-29/basin", 29, Set.of(), 12280, 73, 1);
    }

    @Test
    void seed29Coast() throws Exception {
        replay("P2-29/coast", 29, Set.of(2362), 11257, 0, 0);
    }

    @Test
    void seed29Strait() throws Exception {
        replay("P2-29/strait", 29, Set.of(3354, 3355), 10234, 0, 0);
    }

    @Test
    void seed42Certified() throws Exception {
        assertTrue(certify("P2", 42, false) > 0, "No panel took a second task");
    }

    @Test
    void seed42CertifiedWithMovedLevels() throws Exception {
        certify("P2", 42, true);
    }

    @Test
    void seed29BasinCertified() throws Exception {
        certify("P2-29/basin", 29, false);
    }

    @Test
    void seed29BasinCertifiedWithMovedLevels() throws Exception {
        certify("P2-29/basin", 29, true);
    }

    /**
     * The same terrain on the route of the drainage joins, which reads only what differs and certifies the cuts around it.
     * That route takes no exterior, so here the edge of the window is open. Smaller panels also have smaller search
     * tables, so there the searches of one panel take several tasks. The formed surfaces that were captured move no level
     * on a cut of the open window. The moved ones also have a lower sill at the hollows that cross most panel borders, so
     * levels change in panels that read the same. Returns the tasks beyond the first one of a panel and surface, in the
     * runs of one round.
     */
    private static long certify(String path, int seed, boolean moved) throws Exception {
        var capture = new Capture(path, seed, Set.of());
        float[][] oracle = null;
        int[] sills = {};
        Map<Long, Double> fills = null;
        long split = 0, propagated = 0;
        for (int stride : new int[]{STRIDE, 128, 64}) {
            int side = SIDE * STRIDE / stride;
            var grid = new Grid(capture.grid.x0(), capture.grid.z0(), stride, side, side);
            var before = capture.terrain("before", grid);
            var after = capture.terrain("after", grid);
            if (moved && oracle == null) sills = sills(after, SpillCases.oracle(after));
            for (int q : sills) after.dry(q, after.ground[q] - 1);
            if (oracle == null) {
                oracle = new float[][]{SpillCases.oracle(before), SpillCases.oracle(after)};
                fills = SpillCases.expected(before, oracle[0], after, oracle[1], null);
                assertFalse(fills.isEmpty(), "Nothing closes in the open window " + path);
            }
            int differing = 0;
            for (boolean changed : SpillCases.changed(before, after)) if (changed) differing++;
            assertTrue(differing > 0 && differing < grid.panels());
            var full = SpillCases.plan(before, after, null, 2);
            assertEquals(fills, full.heights());
            String counts = null;
            for (int threads : new int[]{1, 16}) {
                try (var pool = new RowParallel(threads, null, SolveControl.NONE);
                     var cuts = new SeamProof(grid, threads, BlockCompositionAssembly.Lease.none());
                     var proof = new SeamProof(grid, threads, BlockCompositionAssembly.Lease.none())) {
                    var spill = RegionalSpill.measure(grid, Surface.of(before), Surface.of(after), null,
                        new RegionalSpill.Workers(pool, null, SolveControl.NONE, null, null, null, cuts));
                    String name = path + (moved ? " moved" : "") + " stride " + stride + " with " + threads + " workers";
                    int sides = checkCertified(grid, spill, new SpillCases.Terrain[]{before, after}, oracle, name);
                    assertEquals(differing, cuts.stats.differing, name);
                    assertTrue(spill.counts().read() < grid.panels() && cuts.stats.searched > 0, name);
                    propagated += cuts.stats.propagated;
                    if (cuts.stats.rounds == 1) split += cuts.stats.tasks - sides;

                    var plan = StitchedFillPlan.measure(grid, Surface.of(before), Surface.of(after), null,
                        new RegionalSpill.Workers(pool, null, SolveControl.NONE, null, "drainageJoins", null, proof));
                    assertEquals(new StitchedFillPlan.Plan(full.heights(), full.fresh(), full.margin(), full.deepened(),
                        full.grown(), full.enclosed(), full.volume(), full.deepest(), plan.panels()), plan, name);
                    String work = new Gson().toJson(cuts.stats).replaceFirst("\"bytes\":\\d+,", "");
                    if (counts == null) counts = work;
                    assertEquals(counts, work, name);
                    System.out.println("WINDOW_CUTS " + name + " fills=" + fills.size() + " sides=" + sides + " "
                        + spill.counts() + " " + work);
                }
            }
        }
        System.out.println("WINDOW_CUTS " + path + " moved=" + moved + " split=" + split + " propagated=" + propagated);
        assertEquals(moved, propagated > 0);
        return split;
    }

    /**
     * The columns that hold the levels of the three hollows with the most columns on the borders of the captured panels.
     * Counts only hollows whose sills lie inside one of those panels, so the others keep their ground.
     */
    private static int[] sills(SpillCases.Terrain t, float[] level) {
        var borders = new HashMap<Float, Integer>();
        var sills = new HashMap<Float, List<Integer>>();
        for (int z = 1; z < t.grid.height() - 1; z++) {
            for (int x = 1; x < t.grid.width() - 1; x++) {
                int q = t.at(x, z);
                if (t.type[q] != SpillCases.DRY) continue;
                if (t.ground[q] == level[q]) sills.computeIfAbsent(level[q], k -> new ArrayList<>()).add(q);
                else if (x % STRIDE == 0 || z % STRIDE == 0) borders.merge(level[q], 1, Integer::sum);
            }
        }
        return borders.keySet().stream().filter(at -> sills.containsKey(at) && inOnePanel(t, sills.get(at)))
            .sorted(Comparator.<Float>comparingInt(borders::get).reversed().thenComparing(Comparator.naturalOrder()))
            .limit(3).flatMap(at -> sills.get(at).stream()).mapToInt(Integer::intValue).toArray();
    }

    private static boolean inOnePanel(SpillCases.Terrain t, List<Integer> columns) {
        int w = t.grid.width(), first = columns.getFirst();
        for (int q : columns) {
            int x = q % w, z = q / w;
            if (x % STRIDE == 0 || z % STRIDE == 0 || x / STRIDE != first % w / STRIDE || z / STRIDE != first / w / STRIDE) return false;
        }
        return true;
    }

    /**
     * Compares every dry port of the read set with the oracle. A panel outside of it must have the same levels on its border
     * before and after. Returns the panels with a dry column, once per surface.
     */
    private static int checkCertified(Grid grid, RegionalSpill spill, SpillCases.Terrain[] terrain, float[][] oracle,
                                      String name) {
        int sides = 0;
        for (int p = 0; p < grid.panels(); p++) {
            for (int j = 0; j < spill.ports && !spill.inSet[p]; j++) {
                int x = p % grid.tilesX() * grid.stride() + spill.portX[j];
                int z = p / grid.tilesX() * grid.stride() + spill.portZ[j];
                int q = terrain[0].at(x, z);
                if (floatToRawIntBits(oracle[0][q]) != floatToRawIntBits(oracle[1][q])) {
                    fail(name + " leaves out panel " + p + " although the level at " + x + ", " + z + " goes from "
                        + oracle[0][q] + " to " + oracle[1][q]);
                }
            }
            for (int s = 0; s < 2; s++) {
                if (!spill.inSet[p] || spill.plate[s][p] == RegionalSpill.Plate.NONE) continue;
                sides++;
                for (int j = 0; j < spill.ports; j++) {
                    int x = p % grid.tilesX() * grid.stride() + spill.portX[j];
                    int z = p / grid.tilesX() * grid.stride() + spill.portZ[j];
                    int q = terrain[s].at(x, z);
                    if (terrain[s].type[q] != SpillCases.DRY) continue;
                    if (floatToRawIntBits(oracle[s][q]) != floatToRawIntBits(spill.portLevel(s, grid.id(x, z)))) {
                        fail(name + " surface " + s + " port " + x + ", " + z + " expected " + oracle[s][q] + " got "
                            + spill.portLevel(s, grid.id(x, z)));
                    }
                }
            }
        }
        return sides;
    }

    private static void replay(String path, int seed, Set<Integer> excluded, int ports, int affected, int fills)
            throws Exception {
        var capture = new Capture(path, seed, excluded);
        var cache = new RegionalSpill.Cache();
        // The exterior holds a reference for the final audit read. Let that scope
        // and all of its workers finish before observing only the carry.
        verifyWindow(capture, cache, path, ports, affected, fills);
        var before = cache.retained();
        cache.retire(null);
        var after = cache.retained();
        assertTrue(before.workers() > 0 && before.plates() > 0);
        assertEquals(0, after.payloadBytes());
        assertEquals(0, after.bytes());
        System.out.println("WINDOW_RELEASE " + path + " before=" + before + " bytes=" + before.bytes()
            + " after=" + after + " bytes=" + after.bytes());
    }

    private static void verifyWindow(Capture capture, RegionalSpill.Cache cache, String path, int ports,
                                     int affected, int fills) throws Exception {
        var boundary = new Exterior(capture);
        try (var rows = new RowParallel(2)) {
            var workers = new RegionalSpill.Workers(rows, null, SolveControl.NONE).withBoundary(boundary);
            // Both coastal windows were reached entirely from outside. Request all covered panels even there.
            var plan = StitchedFillPlan.measure(capture.grid, capture.surface("before"), capture.surface("after"),
                null, workers, cache);
            var spill = boundary.solved;
            assertNotNull(spill);
            for (int p = 0; p < capture.grid.panels(); p++) {
                var panel = capture.meta.panels[p];
                assertEquals(panel.covered, spill.covers(p % SIDE, p / SIDE), "Coverage " + panel.id);
                assertEquals(panel.needed, spill.recovers(p % SIDE, p / SIDE), "Recovery " + panel.id);
            }
            checkPorts(capture, spill, ports, affected);
            var expected = checkFills(capture, plan, fills);
            checkRecovered(capture, spill, plan.heights(), expected);
            System.out.println("WINDOW " + path + " panels=" + capture.meta.coveredPanels + " ports=" + ports
                + " changed=" + affected + " fills=" + fills + " capacity=" + capture.grid.portCount()
                + " queueBytes=" + SpillQueuePages.bytes(capture.grid.portCount())
                + " peak=" + Arrays.toString(boundary.peak) + " decreases=" + Arrays.toString(boundary.decreases));
        }
    }

    private record Window(int xMin, int zMin, int edge, int portsPerPanel, int[] panelIds) {}
    private record Tile(int id, int x0, int z0, int nx, int nz, boolean covered, boolean needed,
                        int retainedBelow, int retainedClosed) {}
    private record Metadata(String format, String stage, int requestedSeed, Grid grid, Window window, Tile[] panels,
                            int coveredPanels, int exteriorRecords, int windowCuts, int windowFills,
                            int windowChanges, int windowJoins, int duplicateJoinKeys,
                            boolean windowPackedEqualsChanges) {}

    private static final class Capture {
        final Path dir;
        final Map<String, String> hashes = new HashMap<>();
        final MessageDigest digest;
        final Metadata meta;
        final Grid grid;

        Capture(String path, int seed, Set<Integer> excluded) throws Exception {
            Path root = Path.of(System.getProperty("rtf.fluvial.spillFixtures"));
            dir = root.resolve(path).resolve("run-1");
            var gson = new Gson();
            var manifest = gson.fromJson(Files.readString(root.resolve("manifest.json")), JsonObject.class);
            String windowName = dir.getParent().getFileName().toString();
            var group = seed == 42 ? manifest.getAsJsonObject("P2")
                : manifest.getAsJsonObject("P2-29").getAsJsonObject("windows").getAsJsonObject(windowName);
            String prefix = "captures/" + path + "/run-1/";
            for (var file : group.getAsJsonArray("files")) {
                var entry = file.getAsJsonObject();
                String name = entry.get("path").getAsString();
                if (name.startsWith(prefix)) {
                    assertNull(hashes.put(name.substring(prefix.length()), entry.get("sha256").getAsString()));
                }
            }
            digest = MessageDigest.getInstance("SHA-256");
            meta = gson.fromJson(new String(read("metadata.json"), StandardCharsets.UTF_8), Metadata.class);
            assertEquals("S1-P2-v1", meta.format);
            assertEquals("drainageJoins", meta.stage);
            assertEquals(seed, meta.requestedSeed);
            assertEquals(STRIDE, meta.grid.stride());
            assertEquals(EDGE, meta.window.edge);
            assertEquals(PORTS, meta.window.portsPerPanel);
            grid = new Grid(meta.window.xMin, meta.window.zMin, STRIDE, SIDE, SIDE);
            assertEquals(grid.panels(), meta.panels.length);
            assertEquals(grid.panels() - excluded.size(), meta.coveredPanels);
            for (int i = 0; i < grid.panels(); i++) {
                Tile p = meta.panels[i];
                assertEquals(meta.window.panelIds[i], p.id);
                assertEquals(grid.x0() + i % SIDE * STRIDE, p.x0);
                assertEquals(grid.z0() + i / SIDE * STRIDE, p.z0);
                assertEquals(meta.grid.x0() + p.id % meta.grid.tilesX() * STRIDE, p.x0);
                assertEquals(meta.grid.z0() + p.id / meta.grid.tilesX() * STRIDE, p.z0);
                assertEquals(!excluded.contains(p.id), p.covered, "S1 coverage " + p.id);
            }
        }

        byte[] read(String name) throws IOException {
            byte[] data = Files.readAllBytes(dir.resolve(name));
            assertEquals(hashes.get(name), HexFormat.of().formatHex(digest.digest(data)), name);
            return data;
        }

        ByteBuffer records(String name, int count, int bytes) throws IOException {
            byte[] data = read(name);
            assertEquals(Math.multiplyExact(count, bytes), data.length, name);
            return ByteBuffer.wrap(data);
        }

        /** The window on a grid of other panels. Every panel of it must be covered. */
        SpillCases.Terrain terrain(String side, Grid on) throws IOException {
            var out = new SpillCases.Terrain(on, Float.NaN);
            for (int i = 0; i < grid.panels(); i++) {
                var data = records(meta.panels[i].id + "-" + side + ".bin", CELLS, 9);
                var type = new byte[CELLS];
                var ground = new float[CELLS];
                var water = new float[CELLS];
                data.get(type).asFloatBuffer().get(ground).get(water);
                for (int z = 0; z < EDGE; z++) {
                    int from = z * EDGE, to = out.at(i % SIDE * STRIDE, i / SIDE * STRIDE + z);
                    System.arraycopy(type, from, out.type, to, EDGE);
                    System.arraycopy(ground, from, out.ground, to, EDGE);
                    System.arraycopy(water, from, out.water, to, EDGE);
                }
            }
            return out;
        }

        Surface surface(String side) throws IOException {
            ByteBuffer[] data = new ByteBuffer[grid.panels()];
            for (int i = 0; i < data.length; i++) {
                Tile p = meta.panels[i];
                if (p.covered) data[i] = records(p.id + "-" + side + ".bin", CELLS, 9);
            }
            return Surface.of((x, z, edge, ground, water, type) -> {
                int i = (z - grid.z0()) / STRIDE * SIDE + (x - grid.x0()) / STRIDE;
                assertEquals(EDGE, edge);
                assertNotNull(data[i], "Requested uncovered panel " + meta.panels[i].id);
                var input = data[i].duplicate();
                input.get(type);
                input.asFloatBuffer().get(ground).get(water);
            });
        }
    }

    private record Arc(int to, float weight) {}

    /** Contract the outside graph onto the cut. All coordinates and IDs come from the two grid layouts. */
    private static final class Exterior implements RegionalSpill.Boundary {
        final Capture capture;
        final float[][] contacts;
        final List<Map<Integer, List<Arc>>> arcs = List.of(new HashMap<>(), new HashMap<>());
        RegionalSpill solved;
        final int[] peak = new int[2];
        final long[] decreases = new long[2];

        Exterior(Capture capture) throws IOException {
            this.capture = capture;
            Grid grid = capture.grid, whole = capture.meta.grid;
            contacts = new float[2][grid.portCount()];
            for (float[] side : contacts) Arrays.fill(side, Float.POSITIVE_INFINITY);
            var local = new HashMap<Integer, Integer>();
            var active = new BitSet();
            for (int p = 0; p < grid.panels(); p++) {
                int id = capture.meta.panels[p].id;
                for (int j = 0; j < PORTS; j++) {
                    int here = grid.id(p % SIDE, p / SIDE, j);
                    local.put(whole.id(id % whole.tilesX(), id / whole.tilesX(), j), here);
                    if (includes(p)) active.set(here);
                }
            }
            assertEquals(grid.portCount(), local.size());
            ByteBuffer b = capture.records("exterior.bin", capture.meta.exteriorRecords, 28);
            while (b.hasRemaining()) {
                int side = b.getInt(), outside = b.getInt();
                int from = local.get(b.getInt()), to = b.getInt(), kind = b.getInt();
                float weight = b.getFloat(), external = b.getFloat();
                if (!active.get(from)) continue;
                assertTrue(outside >= 0 && outside < whole.panels());
                assertFalse(Float.isNaN(weight));
                switch (kind) {
                    case 0 -> assertEquals(-1, to);
                    case 1 -> {
                        assertFalse(local.containsKey(to), "Window level used as exterior input");
                        assertFalse(Float.isNaN(external));
                        weight = Math.max(weight, external);
                    }
                    case 2 -> {
                        int target = local.get(to);
                        if (active.get(target)) {
                            arcs.get(side).computeIfAbsent(from, k -> new ArrayList<>()).add(new Arc(target, weight));
                        }
                        continue;
                    }
                    default -> throw new AssertionError("Unknown exterior kind " + kind);
                }
                contacts[side][from] = Math.min(contacts[side][from], weight);
            }
        }

        @Override public boolean includes(int panel) {
            return capture.meta.panels[panel].covered;
        }

        @Override public boolean exteriorOutlet(int surface, int x, int z) {
            Grid whole = capture.meta.grid;
            int dx = capture.grid.x0() + x - whole.x0(), dz = capture.grid.z0() + z - whole.z0();
            return dx == 0 || dz == 0 || dx == whole.width() - 1 || dz == whole.height() - 1;
        }

        @Override public void seed(int surface, float[] levels) {
            for (int i = 0; i < levels.length; i++) levels[i] = Math.min(levels[i], contacts[surface][i]);
        }

        @Override public void visit(int surface, int id, float level, IndexedSpillQueue queue) {
            // On the final settlement no further pending key can improve.
            peak[surface] = queue.peak();
            decreases[surface] = queue.decreases();
            for (Arc arc : arcs.get(surface).getOrDefault(id, List.of())) {
                queue.lower(arc.to, Math.max(level, arc.weight));
            }
        }

        @Override public void solved(RegionalSpill spill) {
            assertNull(solved);
            solved = spill;
        }
    }

    private static void checkPorts(Capture c, RegionalSpill spill, int count, int affected) throws IOException {
        var data = c.records("ports.bin", c.grid.panels() * PORTS, 48);
        var seen = new BitSet();
        var changed = new BitSet();
        Grid whole = c.meta.grid;
        for (int p = 0; p < c.grid.panels(); p++) {
            Tile tile = c.meta.panels[p];
            for (int j = 0; j < PORTS; j++) {
                assertEquals(tile.id, data.getInt());
                assertEquals(j, data.getInt());
                assertEquals(whole.id(tile.id % whole.tilesX(), tile.id / whole.tilesX(), j), data.getInt());
                int q = SpillPerimeter.column(EDGE, j);
                assertEquals(tile.x0 + q % EDGE, data.getInt());
                assertEquals(tile.z0 + q / EDGE, data.getInt());
                data.position(data.position() + 12); // flags and both global seeds
                int old = data.getInt(), now = data.getInt();
                data.position(data.position() + 8); // rims
                if (!tile.covered) continue;
                int id = c.grid.id(p % SIDE, p / SIDE, j);
                seen.set(id);
                if (old != now) changed.set(id);
                checkBits("before port", tile.id, j, old, spill.portLevel(0, id));
                checkBits("after port", tile.id, j, now, spill.portLevel(1, id));
            }
        }
        assertEquals(count, seen.cardinality());
        assertEquals(affected, changed.cardinality());
    }

    private record Fill(double height, int flags, float kept) {}

    private static Map<Long, Fill> checkFills(Capture c, StitchedFillPlan.Plan plan, int count) throws IOException {
        var data = c.records("fills.bin", c.meta.windowFills, 24);
        var expected = new HashMap<Long, Fill>();
        int[] totals = new int[5];
        while (data.hasRemaining()) {
            long key = data.getLong();
            var fill = new Fill(data.getDouble(), data.getInt(), data.getFloat());
            assertNull(expected.put(key, fill));
            assertTrue(plan.heights().containsKey(key), "Missing fill at " + key);
            assertEquals(Double.doubleToRawLongBits(fill.height), Double.doubleToRawLongBits(plan.heights().get(key)),
                "Fill at " + key);
            for (int i = 0; i < totals.length; i++) totals[i] += (fill.flags >> i) & 1;
        }
        assertEquals(count, expected.size());
        assertEquals(expected.keySet(), plan.heights().keySet());
        assertArrayEquals(totals,
            new int[]{plan.fresh(), plan.margin(), plan.deepened(), plan.grown(), plan.enclosed()});

        // With no gorge cuts in these windows, every captured change and packed join must be a computed fill.
        assertEquals(0, c.meta.windowCuts);
        assertEquals(0, c.read("cuts.bin").length);
        assertEquals(0, c.meta.duplicateJoinKeys);
        assertTrue(c.meta.windowPackedEqualsChanges);
        checkHeights(c.records("changes.bin", c.meta.windowChanges, 16), plan.heights());
        checkHeights(c.records("joins.bin", c.meta.windowJoins, 16), plan.heights());
        return expected;
    }

    private static void checkHeights(ByteBuffer b, Map<Long, Double> actual) {
        var expected = new HashMap<Long, Double>();
        while (b.hasRemaining()) assertNull(expected.put(b.getLong(), b.getDouble()));
        assertEquals(expected, actual);
    }

    private static void checkRecovered(Capture c, RegionalSpill spill, Map<Long, Double> heights,
                                       Map<Long, Fill> expected) throws IOException {
        int[] panels = IntStream.range(0, c.grid.panels()).filter(p -> c.meta.panels[p].covered).toArray();
        assertEquals(c.meta.coveredPanels, panels.length);
        var levels = new ByteBuffer[c.grid.panels()];
        var retained = new byte[c.grid.panels()][];
        for (int p : panels) {
            int id = c.meta.panels[p].id;
            levels[p] = c.records(id + "-levels.bin", CELLS, 8);
            retained[p] = c.records(id + "-retained.bin", CELLS, 1).array();
        }
        var visited = new ArrayList<Integer>();
        spill.recover(panels, panel -> {
            int p = panel.tz * SIDE + panel.tx;
            checkPanel(c.meta.panels[p], panel, levels[p], retained[p], heights, expected);
            return p;
        }, visited::add);
        assertEquals(Arrays.stream(panels).boxed().toList(), visited);
    }

    private static void checkPanel(Tile tile, Panel p, ByteBuffer levels, byte[] retained,
                                   Map<Long, Double> heights, Map<Long, Fill> expected) {
        int below = 0, closed = 0;
        for (int i = 0; i < CELLS; i++) {
            int x = i % EDGE, z = i / EDGE;
            float old = p.oldLevel[i], now = p.level[i];
            float reference = levels.getFloat((CELLS + i) * Float.BYTES);
            checkBits("before level", tile.id, i, levels.getInt(i * Float.BYTES), old);
            checkBits("after level", tile.id, i, floatToRawIntBits(reference), now);
            int prior = below(p.oldType[i], p.oldGround[i], old);
            int formed = below(p.type[i], p.ground[i], now);
            long key = DrainageJoins.key(p.x0 + x, p.z0 + z);
            Double fill = formed == 0 ? null : heights.get(key);
            float finalGround = fill == null ? p.ground[i] : fill.floatValue();
            int left = below(p.type[i], finalGround, now);
            int flags = prior | (formed << 2) | (left << 4) | (fill == null ? 0 : 64);
            if ((prior & left & 2) != 0) flags |= 128;
            if ((retained[i] & 255) != flags) {
                fail("Retention panel " + tile.id + " column " + i
                    + " expected " + (retained[i] & 255) + " got " + flags);
            }
            if ((prior & 2) != 0 && (left & 1) != 0) {
                Fill target = expected.get(key);
                float ground = target == null ? p.ground[i] : (float) target.height;
                checkBits("retained depth", tile.id, i, floatToRawIntBits(reference - ground), now - finalGround);
            }
            if (fill != null) {
                Fill target = expected.get(key);
                boolean fresh = SpillClosure.fresh(p.oldType[i], p.oldGround[i], old, p.type[i], p.ground[i], now);
                boolean deepened = SpillClosure.deepened(p.oldType[i], p.oldGround[i], old,
                    p.type[i], p.ground[i], now);
                assertEquals((target.flags & 1) != 0, fresh);
                assertEquals((target.flags & 4) != 0, deepened);
                if (deepened) {
                    float kept = SpillClosure.kept(p.oldGround[i], old, now);
                    checkBits("kept", tile.id, i, floatToRawIntBits(target.kept), kept);
                    assertEquals((target.flags & 8) != 0, floatToRawIntBits(kept) == floatToRawIntBits(finalGround));
                }
            }
            // S1 counts shared columns only at their global owner, even on the crop's east and south edges.
            if (x < tile.nx && z < tile.nz) {
                if ((prior & left & 1) != 0) below++;
                if ((flags & 128) != 0) closed++;
            }
        }
        assertEquals(tile.retainedBelow, below);
        assertEquals(tile.retainedClosed, closed);
    }

    private static int below(byte type, float ground, float level) {
        if (type != RegionalSpill.DRY || !(level > ground)) return 0;
        return level - ground > 0.5f ? 3 : 1;
    }

    private static void checkBits(String kind, int panel, int index, int expected, float actual) {
        if (expected != floatToRawIntBits(actual)) {
            fail(kind + " panel " + panel + " index " + index + " expected " + Integer.toHexString(expected)
                + " got " + Integer.toHexString(floatToRawIntBits(actual)));
        }
    }
}
