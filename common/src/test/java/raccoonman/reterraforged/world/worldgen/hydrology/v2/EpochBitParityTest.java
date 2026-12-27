package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/** Pin the original f45bec65 drainage measurements and the five envelopes written by producer 29. */
class EpochBitParityTest {
    private static final int SEA = 160, WIDTH = SEA + 5;
    private static final Round6Contracts.EpochKey START = new Round6Contracts.EpochKey("strip", 15, 0);
    private static final Round6Contracts.EpochKey NEXT = new Round6Contracts.EpochKey("strip", 15, 1);
    private final List<String> receipts = new java.util.ArrayList<>();

    @Test
    void epochAndStoredBytes(@TempDir Path directory) throws IOException {
        var strip = new Strip();
        var domain = new Domain(new Bounds(0, 0, SEA + 4, 4), new Profile(128, 32, 4), strip, 128);
        var adaptive = new AdaptiveDrainage(domain, SolveControl.NONE);
        var base = adaptive.solveBase(START);
        var state = terrain();
        var routing = new FlowRouting(state.lattice);
        var flow = new EpochDrainage(state, routing);
        var timer = new StageTimer();
        try (var workers = new RowParallel(2)) {
            flow.rebuild(START, workers, SolveControl.NONE, timer, 1);
            assertTrue(flow.saddleCount() > 128 && flow.divideEdges() > flow.saddleCount());
            flow.applyAdaptive(base, strip, workers, SolveControl.NONE, timer);
            var ports = routing.materialPorts;
            assertEquals(4, ports.changed());
            assertEquals(1, ports.fallback());
            var rows = ports.transfers();
            assertEquals(base.ports().subList(0, 4), rows.stream().map(t -> t.port()).toList());
            // Spend in reverse order. Publication must still follow the adaptive port order.
            for (int i = rows.size() - 1; i >= 0; i--) {
                var row = rows.get(i);
                ports.transfer(row.donor(), row.receiver(), 1.0 / (i + 3));
            }
            var entry = receipt("entry", flow, routing);
            var tx = new EpochTransaction(state, flow, ErosionParameters.builder().build(), SolveControl.NONE, null);
            tx.begin(NEXT, new SedimentTransport.Report(), false);
            tx.stage(Round6Contracts.Stage.TRANSPORT);
            for (var row : rows) ports.transfer(row.donor(), row.receiver(), Math.nextUp(0.5));
            assertNotEquals(entry.material(), receipt("transport", flow, routing).material());
            tx.stage(Round6Contracts.Stage.FLOW);
            state.z[WIDTH + 15] = 1f; // Move a divide.
            state.z[2 * WIDTH + 31] = 5f; // Remove the first downhill crossing.
            flow.rebuild(NEXT, workers, SolveControl.NONE, timer, 1);
            assertTrue(flow.changedDivides() > 0);
            var proposed = adaptive.solve(NEXT, strip);
            flow.applyAdaptive(proposed, strip, workers, SolveControl.NONE, timer);
            assertEquals(3, routing.materialPorts.changed());
            assertNotEquals(entry.flow(), receipt("proposal", flow, routing).flow());
            receipts.add("adaptive base=" + base.fingerprint(SolveControl.NONE)
                + " proposal=" + proposed.fingerprint(SolveControl.NONE));
            tx.rollback();
            assertEquals(START, flow.key());
            assertEquals(entry, receipt("rollback", flow, routing));
        }
        storedIsland(directory);
        assertEquals(List.of(
            "entry saddles=197 stack=10748 rows=4 flow=55938977b0de58bb602ba422c45d9dddea5d3f876996c0bd5949865aba9602e6 material=6c7808ba55ad1228bbe5a8714943c2eb74510301d1f8e71499edfa85757b62e0",
            "transport saddles=197 stack=10748 rows=4 flow=55938977b0de58bb602ba422c45d9dddea5d3f876996c0bd5949865aba9602e6 material=ee7bbedee3fc5be37dac16f07d393acaacfd7306347d8ac59b6fd34c50890f2f",
            "proposal saddles=199 stack=10748 rows=3 flow=820d35aec6e445a4b17c75e89884eaf8d5e45cd8e0af3d1cf27bc37a3f28baa7 material=529d5dfe648868e366b19c018bc05b5d3a27b1ce283f7c0bf9ac47ddba66c423",
            "adaptive base=92d7a91a817a711ea6edbbc8fd7fce72c1ea491bcef701d4aec31f9e72ff32eb proposal=c08cea06a1a1192d17ae289ba084bb190286567a346963a55d8a93452c9363c4",
            "rollback saddles=197 stack=10748 rows=4 flow=55938977b0de58bb602ba422c45d9dddea5d3f876996c0bd5949865aba9602e6 material=6c7808ba55ad1228bbe5a8714943c2eb74510301d1f8e71499edfa85757b62e0",
            "island domain=88b907feeb5673b11d7f80d5af0255d9 algorithm=29 inputContentHash=1c482aef40e16de72ac36df5636feda4773a260ac6a3375acf54bc1b053f068b storedFormHash=bb3916479830ef5e39c86afa306b474e78d41adffb0aa49b446d8e1351733877",
            "domain sha256=2c2f64fa2bdbd389e1dd8c2ab959f9f33141c65c58627151e7efdb67e11ad912",
            "raster sha256=3fbb3439d2e9dd14fc73e2cbf1ec0b4c1a2547d3d20ba1e6ccaa4ac30ef3fdb3",
            "vectors sha256=81de21471be592d4332bfe3676c5a6dff672206815f857516ec15b084b1bfb5a",
            "rills sha256=2adfb12d5328129508636bf8b9d3f12833c61e5ee6b6369d67ca4a2d0c58b0e4",
            "manifest sha256=d9253a5b41318e3a461e077c1f1293294f4dcbd7188e6c7efc57c079d6af2b5c"
        ), receipts);
    }

