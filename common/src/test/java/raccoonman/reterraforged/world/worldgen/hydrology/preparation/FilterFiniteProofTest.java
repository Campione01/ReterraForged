package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.InlandTerrainBounds;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptivePlacementBase.Layout;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

class FilterFiniteProofTest {
    static FiniteProofKey testKey(Layout layout) {
        var context = new SurfaceView.Context(SurfaceView.Stage.FINAL, "finite", "overlay",
            FiniteProofKey.filterVersion(), layout.toString(), layout.blocks().border(), "hybrid", 1, 1, 0);
        var surface = new SurfaceView.Key(RawHeightPagesTest.revision(0, 256), SurfaceView.Layer.FILTERED,
            SurfaceView.Unit.NORMALIZED_FLOAT, context, 1);
        return new FiniteProofKey(surface, layout, "owned-v1", null, FiniteProofKey.VERSION);
    }

    @Test
    void aBadSecondColumnDoesNotRejectTheFirstOrBecomeAnAllFinitePage() {
        var key = testKey(new Layout(3, 2, 2));
        int side = key.layout().blocks().size();
        int x = 5888, z = 9598;
        var renders = new AtomicInteger();
        try (var lease = new ChangeSet.Lease(key.surface().revision());
             var evidence = new NativeFiniteEvidence(key, lease, null, (a, b) -> a != x - 1, box -> true,
                 (tx, tz) -> {
                     assertEquals(46, tx);
                     assertEquals(74, tz);
                     renders.incrementAndGet();
                     float[] core = new float[side * side];
                     Arrays.fill(core, 1.0F);
                     // Mutate only the second official demand, well outside the first slot.
                     core[(z + 1 - tz * side) * side + x - tx * side] = Float.NaN;
                     return core;
                 }, SolveControl.NONE, 1)) {
            assertFalse(evidence.finiteHeight(x - 1, z));
            assertEquals(0, renders.get());
            assertTrue(evidence.finiteHeight(x, z));
            assertEquals(x, evidence.counts().firstFallbackX());
            assertEquals(z, evidence.counts().firstFallbackZ());
            var refusal = assertThrows(AdaptiveDrainage.Refusal.class, () -> evidence.finiteHeight(x, z + 1));
            assertEquals(AdaptiveDrainage.Reason.MISSING_SURFACE, refusal.reason());
            assertEquals("Nonfinite filtered native terrain at 5888, 9599", refusal.getMessage());
            assertEquals(1, renders.get());
            assertEquals(1, evidence.counts().renderedHits());
        }
    }

    @Test
    void oldVersionsLightAndPartialResultsCannotStandInForAFullCore() {
        var key = testKey(new Layout(1, 1, 1));
        var previous = new FiniteProofKey(key.surface(), key.layout(), key.ownership(), null, key.proofVersion() + 1);
        var other = new FiniteProofKey(key.surface(), key.layout(), "other", null, key.proofVersion());
        var expired = new SurfaceView.Key(key.surface().revision(), key.surface().layer(), key.surface().unit(),
            key.surface().context(), 0);
        var oldSlot = new FiniteProofKey(expired, key.layout(), key.ownership(), null, key.proofVersion());
        assertThrows(IllegalArgumentException.class, () -> new FiniteProofKey(key.surface(), new Layout(1, 2, 1),
            key.ownership(), null, key.proofVersion()));
        var page = new NativePublicationSurvey.Page(-1, -1, -1L, 16);
        page.allFinite = true;
        var lease = new ChangeSet.Lease(key.surface().revision());
        var evidence = new NativeFiniteEvidence(key, lease, null, (x, z) -> true, box -> box.x0() < 0,
            (tx, tz) -> fail("unexpected render"), SolveControl.NONE, 1);
        try (lease; evidence) {
            assertFalse(evidence.completed(key, page));
            page.ready = true;
            assertFalse(evidence.completed(previous, page));
            assertFalse(evidence.completed(other, page));
            assertFalse(evidence.completed(oldSlot, page));
            page.lightBits = new long[16];
            assertFalse(evidence.completed(key, page));
            page.lightBits = null;
            assertTrue(evidence.completed(key, page));
            assertTrue(evidence.finiteHeight(-1, -1));
            assertFalse(evidence.finiteHeight(32, 1), "mixed native/reader apron");
            assertFalse(evidence.finiteHeight(1 << 24, 1));
            page.allFinite = false;
            page.values = new float[1];
            assertFalse(evidence.completed(key, page));
            page.values = new float[1024];
            assertFalse(evidence.completed(key, page), "a partial mask is not a full render");
            Arrays.fill(page.bits, -1L);
            page.values[1023] = Float.NEGATIVE_INFINITY;
            assertTrue(evidence.completed(key, page));
            assertThrows(AdaptiveDrainage.Refusal.class, () -> evidence.finiteHeight(-1, -1));
            lease.close();
            assertThrows(IllegalStateException.class, () -> evidence.finiteHeight(-1, -1));
        }
        assertThrows(IllegalStateException.class, () -> evidence.finiteHeight(-1, -1));
    }

