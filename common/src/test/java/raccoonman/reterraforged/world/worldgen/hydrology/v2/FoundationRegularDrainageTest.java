package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet.Arm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet.Revision;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.WriteScope.Right;

class FoundationRegularDrainageTest {
    private static Revision revision(Arm arm, int epoch) {
        var terrain = new ChangeSet.Terrain(42, "overworld", "terrain", "registry", "coast", "source",
            Double.doubleToRawLongBits(256));
        var id = new ChangeSet.Identity(arm, terrain, "island", "settings", 0,
            StoredFormFiles.PROD_ALGORITHM_VERSION, AdaptiveFacts.VERSION, StoredForm.VERSION);
        return new Revision(id, new EpochKey("flat", 30, epoch), epoch, 1, epoch, epoch, epoch, epoch, epoch);
    }

    @Test void bothAdaptersKeepTheirProducerOrderAndPreserveTheSameMaterialInput() {
        var lattice = new Lattice(17, 17, 8);
        var terrain = new Plateau(lattice);
        var domain = new Domain(new Bounds(0, 0, 136, 136), new Profile(128, 32, 8), terrain, 5000);
        var base = new float[lattice.size];
        var land = new byte[lattice.size];
        var weights = new float[lattice.size];
        for (int i = 0; i < land.length; i++) {
            if (!lattice.onBorder(i)) {
                land[i] = 1;
                base[i] = 12;
                weights[i] = 0.5f;
            }
        }
        var state = new ErosionState(lattice, base, land, weights, weights, 0);
        state.alluvium = new float[lattice.size];
        state.supply = new SparseColumn(lattice.size, 0f);
        int centre = lattice.size / 2;
        state.alluvium[centre] = 0.75f;
        state.supply.set(centre, 0.25f);
        var material = new EpochDrainage(state, new FlowRouting(lattice));
        var input = new AdaptiveEpochInput("flat", domain, (st, flow) -> leaf -> leaf.site().base(), null, 16);
        var key = revision(Arm.A0, 0).key();
        try (var rows = new RowParallel(1)) {
            material.rebuild(key, rows, SolveControl.NONE, new StageTimer(), 1.0);
            var nativeFlow = new AdaptiveDrainage(domain, SolveControl.NONE).solveBase(key);
            var regular = new RegularDrainage(input, 0, state, material, base, rows, SolveControl.NONE);
            var regularFlow = regular.solveBase(key, rows, 0);
            assertEquals(nativeFlow.coverage(), regularFlow.coverage());
            verify(nativeFlow, Arm.A0);
            verify(regularFlow, Arm.G_CANDIDATE);
            try (var lease = new Lease(revision(Arm.A0, 0))) {
                assertThrows(IllegalArgumentException.class, () -> DrainageView.borrow(lease, regularFlow));
                var copy = MaterialSnapshot.capture(lease, state, material, centre);
                assertEquals(state.groundAt(centre), copy.ground());
                assertEquals(material.weightedArea(centre), copy.weightedArea());
                assertEquals(material.geometricArea(centre), copy.geometricArea());
                assertEquals(16.0, copy.mobileCubicBlocks());
                state.alluvium[centre] = 0;
                assertEquals(0.75f, copy.cover());
                var lake = new MaterialSnapshot.LakeKey(key.domain(), 55, 9);
                var amount = new MaterialSnapshot.LakeFlow(lease.revision(), lake, copy.site(), 0, false, true, true);
                assertEquals(0, copy.effectiveFlow(lease, lake, amount));
                assertThrows(IllegalArgumentException.class, () -> copy.effectiveFlow(lease,
                    new MaterialSnapshot.LakeKey(key.domain(), 55, 10), amount));
            }
        } finally {
            material.releaseSaddles();
        }
    }

