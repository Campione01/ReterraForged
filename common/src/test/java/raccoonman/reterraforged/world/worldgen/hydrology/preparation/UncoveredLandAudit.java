package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;

import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineLandComponents;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

/** Test-only D7 component census and current-owner coverage check around the FINAL computed lattice. */
public final class UncoveredLandAudit {
    public static final int SPACING = FineLandComponents.FINE_SPACING;
    public static final int OBSERVATION_MARGIN = 768;
    public static final String SCOPE = "All world-aligned 16-grid seeds in FINAL lattice bounds plus 768 blocks, including interior holes. "
        + "Seeded islets close beyond the window; components without a seed here and sub-16 raw LAND are not surveyed. "
        + "Counts are per observation window, not a deduplicated world census.";
    private static final byte SEA = 1, LAND = 2, CONNECTED = 3, CLOSED = 4;
    private static final int[][] NEIGHBORS = {{0, -1}, {-1, 0}, {1, 0}, {0, 1}};

    private UncoveredLandAudit() {}

    public enum Status { COMPLETE, PARTIAL_DISCOVERY_LIMIT, PARTIAL_OWNED_OUTSIDE_FINAL_LATTICE }
    public record Incomplete(int x, int z, CanonicalLandmassResolver.IncompleteReason reason) {}
    public record OutsideWitness(int x, int z, String ownership) {}
    /** Area is the complete fixed-16 component's sample count times 256, not an exact per-block coastline area. */
    public record Component(int seedX, int seedZ, int canonicalX, int canonicalZ, HydrologyBounds bounds,
                            int nodeCount, long areaBlocksSquared, FineLandComponents.Disposition disposition,
                            String fineOnlyId, Long nearestCoarseSite, Long nearestDistanceSquared,
                            boolean ownedByAuditedLandmass, long ownedOutsideFinalNodes) {}
    public record Result(HydrologyBounds latticeBounds, HydrologyBounds observationBounds, int spacing, Status status,
                         long windowSeedNodes, long sampledSeedNodes, long classifiedSeedNodes, List<Component> components,
                         long observedOwnedOutsideFinalNodes, List<OutsideWitness> outsideWitnesses, Incomplete incomplete) {
        public Result { components = List.copyOf(components); outsideWitnesses = List.copyOf(outsideWitnesses); }
        public boolean observationCompleted() { return status == Status.COMPLETE; }
        public boolean coverageViolation() { return observedOwnedOutsideFinalNodes != 0; }
        public long unownedComponentCount() { return count(FineLandComponents.Disposition.UNOWNED); }
        public long unownedAreaBlocksSquared() { return area(FineLandComponents.Disposition.UNOWNED); }
        public long largestUnownedAreaBlocksSquared() {
            return components.stream().filter(c -> c.disposition == FineLandComponents.Disposition.UNOWNED)
                .mapToLong(Component::areaBlocksSquared).max().orElse(0);
        }
        public long fineOnlyLandmassCount() { return count(FineLandComponents.Disposition.FINE_ONLY); }
        public long fineOnlyAreaBlocksSquared() { return area(FineLandComponents.Disposition.FINE_ONLY); }
        public List<Long> fineOnlyAreasBlocksSquared() {
            return components.stream().filter(c -> c.disposition == FineLandComponents.Disposition.FINE_ONLY)
                .map(Component::areaBlocksSquared).toList();
        }
        private long count(FineLandComponents.Disposition disposition) { return components.stream().filter(c -> c.disposition == disposition).count(); }
        private long area(FineLandComponents.Disposition disposition) {
            return components.stream().filter(c -> c.disposition == disposition).mapToLong(Component::areaBlocksSquared).sum();
        }
    }

    public static Result measure(GeneratorContext context, HydrologyDomainDescriptor descriptor, PreparationLattice finalLattice,
                                  BooleanSupplier cancelled) {
        if (context.fluvialOverlay() != null) throw new IllegalArgumentException("Component audit requires unmodified terrain");
        return measure(descriptor, finalLattice, TerrainSurfaceSampler.heightmap(context.generator.getHeightmap()), cancelled,
            CanonicalLandmassResolver.Limits.PRODUCTION);
    }

