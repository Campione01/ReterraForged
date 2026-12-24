package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;
import java.util.Objects;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;

/**
 * One solve's handoff at a coordinator barrier. Regions are half-open world block
 * footprints of changed inputs, not a proof of the downstream closure. An empty
 * list with changed revisions means no spatial bound is known.
 */
public record ChangeSet(Revision before, Revision after, Cause cause, List<Bounds> regions) {
    public enum Cause { REBUILD, REROUTE, LAKE_REORDER, COMMIT, ROLLBACK }
    public enum Arm { A0, A_PRIME, AL, G_RESEARCH, G_CANDIDATE, NATIVE_FLOOR }

    /** Immutable recipe shared by raw-page and terrain-batch owners. Scale is the original unit bits. */
    public record Terrain(long seed, String dimension, String terrainHash, String registryHash,
                          String coastPolicy, String samplerVersion, long scaleBits) {
        public Terrain {
            if (dimension.isBlank() || terrainHash.isBlank() || registryHash.isBlank()
                    || coastPolicy.isBlank() || samplerVersion.isBlank())
                throw new IllegalArgumentException("Missing terrain identity");
        }
    }

    /** Separate content semantics from transport. Input covers ownership, grid and forcing. */
    public record Identity(Arm arm, Terrain terrain, String inputHash, String settingsHash, long attempt,
                           int algorithm, int canonicalVersion, int transportVersion) {
        public Identity {
            Objects.requireNonNull(arm);
            Objects.requireNonNull(terrain);
            if (inputHash.isBlank() || settingsHash.isBlank() || attempt < 0
                    || algorithm < 0 || canonicalVersion < 0 || transportVersion < 0)
                throw new IllegalArgumentException("Missing solve identity");
        }
    }

    /**
     * generation changes on every handoff, including a retry within an epoch.
     * layout identifies the index space. route changes on re-solve, even if
     * the resulting graph compares equal. Lake numbering belongs to lakes.
     */
    public record Revision(Identity identity, EpochKey key, long generation, long layout, long surface,
                           long material, long route, long lakes, long rights) {
        public Revision {
            Objects.requireNonNull(identity);
            Objects.requireNonNull(key);
            if (generation < 0 || layout < 0 || surface < 0 || material < 0 || route < 0 || lakes < 0 || rights < 0)
                throw new IllegalArgumentException("Negative revision");
        }

        public void require(Revision actual) {
            if (!equals(actual)) throw new IllegalStateException("Different solve, epoch or revision");
        }
    }

    public ChangeSet {
        Objects.requireNonNull(cause);
        regions = List.copyOf(regions);
        if (!before.identity.equals(after.identity) || !before.key.domain().equals(after.key.domain())
                || before.key.age() != after.key.age() || before.key.epoch() > after.key.epoch()
                || before.generation >= after.generation || before.layout > after.layout
                || before.surface > after.surface || before.material > after.material
                || before.route > after.route || before.lakes > after.lakes || before.rights > after.rights)
            throw new IllegalArgumentException("Incompatible handoff");
    }

    /** Query the expanded dependency footprint (including filter halo), never just its centre.
     * Locality for drainage requires the caller's closure proof. */
    public boolean touches(Bounds support) {
        if (regions.isEmpty() || cause == Cause.ROLLBACK || before.layout != after.layout) return true;
        for (Bounds b : regions) {
            if (b.x0() < support.x1() && support.x0() < b.x1()
                    && b.z0() < support.z1() && support.z0() < b.z1()) return true;
        }
        return false;
    }

    /** A changed lake can alter effective supply and selection without changing a geometric receiver. */
    public boolean routingChanged() {
        return cause == Cause.ROLLBACK || cause == Cause.REBUILD || cause == Cause.REROUTE
            || !before.key.equals(after.key) || before.layout != after.layout || before.route != after.route
            || before.surface != after.surface;
    }

    public boolean supplyChanged() {
        return routingChanged() || cause == Cause.LAKE_REORDER || before.lakes != after.lakes;
    }

    public boolean supportChanged() {
        return supplyChanged() || before.material != after.material || before.rights != after.rights;
    }

    /**
     * One shared borrow for a batch of reads. The caller joins workers before
     * closing it and closes it before abort, commit or reuse of the backing pages.
     * A rejected proposal never reopens the previous generation.
     */
    public static final class Lease implements AutoCloseable {
        private final Revision revision;
        private volatile boolean closed;

        public Lease(Revision revision) {
            this.revision = Objects.requireNonNull(revision);
        }

        public Revision revision() {
            if (closed) throw new IllegalStateException("Expired hydrology view");
            return revision;
        }

        public Lease advance(ChangeSet changes) {
            revision().require(changes.before);
            close();
            return new Lease(changes.after);
        }

        @Override public void close() {
            closed = true;
        }
    }
}
