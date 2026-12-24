package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RegionalSpill.Surface;

/** The comparison of the marked cells must lead to what the read of every selected panel led to. */
class SeamCompareTest {
    private static final int N = GateFixtures.FLAT_N;

    /** A valley that crosses the corner of the four frames of the lattice. There is no base outside of it. */
    private static float valley(int x, int z) {
        if (x < 0 || z < 0 || x > 1015 || z > 1015) return Float.NaN;
        return (float) (100 + 0.05 * x + 0.3 * Math.abs(z - 506 - 8 * Math.sin(x / 40.0)));
    }

    private static final class Base implements TerraceDrainage.ParallelHeightSource {
        final AtomicInteger frames = new AtomicInteger();

        @Override public float height(int x, int z) { return valley(x, z); }
        @Override public TerraceDrainage.HeightSource pointSampler() { return SeamCompareTest::valley; }
        @Override public void loadFrame(int x0, int z0, int edge, float[] destination) {
            frames.incrementAndGet();
            TerraceDrainage.ParallelHeightSource.super.loadFrame(x0, z0, edge, destination);
        }
    }

    private static final class Rasters {
        final float[] dz = new float[N * N], zFinal = new float[N * N];
        final byte[] flags = new byte[N * N], rock = new byte[N * N], detail = new byte[N * N];
        final short[] lake = new short[N * N];
        float lakeLevel = 176;
        double streamWidth = 6, streamLevel = 160;
        boolean brook;
        String[] read = {"sideReach", "16"};

        Rasters() {
            Arrays.fill(flags, (byte) StoredForm.OWNED);
            Arrays.fill(rock, (byte) 64);
            rect(70, 20, 80, 30, q -> {
                flags[q] |= StoredForm.FLOODPLAIN;
                zFinal[q] = 221;
            });
            lake(20, 90, 26, 96);
        }

        void lake(int x0, int z0, int x1, int z1) {
            rect(x0, z0, x1, z1, q -> {
                flags[q] |= StoredForm.LAKE;
                lake[q] = 1;
                zFinal[q] = 170;
            });
        }

        void rect(int x0, int z0, int x1, int z1, Consumer<Integer> node) {
            for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) node.accept(z * N + x);
        }