    private static void verify(Snapshot flow, Arm arm) {
        String digest = flow.fingerprint(SolveControl.NONE);
        var version = revision(arm, 0);
        var lease = new Lease(version);
        var view = DrainageView.borrow(lease, flow);
        assertEquals(flow.key(), view.key());
        assertEquals(flow.profile(), view.profile());
        assertEquals(flow.bounds(), view.bounds());
        assertEquals(flow.coverage(), view.coverage());
        assertEquals(flow.nodeCount(), view.nodeCount());
        assertEquals(flow.sampledNodeCount(), view.sampledNodeCount());
        assertEquals(flow.orderedCount(), view.orderedCount());
        for (int i = 0; i < view.orderedCount(); i++) assertEquals(flow.downstreamFirst(i), view.downstreamFirst(i));
        for (int i = 0; i < view.nodeCount(); i++) {
            assertEquals(flow.leaf(i), view.leaf(i));
            assertEquals(flow.leaf(i).bounds(), view.supportKey(i).bounds());
            assertEquals(flow.nodeKey(i), view.nodeKey(i));
            assertEquals(flow.x(i), view.x(i));
            assertEquals(flow.z(i), view.z(i));
            assertEquals(flow.ownedArea(i), view.ownedArea(i));
            assertEquals(flow.owned(i), view.owned(i));
            assertEquals(flow.receiver(i), view.receiver(i));
            assertEquals(flow.terminal(i), view.terminal(i));
            assertEquals(flow.basinKey(i), view.basinKey(i));
            assertEquals(flow.outletId(i), view.outletId(i));
            assertEquals(Float.floatToRawIntBits(flow.elevation(i)), Float.floatToRawIntBits(view.elevation(i)));
            assertEquals(Float.floatToRawIntBits(flow.spill(i)), Float.floatToRawIntBits(view.spill(i)));
            assertEquals(flow.flatRank(i), view.flatRank(i));
            assertEquals(flow.exactGeometricArea(i), view.exactGeometricArea(i));
            assertEquals(flow.geometricArea(i), view.geometricArea(i));
            assertEquals(Double.doubleToRawLongBits(flow.weightedArea(i)), Double.doubleToRawLongBits(view.weightedArea(i)));
        }
        assertEquals(flow.ports().size(), view.portCount());
        for (int i = 0; i < view.portCount(); i++) assertEquals(flow.ports().get(i), view.port(i));
        assertEquals(flow.saddleCount(), view.saddleCount());
        for (int i = 0; i < view.saddleCount(); i++) assertEquals(flow.saddle(i), view.saddle(i));
        assertEquals(digest, view.fingerprint(SolveControl.NONE));
        var coverage = flow instanceof RegularFlow grid
            ? RegularCoverage.publish(grid, List.of()).coverage() : AdaptiveCoverage.of(flow);
        var published = DrainageView.publishedSupport(coverage, 0);
        assertEquals(coverage.leaf(0).coverage().owned(),
            DrainageView.ownedAtAnchor(coverage, 0, published.siteX(), published.siteZ()));
        assertEquals(-1, DrainageView.ownedAtAnchor(coverage, 0, published.siteX() + 1, published.siteZ()));
        var next = new ChangeSet(version, revision(arm, 1), ChangeSet.Cause.COMMIT, List.of());
        try (var active = lease.advance(next)) {
            assertTrue(next.routingChanged());
            assertThrows(IllegalStateException.class, () -> view.receiver(0));
            assertThrows(IllegalStateException.class, view::portCount);
            assertThrows(IllegalArgumentException.class, () -> DrainageView.borrow(active, flow));
        }
    }