    private record Receipt(String flow, String material) {}

    private Receipt receipt(String stage, EpochDrainage flow, FlowRouting routing) {
        String coarse = PreparationFingerprints.digest("coarse", out -> {
            out.writeInt(flow.divideEdges());
            out.writeInt(flow.changedDivides());
            out.writeInt(flow.changedBasins());
            out.writeInt(flow.changedReceivers());
            out.writeInt(flow.saddleCount());
            for (int i = 0; i < flow.saddleCount(); i++) {
                var pass = flow.saddle(i);
                out.writeLong(pass.firstBasin());
                out.writeLong(pass.secondBasin());
                out.writeLong(pass.firstNode());
                out.writeLong(pass.secondNode());
                out.writeInt(Float.floatToRawIntBits(pass.passHeight()));
            }
            out.writeInt(routing.outletCount);
            out.writeInt(routing.chunkCount);
            for (int i = 0; i <= routing.chunkCount; i++) out.writeInt(routing.chunkStart[i]);
            out.writeInt(routing.stackSize);
            for (int i = 0; i < routing.stackSize; i++) {
                int node = routing.stack[i];
                out.writeInt(node);
                out.writeInt(routing.receiver[node]);
                out.writeByte(routing.direction[node]);
                out.writeInt(Float.floatToRawIntBits(routing.area[node]));
                out.writeLong(flow.basinKey(node));
                out.writeInt(flow.flatRank(node));
                out.writeInt(Float.floatToRawIntBits(flow.spill(node)));
                out.writeLong(Double.doubleToRawLongBits(flow.geometricArea(node)));
            }
        });
        var ports = routing.materialPorts;
        var rows = ports.transfers();
        String material = PreparationFingerprints.digest("material", out -> {
            out.writeInt(ports.changed());
            out.writeInt(ports.fallback());
            out.writeLong(Double.doubleToRawLongBits(ports.transported()));
            out.writeInt(rows.size());
            for (var row : rows) {
                var port = row.port();
                var crossing = port.crossing();
                out.writeInt(port.from());
                out.writeInt(port.to());
                out.writeInt(crossing.fromX());
                out.writeInt(crossing.fromZ());
                out.writeInt(crossing.toX());
                out.writeInt(crossing.toZ());
                out.writeInt(Float.floatToRawIntBits(crossing.elevation()));
                out.writeBoolean(crossing.fixed());
                out.writeInt(Float.floatToRawIntBits(port.passHeight()));
                out.writeLong(port.outletId());
                out.writeLong(port.geometricArea());
                out.writeLong(Double.doubleToRawLongBits(port.weightedArea()));
                out.writeInt(row.donor());
                out.writeInt(row.receiver());
                out.writeLong(Double.doubleToRawLongBits(row.cubicBlocks()));
            }
        });
        receipts.add(stage + " saddles=" + flow.saddleCount() + " stack=" + routing.stackSize
            + " rows=" + rows.size() + " flow=" + coarse + " material=" + material);
        return new Receipt(coarse, material);
    }