    @Test
    void limitedRetentionReplaysOnlyTheEvictedCoreAndNeverStoresAPartialResult() {
        var key = testKey(new Layout(1, 1, 1));
        var calls = new ArrayList<Integer>();
        try (var lease = new ChangeSet.Lease(key.surface().revision());
             var evidence = new NativeFiniteEvidence(key, lease, null, (x, z) -> true, box -> true,
                 (tx, tz) -> {
                     calls.add(tx);
                     return new float[tx == 3 ? 1023 : 1024];
                 }, SolveControl.NONE, 1)) {
            assertTrue(evidence.finiteHeight(-1, 0));
            assertTrue(evidence.finiteHeight(-2, 0));
            assertTrue(evidence.finiteHeight(0, 0));
            assertTrue(evidence.finiteHeight(-1, 0));
            assertEquals(List.of(-1, 0, -1), calls);
            assertThrows(IllegalStateException.class, () -> evidence.finiteHeight(96, 0));
            assertEquals(1, evidence.counts().retainedPages());
        }
        try (var lease = new ChangeSet.Lease(key.surface().revision());
             var noCache = new NativeFiniteEvidence(key, lease, null, (x, z) -> true, box -> true,
                 (tx, tz) -> new float[1024], SolveControl.NONE, 0)) {
            assertTrue(noCache.finiteHeight(-1, 0));
            assertTrue(noCache.finiteHeight(-1, 0));
            assertEquals(2, noCache.counts().fallbacks());
            assertEquals(0, noCache.counts().retainedPages());
        }
    }

    // Locate just one native core that straddles the inland edge of the shelf.
    // Neither a stored height nor the proof outcome chooses the ray answer.
    private record Pair(int x, int z, int shelfX, int shelfZ) {}

    private static Pair shorePair(Heightmap map) {
        var cell = new Cell();
        float cutoff = map.controlPoints().inland + 0.04F;
        for (int top = -8192; top < 8192; top += 128) {
            for (int left = -8192; left < 8192; left += 128) {
                int dry = -1, shelf = -1;
                for (int i = 0; i < 4; i++) {
                    int x = left + (i & 1) * 96, z = top + (i >>> 1) * 96;
                    map.continent().apply(cell.reset(), x, z);
                    float edge = cell.continentEdgeBeforeBay;
                    if (edge >= cutoff) dry = i;
                    if (edge < cutoff && edge > map.controlPoints().shallowOcean) shelf = i;
                }
                if (dry < 0 || shelf < 0) continue;
                int x = left + (dry & 1) * 96, z = top + (dry >>> 1) * 96;
                if (InlandTerrainBounds.provesFilterInputEnvelope(map, x, z, x + 8, z + 8)) {
                    return new Pair(x, z, left + (shelf & 1) * 96, top + (shelf >>> 1) * 96);
                }
            }
        }
        return fail("missing native shelf transition");
    }

    private static FluvialReader reader(int left, int top) {
        var header = new StoredForm.Header(StoredForm.VERSION, left, top, 2, 128, 128, 62, new ReadParameters());
        byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
        return new FluvialReader(new StoredForm(header, new StoredForm.Tile[]{tile}, vectors));
    }