    @Test void rawPageDoesNotConferFilteredValuesOrWriteRights() {
        var v = revision(Arm.A0, 0);
        assertThrows(IllegalStateException.class, () -> v.require(revision(Arm.A_PRIME, 0)));
        var context = new SurfaceView.Context(SurfaceView.Stage.SHORE, "owner", "frozen", "filter",
            "tile", 1, "hybrid", 1, 1, 0);
        var key = new SurfaceView.Key(v, SurfaceView.Layer.RAW, SurfaceView.Unit.NORMALIZED_FLOAT, context, 2);
        assertThrows(IllegalArgumentException.class, () -> new SurfaceView.Key(v, SurfaceView.Layer.RAW,
            SurfaceView.Unit.BLOCKS_FLOAT, context, 2));
        var filtered = new SurfaceView.Key(v, SurfaceView.Layer.FILTERED, key.unit(), context, 2);
        var tile = new Bounds(-8, -8, 0, 0);
        var lease = new Lease(v);
        var raw = new SurfaceView(lease, key, tile, (x, z) -> Integer.toUnsignedLong(Float.floatToRawIntBits(-0f)));
        assertEquals(0x80000000L, raw.bitsAt(key, -8, -1));
        assertEquals(tile, raw.rawPage().bounds());
        var base = new SurfaceView.Key(v, SurfaceView.Layer.PUBLICATION_BASE, key.unit(), context, 2);
        var smooth = new SurfaceView(lease, filtered, tile, (x, z) -> Float.floatToRawIntBits(0.25f));
        var composed = new SurfaceView(lease, base, tile, (x, z) -> Float.floatToRawIntBits(0.75f));
        assertEquals(Float.floatToRawIntBits(0.25f), smooth.bitsAt(filtered, -8, -1));
        assertEquals(Float.floatToRawIntBits(0.75f), composed.bitsAt(base, -8, -1));
        assertThrows(IllegalStateException.class, smooth::rawPage);
        assertThrows(IllegalStateException.class, () -> composed.bitsAt(filtered, -8, -1));
        assertThrows(IllegalStateException.class, () -> raw.bitsAt(filtered, -8, -1));
        var recycled = new SurfaceView.Key(v, key.layer(), key.unit(), context, 3);
        assertThrows(IllegalStateException.class, () -> raw.bitsAt(recycled, -8, -1));
        assertThrows(IndexOutOfBoundsException.class, () -> raw.bitsAt(key, 0, -1));
        var scope = new WriteScope(lease, WriteScope.Phase.PREPARATION, (right, x, z) -> x == -1 && z == -1 &&
            (right == Right.CANONICAL_OWNERSHIP || right == Right.EXACT_OWNERSHIP || right == Right.SLOPE_RETREAT));
        scope.requireWrite(v, Right.SLOPE_RETREAT, -1, -1);
        assertFalse(scope.contains(v, Right.NUMERIC_CONSUMPTION, -1, -1));
        assertFalse(scope.contains(v, Right.COMMITTED_SUPPORT, -1, -1));
        assertThrows(IllegalStateException.class, () -> scope.requireWrite(v, Right.EPOCH_ELIGIBILITY, -1, -1));
        assertThrows(IllegalStateException.class, () -> scope.requireWrite(v, Right.DRY_REPAIR, -1, -1));
        assertThrows(IllegalArgumentException.class, () -> scope.requireWrite(v, Right.EXACT_OWNERSHIP, -1, -1));
        var changed = new ChangeSet(v, revision(Arm.A0, 1), ChangeSet.Cause.COMMIT, List.of(tile));
        assertTrue(changed.supportChanged());
        assertTrue(changed.touches(new Bounds(-1, -1, 1, 1)));
        assertFalse(changed.touches(new Bounds(0, 0, 8, 8)));
        lease.close();
        assertThrows(IllegalStateException.class, () -> raw.bitsAt(key, -1, -1));
        assertThrows(IllegalStateException.class, () -> scope.requireWrite(v, Right.SLOPE_RETREAT, -1, -1));
    }

    @Test void committedLayersAndFacesRoundTripThroughTheCanonicalContentHash() {
        assertTrue(MaterialSnapshot.columnOrder(1, -1) < MaterialSnapshot.columnOrder(-1, 1));
        assertTrue(MaterialSnapshot.shoreOrder(1, -1) > MaterialSnapshot.shoreOrder(-1, 1));
        assertTrue(MaterialSnapshot.columnOrder(-1, 1) < MaterialSnapshot.columnOrder(1, 1));
        var material = Material.TERRACE_GRAVEL;
        var sample = new BlockFacts.Column(64, 64, 300, Round6Contracts.NO_Y, WetKind.DRY, material,
            2, 7, false, 17, null, List.of(new BlockFacts.Face(3, 299, 300, material, 7)),
            List.of(new BlockFacts.Layer(material, 7, 299, 300)));
        var base = GateFixtures.flatForm(1, null, 0, 0);
        var stored = base.withBlockFacts(BlockFacts.of(List.of(sample)));
        String hash = ContentHash.of(stored);
        try (var lease = new Lease(revision(Arm.G_CANDIDATE, 1))) {
            var copy = MaterialSnapshot.Published.read(lease, new FluvialReader(stored), 64, 64);
            assertNotNull(copy);
            assertEquals(sample, copy.column());
            assertEquals(hash, ContentHash.of(base.withBlockFacts(BlockFacts.of(List.of(copy.column())))));
        }
    }