    // Columns drain north. Short flats give equal-height passes. At each interface the donor
    // can instead travel east and rejoin its original outlet via the northwest diagonal.
    private static ErosionState terrain() {
        var lattice = new Lattice(WIDTH, 67, 1);
        var ground = new float[lattice.size];
        var land = new byte[lattice.size];
        var rain = new float[lattice.size];
        for (int z = 1; z < lattice.height - 1; z++) {
            for (int x = 1; x < WIDTH - 1; x++) {
                int i = z * WIDTH + x;
                land[i] = 1;
                rain[i] = 1f / (x + 1);
                ground[i] = 3 * z;
                if (z == 2 && x % 8 == 4) ground[i] = 3f;
                if (z == 2 && x % 32 == 31) ground[i] = 10f;
            }
        }
        var state = new ErosionState(lattice, ground, land, rain, rain, 0);
        for (int i = WIDTH; i < lattice.size; i++) if (lattice.onBorder(i)) state.makeWall(i);
        for (int x = 32; x <= SEA; x += 32) state.makeWall(WIDTH + x);
        return state;
    }

    private static final class Strip implements Source, Surface {
        @Override public Coverage coverage(Bounds box) {
            long sea = (long) Math.max(0, box.x1() - Math.max(SEA, box.x0())) * (box.z1() - box.z0());
            return new Coverage(box.area() - sea, sea, 0, 0);
        }

        @Override public boolean needsRefinement(Bounds box, int spacing, Coverage coverage) { return spacing > 4; }

        @Override public Site exactSample(int x, int z) {
            if (x >= SEA) return new Site(x, z, new Sample(0, 0), Kind.SEA, Terminal.SEA, (1L << 56) + 3);
            return new Site(x, z, new Sample(SEA - x, 1.0 / (x + 1)), Kind.OWNED, Terminal.NONE, Round6Contracts.NO_KEY);
        }

        @Override public Crossing crossing(Leaf from, Leaf to) {
            int step = Integer.compare(to.bounds().x0(), from.bounds().x0());
            int x = step > 0 ? from.bounds().x1() - 1 : from.bounds().x0();
            return new Crossing(x, 2, x + step, 2, (x & 32) == 0 ? -0.0f : 0.25f, to.site().kind() == Kind.SEA);
        }

        @Override public Sample sample(Leaf leaf) {
            var base = leaf.site().base();
            return new Sample(base.elevation(), base.runoff() * 1.125);
        }

        @Override public Crossing crossing(Leaf from, Leaf to, Crossing base) { return base; }
    }

    private void storedIsland(Path directory) throws IOException {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset();
        preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
        preset.rivers().rillsEnabled = true;
        preset.fluvialErosion().fastMode = false;
        preset.fluvialErosion().quality = FluvialQuality.DRAFT;
        preset.fluvialErosion().maximumComputedIslands = 1;
        preset.world().properties.spawnType = SpawnType.USER_SELECTED;
        preset.world().properties.spawnX = 0;
        preset.world().properties.spawnZ = 0;
        var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), 731);
        var store = new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(),
            CompressionCodec.DEFLATE);
        var service = CanonicalWorldFixture.service(store, 1, () -> 2L << 30,
            (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96, new AtomicInteger());
        var result = service.prepare(request, () -> false, ignored -> {});
        assertEquals(1, result.islands().size());
        var island = result.manifest().island(0);
        var canonical = result.canonicalLandmasses().get(island.domainId());
        assertEquals(ComputationProfile.STANDARD, canonical.profile());
        assertEquals(1, canonical.geometryKeys().size());
        assertNotNull(island.rills());
        var stored = StoredFormFiles.read(store, ArtifactLimits.PREVIEW, island.rasterKey(), island.vectorsKey());
        assertEquals(island.storedFormHash().value(), ContentHash.of(stored));
        receipts.add("island domain=" + island.domainId() + " algorithm=" + StoredFormFiles.PROD_ALGORITHM_VERSION
            + " inputContentHash=" + result.islands().getFirst().inputContentHash() + " storedFormHash=" + island.storedFormHash());
        for (var key : List.of(canonical.geometryKeys().getFirst(), island.rasterKey(), island.vectorsKey(),
                island.rills(), result.manifestKey())) {
            var bytes = Files.readAllBytes(store.directory().resolve(key.fileName()));
            receipts.add(key.kind().extension() + " sha256=" + ArtifactFingerprint.hash(bytes));
        }
    }
}
