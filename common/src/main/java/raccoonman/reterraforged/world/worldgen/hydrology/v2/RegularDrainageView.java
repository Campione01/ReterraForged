package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Regular layout. The owner must retire this borrow before reusing RegularFlow.Storage. */
public final class RegularDrainageView extends DrainageView {
    RegularDrainageView(ChangeSet.Lease lease, RegularFlow source) {
        super(lease, source);
        switch (revision().identity().arm()) {
            case G_RESEARCH, G_CANDIDATE -> { }
            default -> throw new IllegalArgumentException("Native arm on regular flow");
        }
    }
}