    static Result measure(HydrologyDomainDescriptor descriptor, PreparationLattice finalLattice, TerrainSurfaceSampler terrain,
                           BooleanSupplier cancelled, CanonicalLandmassResolver.Limits limits) {
        if (!finalLattice.enclosed()) throw new IllegalArgumentException("Audit needs the FINAL enclosed lattice");
        Objects.requireNonNull(cancelled);
        var covered = new HydrologyBounds(finalLattice.originX(), finalLattice.originZ(), finalLattice.maxX(), finalLattice.maxZ());
        var window = new HydrologyBounds(alignedMin(covered.minX()), alignedMin(covered.minZ()),
            alignedMax(covered.maxX()), alignedMax(covered.maxZ()));
        return new Scan(descriptor, covered, window, terrain, cancelled, limits).run();
    }

    private static final class Scan {
        final HydrologyDomainDescriptor descriptor;
        final LandmassKind ownerKind;
        final HydrologyBounds covered, window;
        final TerrainSurfaceSampler terrain;
        final BooleanSupplier cancelled;
        final CanonicalLandmassResolver.Scope scope;
        final LongOpenHashSet own;
        final int width, height;
        final byte[] state;
        final IntArrayFIFOQueue queue = new IntArrayFIFOQueue();
        final List<Component> components = new ArrayList<>();
        final List<OutsideWitness> outside = new ArrayList<>();
        long sampled, classified, ownedOutside;
        Status status = Status.COMPLETE;
        Incomplete incomplete;

        Scan(HydrologyDomainDescriptor descriptor, HydrologyBounds covered, HydrologyBounds window,
             TerrainSurfaceSampler terrain, BooleanSupplier cancelled, CanonicalLandmassResolver.Limits limits) {
            this.descriptor = descriptor;
            this.ownerKind = descriptor.canonicalKind().orElseThrow();
            this.covered = covered;
            this.window = window;
            this.terrain = Objects.requireNonNull(terrain);
            this.cancelled = cancelled;
            this.scope = new CanonicalLandmassResolver(limits).scope(new IslandDomainResolver.Request(descriptor.seed(),
                descriptor.presetFingerprint(), descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), terrain, cancelled, ignored -> {}));
            this.own = new LongOpenHashSet(descriptor.coarseLandMask());
            this.width = Math.toIntExact(((long) window.maxX() - window.minX()) / SPACING + 1);
            this.height = Math.toIntExact(((long) window.maxZ() - window.minZ()) / SPACING + 1);
            this.state = new byte[Math.toIntExact((long) width * height)];
        }

        Result run() {
            var sample = new TerrainSurfaceSampler.Sample();
            for (int i = 0; i < state.length; i++) {
                check(i);
                terrain.sample(x(i), z(i), sample);
                state[i] = sample.land() ? LAND : SEA;
                sampled++;
                if (state[i] == SEA) classified++;
            }
            // Positive four-neighbour paths to actual coarse LAND avoid repeated discovery on a large connected mainland.
            // This never classifies an isolated component; its closure always comes from the canonical scope below.
            for (int i = 0; i < state.length; i++) {
                check(i);
                if (state[i] == LAND && x(i) % FineLandComponents.COARSE_SPACING == 0 && z(i) % FineLandComponents.COARSE_SPACING == 0) {
                    connected(i);
                    if (status != Status.COMPLETE) return result();
                }
            }
            for (int i = 0; i < state.length; i++) {
                check(i);
                if (state[i] != LAND) continue;
                switch (scope.classifyKnownLand(x(i), z(i))) {
                    case CanonicalLandmassResolver.CoarseOwned coarse -> {
                        if (coarse.attachedClosedIslet() == null) connected(i);
                        else closed(i, coarse.attachedClosedIslet(), ownerKind == LandmassKind.COARSE && own.contains(coarse.coarseSite()));
                    }
                    case CanonicalLandmassResolver.FineOwned fine -> {
                        String id = fineId(fine.closed());
                        closed(i, fine.closed(), ownerKind == LandmassKind.FINE_ONLY && descriptor.id().value().equals(id));
                    }
                    case CanonicalLandmassResolver.Unowned unowned -> closed(i, Objects.requireNonNull(unowned.closed(), "Aligned LAND must have a closed component"), false);
                    case CanonicalLandmassResolver.Incomplete limited -> {
                        status = Status.PARTIAL_DISCOVERY_LIMIT;
                        incomplete = new Incomplete(x(i), z(i), limited.reason());
                    }
                }
                if (status != Status.COMPLETE) return result();
            }
            if (classified != state.length) throw new AssertionError("Completed component audit has unclassified seed nodes");
            return result();
        }

