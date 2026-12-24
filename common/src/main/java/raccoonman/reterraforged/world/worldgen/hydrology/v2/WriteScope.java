package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Objects;

/**
 * Read-only evidence for one transaction phase. Each predicate comes from
 * its own authority. No permission is inferred from a successful height read.
 */
public final class WriteScope {
    public enum Phase { EPOCH, PREPARATION, PUBLISHED }
    public enum Right {
        CANONICAL_OWNERSHIP, EXACT_OWNERSHIP, EPOCH_ELIGIBILITY, COMMITTED_SUPPORT,
        NUMERIC_CONSUMPTION, SLOPE_RETREAT, DRY_REPAIR, PUBLISHED_COLUMN, APPLIED_COLUMN
    }

    @FunctionalInterface
    public interface Evidence {
        boolean contains(Right right, int worldX, int worldZ);
    }

    private final ChangeSet.Lease lease;
    private final Phase phase;
    private final Evidence evidence;

    /** The transaction owner freezes the predicates at the same barrier as the surface. */
    public WriteScope(ChangeSet.Lease lease, Phase phase, Evidence evidence) {
        this.lease = Objects.requireNonNull(lease);
        this.phase = Objects.requireNonNull(phase);
        this.evidence = Objects.requireNonNull(evidence);
    }

    public boolean contains(ChangeSet.Revision revision, Right right, int x, int z) {
        lease.revision().require(revision);
        return switch (right) {
            case EPOCH_ELIGIBILITY -> phase == Phase.EPOCH && evidence.contains(right, x, z);
            case SLOPE_RETREAT, DRY_REPAIR -> phase == Phase.PREPARATION && evidence.contains(right, x, z);
            case PUBLISHED_COLUMN, APPLIED_COLUMN -> phase == Phase.PUBLISHED && evidence.contains(right, x, z);
            default -> evidence.contains(right, x, z);
        };
    }

    /** Check the exact requested operation. Only the owning transaction may perform the write. */
    public void requireWrite(ChangeSet.Revision revision, Right operation, int x, int z) {
        if (operation != Right.EPOCH_ELIGIBILITY && operation != Right.SLOPE_RETREAT && operation != Right.DRY_REPAIR)
            throw new IllegalArgumentException("Read or ownership evidence cannot authorize a write");
        if (!contains(revision, Right.CANONICAL_OWNERSHIP, x, z)
                || !contains(revision, Right.EXACT_OWNERSHIP, x, z) || !contains(revision, operation, x, z))
            throw new IllegalStateException("Missing authority for " + operation);
    }
}