    @Test void topologyReturnsOnlyAfterUnbindAndDrain() {
        var job = new WorkspacePlan.WorkKey("run", 19, revision(Arm.A0, 0).identity(), "domain", 1, false);
        var active = new WorkspacePlan.WorkState(job, 4, Thread.NORM_PRIORITY, true, false);
        assertThrows(IllegalStateException.class, () -> active.requireAwait(true));
        var draining = new WorkspacePlan.WorkState(job, 1, Thread.NORM_PRIORITY, false, false);
        assertThrows(IllegalStateException.class, () -> draining.requireRelease(job));
        var done = new WorkspacePlan.WorkState(job, 1, Thread.NORM_PRIORITY, false, true);
        done.requireAwait(true);
        done.requireRelease(job);
        var page = new WorkspacePlan.LivePart(job, "ring", 1, 4, 1024, 768, 128, false, false, false);
        page.requireRetirement(done, 1, 0);
        assertThrows(IllegalStateException.class, () -> page.requireRetirement(done, 1, 1));
        assertThrows(IllegalStateException.class, () -> done.requireAwait(false));
        assertThrows(IllegalArgumentException.class, () -> new PreparationMetrics.Timing(1, 2, 5, 1, 1, 0));
        var time = new PreparationMetrics.Timing(1, 1, 5, 1, 1, 0);
        var sample = new PreparationMetrics.WorkSample(job, "probe", 1, "SHORE", "tile", 0, time, false, null);
        var volume = new PreparationMetrics.PageVolumes(sample, 2, 1, 1, 1, 1, 1, 8);
        var counts = new PreparationMetrics.PageCost(sample, 1, -1, -1, 1, 1, 0, 1, 0, 0);
        assertSame(volume.sample(), counts.sample());
        assertEquals(-1, counts.rawNewlyEvaluated());
    }

    @Test void exclusiveMeasurementsAndCapacityKeepUnknownSeparateFromZero() {
        var row = new PreparationMetrics("island", 0, "routing", 100, 20, -1, 1, 4);
        assertEquals(-1, row.workerCpuNanos());
        assertThrows(IllegalArgumentException.class, () -> new PreparationMetrics("island", 0, "routing", 1, 1, 2, 1, 0));
        assertEquals(31, new WorkspacePlan.PhaseFootprint(1, 2, 4, 8, 16).totalBytes());
        assertEquals(-1, new WorkspacePlan.PhaseFootprint(1, 2, 4, 8, -1).totalBytes());
        assertThrows(IllegalArgumentException.class, () -> new WorkspacePlan.PhaseFootprint(-2, 0, 0, 0, 0));
    }

    /** A shared 8-block source. Both engines see the same ownership and terminal IDs. */
    private record Plateau(Lattice lattice) implements Source {
        @Override public Coverage coverage(Bounds b) {
            int w = Math.max(0, Math.min(128, b.x1()) - Math.max(8, b.x0()));
            int h = Math.max(0, Math.min(128, b.z1()) - Math.max(8, b.z0()));
            return new Coverage(w * h, 0, 0, b.area() - w * h);
        }

        @Override public Site exactSample(int x, int z) {
            int cell = z / 8 * lattice.width + x / 8;
            return lattice.onBorder(cell)
                ? new Site(x, z, new Sample(0, 0), Kind.GUARD, Terminal.AUTHORIZED_PARTITION, cell)
                : new Site(x, z, new Sample(12, 0.5), Kind.OWNED, Terminal.NONE, Round6Contracts.NO_KEY);
        }

        @Override public Crossing crossing(Leaf from, Leaf to) {
            Bounds a = from.bounds(), b = to.bounds();
            int x = Math.clamp(to.site().x(), a.x0(), a.x1() - 1);
            int z = Math.clamp(to.site().z(), a.z0(), a.z1() - 1);
            return new Crossing(x, z, Math.clamp(x, b.x0(), b.x1() - 1), Math.clamp(z, b.z0(), b.z1() - 1),
                12f, true);
        }
    }
}