        StoredForm form() {
            var h = GateFixtures.flatForm(0, null, 0, 0, read).header;
            int nodes = 0;
            for (short l : lake) nodes += l;
            float[] f = new float[0];
            int[] i = new int[0];
            var lakes = ChannelVectors.of(new int[]{0}, f, f, f, f, f, i, i, new byte[0], new float[]{lakeLevel},
                new int[]{nodes}, 0.0, 0.0, 1, 1, new int[2], i);
            var form = new StoredForm(h, StoredForm.buildTiles(h, dz, zFinal, flags, lake, rock, null, detail), lakes);
            var streams = new ArrayList<GateFixtures.Drawn>();
            streams.add(new GateFixtures.Drawn().at(100, 300, streamLevel, streamWidth).to(900, 300, streamLevel, streamWidth, 64));
            if (brook) streams.add(new GateFixtures.Drawn().at(440, 470, 130, 6).to(580, 470, 130, 6, 64));
            return new StoredForm(h, form.tiles, GateFixtures.drawnVectors(form, streams.toArray(GateFixtures.Drawn[]::new)));
        }
    }

    private static StoredForm form(Consumer<Rasters> change) {
        var rasters = new Rasters();
        change.accept(rasters);
        return rasters.form();
    }

    private static Map<String, Consumer<Rasters>> changes() {
        var changes = new LinkedHashMap<String, Consumer<Rasters>>();
        changes.put("a dam at the corner of four frames", r -> r.rect(63, 61, 65, 66, q -> r.dz[q] = 8));
        changes.put("a dam before the border of two frames", r -> r.rect(50, 61, 52, 66, q -> r.dz[q] = 8));
        changes.put("a corrected node", r -> r.dz[40 * N + 100] = -5);
        changes.put("a final height", r -> r.rect(74, 24, 76, 26, q -> r.zFinal[q] = 226));
        changes.put("a loss of ownership", r -> r.rect(10, 60, 12, 66, q -> r.flags[q] = 0));
        changes.put("a lake level", r -> r.lakeLevel = 178);
        changes.put("a longer lake", r -> r.lake(27, 90, 29, 94));
        changes.put("a wider stream", r -> r.streamWidth = 14);
        return changes;
    }

    @Test
    void theFormsReadTheSameOutsideTheMarkedCells() {
        var before = new Rasters().form();
        for (var change : changes().entrySet()) {
            assertTrue(differing(before, form(change.getValue()), change.getKey()) > 0, change.getKey() + " changes nothing");
        }
    }

    @Test
    void theBandsOfASectionMarkNoCell() {
        var before = new Rasters().form();
        var after = form(r -> r.read = new String[]{"sideReach", "16", "cliffBands", "1"});
        assertTrue(DryBankCut.sections(after.vectors));
        assertEquals(List.of(), DrainageFootprint.select(before, after,
            new TerraceDrainage.BlockBase(0, 0, SeamCompareTest::valley)).frames());
        assertEquals(0, differing(before, after, "bands"));
        // They do reach the material of the same walls.
        var readers = new FluvialReader[]{new FluvialReader(before), new FluvialReader(after)};
        var samples = new BlockSample[]{new BlockSample(), new BlockSample()};
        int walls = 0;
        for (int z = 280; z <= 320; z++) {
            for (int x = 300; x <= 800; x++) {
                for (int s = 0; s < 2; s++) readers[s].sample(x, z, valley(x, z), samples[s]);
                assertEquals(samples[0].height, samples[1].height);
                if (samples[0].cliffBand != samples[1].cliffBand) walls++;
            }
        }
        assertTrue(walls > 0);
    }

    /** A dam across the valley and a deep gorge in both forms. Every node but these takes its correction. */
    private static StoredForm confined(int x0, int z0, int x1, int z1) {
        return form(r -> {
            r.read = new String[]{"sideReach", "16", "confinedTerrainWrites", "1"};
            r.brook = true;
            r.streamLevel = 60;
            r.rect(63, 61, 65, 66, q -> r.dz[q] = 8);
            Arrays.fill(r.detail, (byte) StoredForm.WRITE_SUPPORT);
            r.rect(x0, z0, x1, z1, q -> r.detail[q] = 0);
        });
    }

    @Test
    void aNodeThatOnlyOneFormAdmitsIsMarkedAsFarAsSectionsLookForIt() {
        var after = confined(0, 0, -1, -1);
        var dam = confined(63, 61, 65, 66);
        assertTrue(differing(dam, after, "the admitted dam") > 0);
        assertTrue(fills(dam, after) > 1000);
        // The walls of the gorge are more than 100 blocks high, so a section looks more than 40 blocks far.
        assertTrue(differing(confined(100, 43, 100, 43), after, "a node beside the gorge") > 0);
        assertTrue(differing(after, confined(100, 43, 100, 43), "a lost node beside the gorge") > 0);
        // The marks choose what every certification reads, so the expected fills come from a plan without them.
        for (int threads : new int[]{1, 16}) {
            assertEquals(fills(dam, after), certify(dam, after, new Base(), threads).header.drainageJoins.dryLifts);
        }
    }

    private static int fills(StoredForm before, StoredForm after) {
        var base = new TerraceDrainage.BlockBase(0, 0, SeamCompareTest::valley);
        try (var pool = new RowParallel(1, null, SolveControl.NONE)) {
            return StitchedFillPlan.measure(StitchedJoinInputs.grid(before.header, after.header, base),
                new StitchedJoinInputs.ReaderSurface(before), new StitchedJoinInputs.ReaderSurface(after), null,
                new RegionalSpill.Workers(pool, base.source(), SolveControl.NONE)).heights().size();
        }
    }

    /** The columns that read differently. Fails for one outside the marked cells. */
    private static int differing(StoredForm before, StoredForm after, String change) {
        var base = new TerraceDrainage.BlockBase(0, 0, SeamCompareTest::valley);
        int edge = DrainageFootprint.FRAME + 1, cells = edge * edge, differing = 0, unmarked = 0;
        var raw = new float[cells];
        var ground = new float[2][cells];
        var water = new float[2][cells];
        var type = new byte[2][cells];
        var frames = StitchedJoinInputs.footprint(new RegionalSpill.Grid(0, 0, DrainageFootprint.FRAME, 2, 2), base,
            DrainageFootprint.select(before, after, base).frames());
        var readers = new RegionalSpill.Sampler[]{
            new StitchedJoinInputs.ReaderSurface(before).sampler(), new StitchedJoinInputs.ReaderSurface(after).sampler()};
        for (int p = 0; p < 4; p++) {
            int x0 = p % 2 * DrainageFootprint.FRAME, z0 = p / 2 * DrainageFootprint.FRAME;
            base.source().loadFrame(x0, z0, edge, raw);
            for (int s = 0; s < 2; s++) readers[s].read(x0, z0, edge, raw, ground[s], water[s], type[s]);
            for (int q = 0; q < cells; q++) {
                boolean marked = frames[p] != null && frames[p].includes(q % edge, q / edge);
                if (!marked) unmarked++;
                byte t = type[0][q];
                if (t == type[1][q] && (t != RegionalSpill.DRY || ground[0][q] == ground[1][q])
                        && (t != RegionalSpill.WET || water[0][q] == water[1][q])) continue;
                differing++;
                assertTrue(marked, change + " reaches " + (x0 + q % edge) + ", " + (z0 + q / edge));
            }
        }
        assertTrue(unmarked > 0, change + " marks everything");
        return differing;
    }

    @Test
    void certificationOfTheMarkedCellsKeepsEveryJoin() {
        var before = new Rasters().form();
        for (var change : changes().entrySet()) {
            var after = form(change.getValue());
            // A source without point samplers keeps the read of every selected panel.
            var expected = certify(before, after, SeamCompareTest::valley, 1);
            if (change.getKey().startsWith("a dam")) assertTrue(expected.header.drainageJoins.dryLifts > 1000);
            for (int threads : new int[]{1, 16}) {
                assertEquals(ContentHash.of(expected), ContentHash.of(certify(before, after, new Base(), threads)),
                    change.getKey() + " with " + threads + " workers");
            }
        }
    }

    /** The owner of an island. The spill may never hold more than the certification has asked for. */
    private static final class Island implements SolveControl, DrainageJoins.ProofOwner {
        final StitchedJoinInputs.Carry carry = new StitchedJoinInputs.Carry();
        final List<SpillWorkspacePlan> plans = new ArrayList<>();
        SpillWorkspacePlan.Retained held;
        /** For how many workers this owner has room, and how many plans for more workers it was asked for. */
        int room = Integer.MAX_VALUE, offers;

        @Override public boolean cancelled() { return false; }
        @Override public void progress(String stage, double fraction) {}
        @Override public Lease proofLease() { return Lease.none(); }
        @Override public BufferedWriter openSeamTrace() { throw new AssertionError("no trace was asked for"); }

        @Override public void spillWorkspace(SpillWorkspacePlan plan) {
            if (!plans.isEmpty()) {
                covered(carry.cache.retained());
                assertTrue(plan.footprint().totalBytes() > plans.getLast().footprint().totalBytes(), plans + " " + plan);
            }
            plans.add(plan);
        }

        @Override public boolean spillWorkspaceIfFree(SpillWorkspacePlan plan, SpillWorkspacePlan whole) {
            assertTrue(whole.oldPanels() >= plan.oldPanels() && whole.queue() > 0 && whole.workers() == plan.workers(), plan + " " + whole);
            offers++;
            // The scratch of the first worker came with a plan of its own.
            long one = plans.stream().mapToLong(SpillWorkspacePlan::workers).filter(bytes -> bytes > 0).findFirst().orElseThrow();
            if (plan.workers() / one > room) return false;
            spillWorkspace(plan);
            return true;
        }

        @Override public void spillReleased(SpillWorkspacePlan.Retained before, SpillWorkspacePlan.Retained after) {
            covered(before);
            held = before;
        }

        private void covered(SpillWorkspacePlan.Retained held) {
            var asked = plans.getLast();
            assertTrue(held.poolBytes() <= asked.workers() + 1024, held + " " + asked);
            assertTrue(held.forestBytes() <= asked.oldPanels() + 1024, held + " " + asked);
        }
    }

    @Test
    void aCertificationAsksForScratchAndPlatesBeforeItMakesThem() {
        certifiesWithWhatItAskedFor("a dam at the corner of four frames");
    }

    /** This dam lies in two frames. The read goes on into the other two, whose plates are asked for behind the first ones. */
    @Test
    void aCertificationThatReadsOnAsksForThePlatesOfTheFurtherPanels() {
        for (var island : certifiesWithWhatItAskedFor("a dam before the border of two frames")) {
            long steps = island.plans.stream().mapToLong(SpillWorkspacePlan::oldPanels).filter(bytes -> bytes > 0).distinct().count();
            assertTrue(steps > 1, island.plans.toString());
        }
    }

    private static List<Island> certifiesWithWhatItAskedFor(String dam) {
        var before = new Rasters().form();
        var after = form(changes().get(dam));
        var expected = ContentHash.of(certify(before, after, new Base(), 1));
        var islands = new ArrayList<Island>();
        for (int threads : new int[]{1, 16}) {
            var island = new Island();
            assertEquals(expected, ContentHash.of(certify(before, after, new Base(), threads, island, null, island.carry)));
            var opening = island.plans.getFirst();
            assertEquals(0, opening.workers() + opening.oldPanels() + opening.queue());
            assertTrue(opening.proof() > 0 && opening.oldLevels() == opening.newLevels());
            assertTrue(island.plans.size() > 1);
            assertTrue(island.held.workers() > 0 && island.held.rawFrames() > 0 && island.held.plates() > 0, island.held.toString());
            islands.add(island);
        }
        return islands;
    }

    @Test
    void aCertificationGoesOnWithTheWorkersThatFindRoom() {
        var before = new Rasters().form();
        var after = form(changes().get("a dam at the corner of four frames"));
        var expected = ContentHash.of(certify(before, after, new Base(), 1));
        for (int room : new int[] {16, 3, 2, 1}) {
            var island = new Island();
            island.room = room;
            assertEquals(expected, ContentHash.of(certify(before, after, new Base(), 16, island, null, island.carry)));
            assertTrue(island.offers > 0);
            // Four panels differ, and as many of them have a frame at once as there are workers for them.
            assertEquals(Math.min(room, 4), island.held.rawFrames(), island.held.toString());
            assertTrue(island.held.workers() <= Math.min(room, 4), island.held.toString());
        }
    }

    @Test
    void aCertificationWithNothingToReadAsksOnce() {
        var before = new Rasters().form();
        var after = form(r -> r.rect(30, 30, 90, 90, q -> r.rock[q] = 10));
        var island = new Island();
        assertSame(after, certify(before, after, new Base(), 16, island, null, island.carry));
        assertEquals(1, island.plans.size());
        assertEquals(0, island.held.workers() + island.held.rawFrames() + island.held.plates());
    }

    @Test
    void markedPanelsThatReadTheSameNeedNoFrame() {
        var before = new Rasters().form();
        var after = form(r -> r.rect(30, 30, 90, 90, q -> r.rock[q] = 10));
        assertNotEquals(ContentHash.of(before), ContentHash.of(after));
        var base = new Base();
        assertEquals(4, DrainageFootprint.select(before, after, new TerraceDrainage.BlockBase(0, 0, base)).frames().size());
        assertSame(after, certify(before, after, base, 16));
        assertEquals(0, base.frames.get());
    }

    private static StoredForm certify(StoredForm before, StoredForm after, TerraceDrainage.HeightSource source, int threads) {
        return certify(before, after, source, threads, SolveControl.NONE, null);
    }

    private static StoredForm certify(StoredForm before, StoredForm after, TerraceDrainage.HeightSource source, int threads,
                                      SolveControl control, ThreadFactory factory) {
        return certify(before, after, source, threads, control, factory, null);
    }

    private static StoredForm certify(StoredForm before, StoredForm after, TerraceDrainage.HeightSource source, int threads,
                                      SolveControl control, ThreadFactory factory, StitchedJoinInputs.Carry carry) {
        var h = after.header;
        var ground = new float[N * N];
        var land = new byte[N * N];
        Arrays.fill(land, HydrologyInput.LAND);
        return DrainageJoins.certify(before, after, new HydrologyInput(h.originX, h.originZ, h.spacing, h.width, h.height,
            h.seaLevel, ground, land, land, ground, ground,
            ErosionParameters.builder().set("threads", Integer.toString(threads)).build(), new ChannelNetwork.Parameters(),
            h.read, control, factory).withBlockBase(new TerraceDrainage.BlockBase(0, 0, source)), null, carry);
    }

    /** A running game that takes workers away and pauses the solve over and over. */
    private static final class Game implements LiveSolveControl {
        private static final int[] ALLOWANCE = {40, 40, 2, 0, 1};
        final AtomicInteger probes = new AtomicInteger(), pauses = new AtomicInteger();

        @Override public boolean cancelled() { return false; }
        @Override public void progress(String stage, double fraction) {}
        @Override public int threadPriority() { return Thread.NORM_PRIORITY; }
        @Override public int checkpoint(boolean await) {
            if (await) return 1;
            int workers = ALLOWANCE[probes.getAndIncrement() / 3 % ALLOWANCE.length];
            if (workers == 0) pauses.incrementAndGet();
            return workers;
        }
    }

    @Test
    void pausesAndFewerWorkersDoNotChangeTheJoins() {
        var before = new Rasters().form();
        var after = form(changes().get("a dam at the corner of four frames"));
        var expected = ContentHash.of(certify(before, after, SeamCompareTest::valley, 1));
        var game = new Game();
        // Once the native census is over, production hands out this executor without its progress wrapper.
        var joined = certify(before, after, new Base(), 16, game, SharedRowBatches.factory(game, null));
        assertEquals(expected, ContentHash.of(joined));
        assertTrue(game.pauses.get() > 1, game.probes + " probes, " + game.pauses + " pauses");
    }

    @Test
    void theReadSetEndsWithExactLevelsOnItsPorts() {
        var grid = new RegionalSpill.Grid(-32, 64, 32, 7, 5);
        int unread = 0, lowered = 0;
        for (int seed = 1; seed <= 12; seed++) {
            var random = new Random(seed);
            var before = new SpillCases.Terrain(grid, 20f);
            for (int i = 0; i < 500; i++) {
                float height = 12 + 0.25f * random.nextInt(40);
                patch(random, before, random.nextInt(grid.width()), random.nextInt(grid.height()), 14, p -> before.dry(p, height));
            }
            for (int i = 0; i < 6; i++) {
                patch(random, before, random.nextInt(grid.width()), random.nextInt(grid.height()), 5, p -> before.wet(p, 10, 11));
            }
            var after = before.copy();
            patch(random, after, 100, 70, 20, p -> after.dry(p, 13));
            patch(random, after, 60, 60, 12, p -> after.dry(p, 22));
            var changed = SpillCases.changed(before, after);
            float[][] oracle = {SpillCases.oracle(before), SpillCases.oracle(after)};
            for (int threads : new int[]{1, 16}) {
                try (var pool = new RowParallel(threads, null, SolveControl.NONE);
                     var proof = new SeamProof(grid, threads, Lease.none())) {
                    var spill = RegionalSpill.measure(grid, Surface.of(before), Surface.of(after), changed,
                        new RegionalSpill.Workers(pool, null, SolveControl.NONE, null, null, null, proof));
                    lowered += (int) proof.stats.searched;
                    for (int p = 0; p < grid.panels(); p++) {
                        if (!spill.inSet[p]) {
                            unread++;
                            continue;
                        }
                        for (int j = 0; j < spill.ports; j++) {
                            int x = p % grid.tilesX() * grid.stride() + spill.portX[j];
                            int z = p / grid.tilesX() * grid.stride() + spill.portZ[j];
                            for (int s = 0; s < 2; s++) {
                                var terrain = s == 0 ? before : after;
                                if (terrain.type[before.at(x, z)] != SpillCases.DRY) continue;
                                assertEquals(Float.floatToRawIntBits(oracle[s][before.at(x, z)]),
                                    Float.floatToRawIntBits(spill.portLevel(s, grid.id(x, z))), "seed " + seed + " port " + x + ", " + z);
                            }
                        }
                    }
                }
            }
        }
        assertTrue(unread > 0 && lowered > 0);
    }

    @Test
    void aCutWithALargeBasinIsSplitIntoSeveralTasks() {
        var grid = new RegionalSpill.Grid(0, 0, 512, 3, 1);
        var before = new SpillCases.Terrain(grid, 10f);
        // The basin alone fills more than half of a search table. It opens on the border through six columns.
        for (int z = 80; z < 410; z++) for (int x = 513; x < 850; x++) before.dry(before.at(x, z), 5);
        for (int z = 100; z < 106; z++) for (int x = 500; x <= 512; x++) before.dry(before.at(x, z), 5);
        before.dry(before.at(512, 110), 5);
        before.dry(before.at(850, 200), 7);
        before.wet(before.at(851, 200), 4, 5);
        var after = before.copy();
        after.dry(after.at(499, 102), 4);
        var changed = SpillCases.changed(before, after);
        var full = SpillCases.plan(before, after, changed, 1);
        assertEquals(Map.of(DrainageJoins.key(499, 102), 7d), full.heights());
        for (int threads : new int[]{1, 16}) {
            try (var pool = new RowParallel(threads, null, SolveControl.NONE);
                 var first = new SeamProof(grid, threads, Lease.none());
                 var second = new SeamProof(grid, threads, Lease.none())) {
                var workers = new RegionalSpill.Workers(pool, null, SolveControl.NONE, null, "drainageJoins", null, first);
                var spill = RegionalSpill.measure(grid, Surface.of(before), Surface.of(after), changed, workers);
                assertEquals(1, spill.counts().read());
                assertEquals(0, first.stats.exhausted);
                // Seven cuts on two surfaces, each search in a table of its own. The walls stand at their level.
                assertEquals(14, first.stats.searched);
                assertEquals(14, first.stats.tasks);
                for (int s = 0; s < 2; s++) assertEquals(7, spill.portLevel(s, grid.id(512, 105)));
                // The plan reads the basin's panel too, to see that the fill does not enclose it.
                assertEquals(full.heights(), StitchedFillPlan.measure(grid, Surface.of(before), Surface.of(after), changed,
                    new RegionalSpill.Workers(pool, null, SolveControl.NONE, null, "drainageJoins", null, second)).heights());
            }
        }
    }

    private static final class Progress implements SolveControl, PublicationProgress {
        final List<Integer> built = new ArrayList<>();

        @Override public boolean cancelled() { return false; }
        @Override public void progress(String stage, double fraction) {}
        @Override public void publication(Step step, int completed, int total) {
            if (step == Step.JOIN_BUILD) built.add(completed);
        }
    }

    @Test
    void randomSurfacesKeepThePlanOfWholePanels() {
        var grid = new RegionalSpill.Grid(-512, 1024, 512, 3, 2);
        for (int seed = 1; seed <= 2; seed++) {
            var random = new Random(seed);
            var before = new SpillCases.Terrain(grid, 20f);
            for (int i = 0; i < 1400; i++) {
                // Half of the patches lie within the depth of a margin.
                float height = i % 2 == 0 ? 14 + 0.25f * random.nextInt(32) : 19.25f + 0.25f * random.nextInt(4);
                patch(random, before, random.nextInt(grid.width()), random.nextInt(grid.height()), 60, p -> before.dry(p, height));
            }
            for (int i = 0; i < 12; i++) {
                patch(random, before, random.nextInt(grid.width()), random.nextInt(grid.height()), 20, p -> before.wet(p, 12, 13));
            }
            var after = before.copy();
            for (int i = 0; i < 12; i++) {
                // Around the vertical border x = 512 and its corners, so the last panel on the right only takes part by levels.
                float lift = i % 3 == 0 ? -4 : 4;
                patch(random, after, 480 + random.nextInt(50), random.nextInt(grid.height()), 40, p -> {
                    if (after.type[p] == SpillCases.DRY) after.dry(p, before.ground[p] + lift);
                });
            }
            var marked = marked(before, after);
            var selected = new boolean[grid.panels()];
            int differing = 0;
            for (int p = 0; p < selected.length; p++) {
                selected[p] = marked[p] != null;
                if (selected[p]) differing++;
            }
            // Marked without a difference.
            selected[5] = true;
            assertEquals(null, marked[5]);
            marked[5] = new DrainageFootprint.Frame(5, new boolean[17 * 17]);
            marked[5].affected()[16 * 17 + 16] = marked[5].affected()[3] = true;

            var full = SpillCases.plan(before, after, selected, 1);
            assertTrue(full.fresh() > 0 && full.margin() > 0, "seed " + seed + " closes nothing");
            var counts = new HashMap<Boolean, String>();
            for (int threads : new int[]{1, 16}) {
                for (var footprint : new DrainageFootprint.Frame[][]{marked, null}) {
                    var progress = new Progress();
                    try (var pool = new RowParallel(threads, null, progress);
                         var proof = new SeamProof(grid, threads, Lease.none())) {
                        proof.footprint = footprint;
                        var plan = StitchedFillPlan.measure(grid, Surface.of(before), Surface.of(after), selected,
                            new RegionalSpill.Workers(pool, null, progress, null, "drainageJoins", null, proof));
                        assertEquals(new StitchedFillPlan.Plan(full.heights(), full.fresh(), full.margin(), full.deepened(),
                            full.grown(), full.enclosed(), full.volume(), full.deepest(), plan.panels()), plan);
                        assertEquals(differing, proof.stats.differing);
                        assertTrue(proof.stats.searched > 0);
                        // The work is the same for any number of workers, not only its result.
                        String work = new Gson().toJson(proof.stats).replaceFirst("\"bytes\":\\d+,", "");
                        String first = counts.putIfAbsent(footprint != null, work);
                        if (first != null) assertEquals(first, work);
                    }
                    assertEquals(progress.built.stream().sorted().toList(), progress.built);
                    assertEquals(differing + 1, progress.built.getLast());
                }
            }
        }
    }

    private static void patch(Random random, SpillCases.Terrain t, int x0, int z0, int size, Consumer<Integer> column) {
        int x1 = Math.min(t.grid.width(), x0 + 1 + random.nextInt(size)), z1 = Math.min(t.grid.height(), z0 + 1 + random.nextInt(size));
        for (int z = z0; z < z1; z++) for (int x = x0; x < x1; x++) column.accept(t.at(x, z));
    }

    /** Exactly the cells that hold a difference, with the border that the next panel owns. */
    private static DrainageFootprint.Frame[] marked(SpillCases.Terrain before, SpillCases.Terrain after) {
        var grid = before.grid;
        var frames = new DrainageFootprint.Frame[grid.panels()];
        for (int p = 0; p < frames.length; p++) {
            for (int z = 0; z < grid.edge(); z++) {
                for (int x = 0; x < grid.edge(); x++) {
                    int q = before.at(p % grid.tilesX() * grid.stride() + x, p / grid.tilesX() * grid.stride() + z);
                    if (before.ground[q] == after.ground[q]) continue;
                    if (frames[p] == null) frames[p] = new DrainageFootprint.Frame(p, new boolean[17 * 17]);
                    frames[p].affected()[z / 32 * 17 + x / 32] = true;
                }
            }
        }
        return frames;
    }

    @Test
    void theLowestFailedTaskDecidesForAnyNumberOfWorkers() {
        for (int threads : new int[]{1, 16}) {
            var merged = new ArrayList<Integer>();
            var later = new CountDownLatch(threads == 1 ? 0 : 1);
            try (var pool = new RowParallel(threads, null, SolveControl.NONE)) {
                var thrown = assertThrows(IllegalStateException.class, () -> SeamTasks.run(pool, 64, i -> {
                    if (i == 9) later.countDown();
                    if (i == 5) assertTrue(await(later));
                    if (i == 5 || i == 9) throw new IllegalStateException("task " + i);
                }, merged::add));
                assertEquals("task 5", thrown.getMessage());
                assertEquals(List.of(0, 1, 2, 3, 4), merged);
            }
        }
    }

    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(1, TimeUnit.MINUTES);
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
    }
}
