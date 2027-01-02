package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/** Pin the original f45bec65 drainage measurements and the same island under both river writers. */
class EpochBitParityTest {
    private static final int SEA = 160, WIDTH = SEA + 5;
    private static final Round6Contracts.EpochKey START = new Round6Contracts.EpochKey("strip", 15, 0);
    private static final Round6Contracts.EpochKey NEXT = new Round6Contracts.EpochKey("strip", 15, 1);
    private final List<String> receipts = new java.util.ArrayList<>();
    private final List<String> released = new java.util.ArrayList<>();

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
            "island domain=88b907feeb5673b11d7f80d5af0255d9 algorithm=31 inputContentHash=1c482aef40e16de72ac36df5636feda4773a260ac6a3375acf54bc1b053f068b storedFormHash=b041523024a33611c6117bd3e890b1775619005abfcff34c87b7140d0a9f7772",
            "domain sha256=2c2f64fa2bdbd389e1dd8c2ab959f9f33141c65c58627151e7efdb67e11ad912",
            "raster sha256=1fc47989d31b3632d5b278d57430902c92e5139999f3f60619e78830a7ef2b4d",
            "vectors sha256=a53a9bfc7640204384cbab5eb5b69f274e463a18011e992374b732895395c455",
            "rills sha256=2d822c67b74cfd4a162ed69631d5836d003157ffb36609905c031c88bf45e01b",
            "manifest sha256=77b3b1a8e1d76137f9a89f3dc1e11db52e020635194a525f48d7d5087e455a17"
        ), receipts);
        assertEquals(List.of(
            "island domain=88b907feeb5673b11d7f80d5af0255d9 algorithm=32 inputContentHash=1c482aef40e16de72ac36df5636feda4773a260ac6a3375acf54bc1b053f068b storedFormHash=a75133c1962c445195bd0f3b156b3799712026d0dbbb54c15d6a400d7b3614fa",
            "raster sha256=d2d2088803f00a50f54c512389513f744fad0a40d53e9de4718b9249c7172c94",
            "vectors sha256=5c7b0740279e5d62331dd6212293e740ac85ed55dfba45566bba86bbf527ce74",
            "rills sha256=b1df96fcbb235fbdc6bab2eda951fc7d7fd8964837e83b4602f822b475364026",
            "manifest sha256=1e0b460af5d33fa4a31560704f83fc8c9da5798c8d77f14269d4ee7771395053",
            "island domain=88b907feeb5673b11d7f80d5af0255d9 algorithm=33 inputContentHash=1c482aef40e16de72ac36df5636feda4773a260ac6a3375acf54bc1b053f068b storedFormHash=a75133c1962c445195bd0f3b156b3799712026d0dbbb54c15d6a400d7b3614fa",
            "raster sha256=50d499d3bd63b5efa69745912ca7c190ae031d8b06e824b1d9d780d99a0b7878",
            "vectors sha256=f67eb69ffd9dbea08be1dca147cda1061b661b0ae32c7c25d8d0e994e60da352",
            "rills sha256=b1df96fcbb235fbdc6bab2eda951fc7d7fd8964837e83b4602f822b475364026",
            "manifest sha256=3f1132bf70ae4559659a905f575e9e7407161893cf8568cc4fc243ced250056e",
            "island domain=88b907feeb5673b11d7f80d5af0255d9 algorithm=34 inputContentHash=1c482aef40e16de72ac36df5636feda4773a260ac6a3375acf54bc1b053f068b storedFormHash=b7ac8c5c0f8e24a3b8d9502fe6f56f7f3a0042fee47f221f42053b5bea18f6fd",
            "raster sha256=6ab74a21b02adf4493304fce1be9d95f3aa848d6b65e0a780609bb12e6434c7c",
            "vectors sha256=449e52037c4030b39b92a2a5858ccfc44c1d2ffff68c67da5a09d1f7f28260d2",
            "rills sha256=e139d799b98cdc942a2931c0af0fbb3ce88ff401ade73d36daefe56f54cfea95",
            "manifest sha256=1ad10f8c93f3597205f65bb47513ab7f0059dbc54de135fcd1bd2385665c88c6",
            "island domain=88b907feeb5673b11d7f80d5af0255d9 algorithm=35 inputContentHash=1c482aef40e16de72ac36df5636feda4773a260ac6a3375acf54bc1b053f068b storedFormHash=b7ac8c5c0f8e24a3b8d9502fe6f56f7f3a0042fee47f221f42053b5bea18f6fd",
            "raster sha256=936d3374088eeb1bbd50befeaf96926973a886c68cad2b89ea4cd161c7e532c5",
            "vectors sha256=5d474a70ba4367d8989ef8fd6a4d1b1788083357e2b166f8014076bf61b600a9",
            "rills sha256=e139d799b98cdc942a2931c0af0fbb3ce88ff401ade73d36daefe56f54cfea95",
            "manifest sha256=15ddca0816c0eb0507b0718a6e5c7c592d9294d166744c2612192686b0d163c1"
        ), released);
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
        var input = result.islands().getFirst().inputContentHash();
        var previous = FluvialRepository.Identity.ofWorld(preset, request.worldSeed(), StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION);
        // From 34 on, the terrain key includes the active placement filter. The stored land stays identical.
        assertNotEquals(result.manifest().inputFingerprint(), previous.inputFingerprint());
        var expected = new HydrologyArtifactStore(directory.resolve("expected"), ArtifactLimits.PREVIEW,
            HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
        var rills = RillPlanArtifact.read(store, island.rills(), island.domainId(), island.storedFormHash());
        var plan = rebind(expected, island, input, RiverLine.withRiverPlanHeader(stored), previous, StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION, rills);
        var prior = plan.island(0);
        receipts.add(islandReceipt(prior, StoredFormFiles.RIVER_PLAN_PROD_ALGORITHM_VERSION, input));
        receipts.add(fileReceipt(store, canonical.geometryKeys().getFirst()));
        receipts.add(fileReceipt(expected, prior.rasterKey()));
        receipts.add(fileReceipt(expected, prior.vectorsKey()));
        receipts.add(fileReceipt(expected, prior.rills()));
        receipts.add(fileReceipt(expected, plan.key()));
        for (int version : new int[] { StoredFormFiles.FINER_RIVERS_PROD_ALGORITHM_VERSION, StoredFormFiles.OPEN_MOUTHS_PROD_ALGORITHM_VERSION,
                StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION }) {
            var identity = FluvialRepository.Identity.ofWorld(preset, request.worldSeed(), version);
            boolean soft = version == StoredFormFiles.SOFT_WATERS_PROD_ALGORITHM_VERSION;
            var projected = soft ? RiverLine.withSoftWatersHeader(stored) : RiverLine.withOpenMouthsHeader(stored);
            var manifest = rebind(expected, island, input, projected, identity, version, rills);
            var old = manifest.island(0);
            var reopened = StoredFormFiles.read(expected, ArtifactLimits.PREVIEW, old.rasterKey(), old.vectorsKey());
            assertEquals(old.storedFormHash().value(), ContentHash.of(reopened));
            released.addAll(List.of(islandReceipt(old, version, input), fileReceipt(expected, old.rasterKey()),
                fileReceipt(expected, old.vectorsKey()), fileReceipt(expected, old.rills()), fileReceipt(expected, manifest.key())));
            if (!soft) {
                assertEquals(previous.inputFingerprint(), identity.inputFingerprint());
                continue;
            }
            // With a legacy preset only the producer and the keys that bind it may change.
            assertEquals(identity, FluvialRepository.Identity.of(preset, request.worldSeed()));
            assertEquals(old.storedFormHash(), island.storedFormHash());
            assertEquals(old.rills(), island.rills());
            assertNotEquals(old.rasterKey(), island.rasterKey());
            assertNotEquals(old.vectorsKey(), island.vectorsKey());
            assertNotEquals(manifest.key(), result.manifestKey());
            var falls = rebind(expected, old, input, reopened, identity, StoredFormFiles.WATERFALLS_PROD_ALGORITHM_VERSION, rills);
            var priorIce = falls.island(0);
            released.addAll(List.of(islandReceipt(priorIce, StoredFormFiles.WATERFALLS_PROD_ALGORITHM_VERSION, input),
                fileReceipt(expected, priorIce.rasterKey()), fileReceipt(expected, priorIce.vectorsKey()),
                fileReceipt(expected, priorIce.rills()), fileReceipt(expected, falls.key())));
            var current = rebind(expected, old, input, reopened, identity, StoredFormFiles.ICE_SHORE_PROD_ALGORITHM_VERSION, rills);
            assertEquals(current.key(), result.manifestKey());
            assertEquals(priorIce.storedFormHash(), island.storedFormHash());
            assertNotEquals(falls.key(), current.key());
            for (var key : List.of(island.rasterKey(), island.vectorsKey(), island.rills(), result.manifestKey())) {
                assertEquals(-1L, Files.mismatch(expected.directory().resolve(key.fileName()), store.directory().resolve(key.fileName())), key::fileName);
            }
        }
    }

    private static String islandReceipt(WorldFluvialManifest.IslandEntryV3 island, int producer, ArtifactFingerprint input) {
        return "island domain=" + island.domainId() + " algorithm=" + producer
            + " inputContentHash=" + input + " storedFormHash=" + island.storedFormHash();
    }

    private static String fileReceipt(HydrologyArtifactStore store, ArtifactKey key) throws IOException {
        return key.kind().extension() + " sha256=" + ArtifactFingerprint.hash(Files.readAllBytes(store.directory().resolve(key.fileName())));
    }

    /** The rill payload includes the stored hash. Rebind the decoded plan, never plan the rills again. */
    private static WorldFluvialManifest.V3 rebind(HydrologyArtifactStore store, WorldFluvialManifest.IslandEntryV3 island,
                                                  ArtifactFingerprint input, StoredForm form, FluvialRepository.Identity id, int producer,
                                                  RillPlan plan) throws IOException {
        String domain = island.domainId();
        var stored = ArtifactFingerprint.parse(ContentHash.of(form));
        var rills = RillPlanArtifact.write(store, domain, stored, plan);
        var h = StoredFormFiles.rasterHeader(domain, id.unitsPerNormalized(), input, form.header, stored);
        var header = new RasterContainer.Header(h.storedFormVersion(), producer,
            domain, h.originX(), h.originZ(), h.spacing(), h.width(), h.height(), h.seaLevel(), h.readParameters(),
            h.unitsPerNormalized(), h.tile(), h.apronLow(), h.apronHigh(), h.tilesX(), h.tilesZ(), stored, input, h.profile());
        var raster = StoredFormFiles.rasterFingerprint(id.seed(), id.inputFingerprint(), id.settingsFingerprint(), header);
        var vectors = HydrologyArtifactFingerprints.vectors(raster, stored);
        var bound = new WorldFluvialManifest.IslandEntryV3(island.selectionOrdinal(), domain, raster, vectors, stored,
            island.originX(), island.originZ(), island.width(), island.height(), island.spacing(), island.ownedMinX(),
            island.ownedMinZ(), island.ownedMaxX(), island.ownedMaxZ(), island.enclosed(), island.riverContinents(), rills);
        store.writeRaster(bound.rasterKey(), header, StoredFormFiles.rasterTiles(form));
        var keys = new StoredFormFiles.Written(bound.rasterKey(), bound.vectorsKey(), stored);
        try (var file = FileChannel.open(store.directory().resolve(keys.vectors().fileName()), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            StoredFormFiles.writeVectorsFile(file, keys, domain, form, HydrologyArtifactCodecs.production(), ArtifactLimits.PREVIEW,
                HydrologyParallelism.direct());
        }
        var manifest = WorldFluvialManifest.V3.create(id.seed(), id.inputFingerprint(), id.settingsFingerprint(),
            new WorldFluvialManifest.IslandEntryV3[]{bound});
        var serializer = new WorldFluvialManifestSerializer.V3(manifest.key(), id.seed(), id.inputFingerprint(), id.settingsFingerprint());
        store.write(manifest.key(), manifest, serializer, CompressionCodec.DEFLATE);
        return manifest;
    }
}