    @Test
    void provesTheNativeApronAndRendersAtTheFirstUnknownShelfDemand() {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset();
        preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
        preset.world().continent.continentSkipping = 0;
        preset.island().enableArchipelago = false;
        preset.terrain().general.crossFadeRegionBorders = false;
        preset.filters().erosion = new FilterSettings.Erosion(250, 32, 0.20017183F, 0.1F, 1, 0);
        preset.filters().smoothing = new FilterSettings.Smoothing(2, 1.8F, 0.20017183F);
        var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 2, 2, null);
        var layout = new Layout(3, 2, 2);
        var base = testKey(layout);
        var key = FiniteProofKey.capture(base.surface(), layout, base.ownership(), context);
        var map = context.generator.getHeightmap();
        var filters = new WorldFilters(context);
        try {
            var pair = shorePair(map);
            int left = Math.floorDiv(pair.x, 128) * 128, top = Math.floorDiv(pair.z, 128) * 128;
            try (var reader = reader(left - 32, top - 32);
                 var lease = new ChangeSet.Lease(key.surface().revision())) {
                var island = new RealisticFluvialOverlay.Island(reader, left - 32, top - 32, left + 159, top + 159);
                var overlay = new RealisticFluvialOverlay(List.of(island), 256);
                var proof = new FilterFiniteProof(key, context, overlay);
                assertTrue(proof.supports(key));
                var wrong = new FiniteProofKey(key.surface(), layout, key.ownership(), key.inputs(), key.proofVersion() + 1);
                assertFalse(proof.supports(wrong));
                var generator = new TileGenerator(map, filters, 3, 2, 2);
                var calls = new AtomicInteger();
                NativePublicationSurvey.Renderer worker = (page, check) -> {
                    calls.incrementAndGet();
                    assertEquals(128 * 128, page.columns);
                    try (var tile = generator.generatePlacementBase(page.x, page.z, overlay, check)) {
                        var size = tile.getBlockSize();
                        var cells = tile.getBacking();
                        for (int z = 0; z < 128; z++) for (int x = 0; x < 128; x++) {
                            page.values[z * 128 + x] = cells[size.indexOf(x + 32, z + 32)].height;
                        }
                        assertTrue(Float.isFinite(page.values[page.find((pair.z - top) * 128 + pair.x - left)]));
                    }
                };
                try (var evidence = NativeFiniteEvidence.open(key, lease, proof, NativePublicationSurveyTest.OWNED,
                        box -> box.equals(new AdaptiveDrainage.Bounds(left - 32, top - 32, left + 160, top + 160)),
                        worker, SolveControl.NONE, 1)) {
                    assertTrue(evidence.finiteHeight(pair.x, pair.z));
                    assertTrue(evidence.finiteHeight(pair.x, pair.z));
                    assertEquals(0, calls.get());
                    assertTrue(proof.rectangles() > 0);
                    assertEquals(1, proof.shoreChecks());
                    assertTrue(evidence.finiteHeight(pair.shelfX, pair.shelfZ));
                    assertEquals(1, calls.get());
                    assertEquals(pair.shelfX, evidence.counts().firstFallbackX());
                    assertEquals(pair.shelfZ, evidence.counts().firstFallbackZ());
                    assertTrue(evidence.finiteHeight(pair.x, pair.z));
                    assertEquals(1, calls.get());
                    assertEquals(2, evidence.counts().proved());
                    assertEquals(1, evidence.counts().renderedHits());
                }
                // Vary a live setting without replacing the frozen renderer.
                preset.filters().erosion.depositeRate = Math.nextUp(0.0F);
                var changed = FiniteProofKey.capture(base.surface(), layout, base.ownership(), context);
                assertNotEquals(key.fingerprint(), changed.fingerprint());
                assertFalse(proof.supports(key));
                assertFalse(FilterFiniteProof.certifiedArithmetic(changed));

                // The inactive droplet controls exactly match the certified arithmetic.
                var e = preset.filters().erosion;
                e.depositeRate = 0;
                assertEquals(FiniteProofKey.filterVersion(), FiniteProofKey.filterVersion(preset.filters()));
                e.phacelle = new FilterSettings.Phacelle();
                var slope = FiniteProofKey.capture(base.surface(), layout, base.ownership(), context);
                var version = FiniteProofKey.filterVersion(preset.filters());
                assertNotEquals(FiniteProofKey.filterVersion(), version);
                assertNotEquals(key.fingerprint(), slope.fingerprint());
                assertFalse(proof.current());
                assertFalse(FilterFiniteProof.certifiedArithmetic(slope));
                var renderedOnly = new FilterFiniteProof(slope, context, overlay);
                assertTrue(renderedOnly.current());
                assertFalse(renderedOnly.supports(slope));
                e.dropletLifetime++;
                assertTrue(renderedOnly.current());
                assertEquals(slope, FiniteProofKey.capture(base.surface(), layout, base.ownership(), context));
                e.phacelle.roundingMax = Math.nextUp(e.phacelle.roundingMax);
                assertFalse(renderedOnly.current());
                assertNotEquals(slope, FiniteProofKey.capture(base.surface(), layout, base.ownership(), context));
                assertNotEquals(version, FiniteProofKey.filterVersion(preset.filters()));
            }
        } finally {
            filters.close();
            context.close();
        }
    }
}
