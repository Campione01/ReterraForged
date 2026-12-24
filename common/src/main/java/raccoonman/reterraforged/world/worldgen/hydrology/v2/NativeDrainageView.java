package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Snapshot;

/** Native logical leaf order. Active storage slots are never exposed. */
public final class NativeDrainageView extends DrainageView {
    NativeDrainageView(ChangeSet.Lease lease, Snapshot source) {
        super(lease, source);
        switch (revision().identity().arm()) {
            case G_RESEARCH, G_CANDIDATE -> throw new IllegalArgumentException("Regular arm on native flow");
            default -> { }
        }
        if (source instanceof RegularFlow) throw new IllegalArgumentException("Expected native flow");
    }
}