        private void connected(int seed) {
            follow(seed);
            while (!queue.isEmpty()) {
                int i = queue.dequeueInt();
                check(i);
                int x = x(i), z = z(i);
                if (!covered.contains(x, z) && ownerKind == LandmassKind.COARSE
                    && own.contains(scope.nearestCoarseSiteForConnectedLand(x, z))) {
                    ownedOutside++;
                    outside.add(new OutsideWitness(x, z, "COARSE_CONNECTED"));
                    status = Status.PARTIAL_OWNED_OUTSIDE_FINAL_LATTICE;
                    return;
                }
                int ix = i % width, iz = i / width;
                for (int[] step : NEIGHBORS) {
                    int nx = ix + step[0], nz = iz + step[1];
                    if (nx >= 0 && nz >= 0 && nx < width && nz < height) follow(nz * width + nx);
                }
            }
        }

        private void follow(int i) {
            if (state[i] != LAND) return;
            state[i] = CONNECTED;
            classified++;
            queue.enqueue(i);
        }

        private void closed(int seed, FineLandComponents.ClosedIslet closed, boolean ours) {
            long outsideNodes = 0;
            for (long node : closed.nodes()) {
                LatticeSampler.checkCancelled(cancelled);
                int x = Math.multiplyExact(HydrologyDomainDescriptor.unpackX(node), SPACING);
                int z = Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(node), SPACING);
                if (window.contains(x, z)) {
                    int index = (int) (((long) z - window.minZ()) / SPACING) * width + (int) (((long) x - window.minX()) / SPACING);
                    if (state[index] == LAND) { state[index] = CLOSED; classified++; }
                }
                if (ours && !covered.contains(x, z)) {
                    outsideNodes++;
                    if (outside.size() < 32) outside.add(new OutsideWitness(x, z, closed.disposition().name()));
                }
            }
            var nearest = closed.nearestMatch();
            components.add(new Component(x(seed), z(seed), closed.canonicalAnchorX(), closed.canonicalAnchorZ(), closed.bounds(),
                closed.nodeCount(), closed.areaBlocksSquared(), closed.disposition(),
                closed.disposition() == FineLandComponents.Disposition.FINE_ONLY ? fineId(closed) : null,
                nearest.isPresent() ? nearest.get().site() : null, nearest.isPresent() ? nearest.get().distanceSquared() : null,
                ours, outsideNodes));
            ownedOutside += outsideNodes;
            if (outsideNodes != 0) status = Status.PARTIAL_OWNED_OUTSIDE_FINAL_LATTICE;
        }

        private String fineId(FineLandComponents.ClosedIslet closed) {
            return HydrologyDomainId.create(descriptor.seed(), descriptor.presetFingerprint(), closed.canonicalAnchorX(),
                closed.canonicalAnchorZ(), LandmassKind.FINE_ONLY.identityVersion()).value();
        }
        private int x(int index) { return Math.toIntExact(window.minX() + (long) (index % width) * SPACING); }
        private int z(int index) { return Math.toIntExact(window.minZ() + (long) (index / width) * SPACING); }
        private void check(int index) { if ((index & 1023) == 0) LatticeSampler.checkCancelled(cancelled); }
        private Result result() {
            return new Result(covered, window, SPACING, status, state.length, sampled, classified, components, ownedOutside, outside, incomplete);
        }
    }

    private static int alignedMin(int block) {
        return (int) (Math.ceilDiv(Math.max(Integer.MIN_VALUE, (long) block - OBSERVATION_MARGIN), SPACING) * SPACING);
    }
    private static int alignedMax(int block) {
        return (int) (Math.floorDiv(Math.min(Integer.MAX_VALUE, (long) block + OBSERVATION_MARGIN), SPACING) * SPACING);
    }
}
