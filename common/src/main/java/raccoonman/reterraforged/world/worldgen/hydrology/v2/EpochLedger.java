package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * What the fixed epochs of a solve hold in the heap, in bytes, beyond the {@link SolverColumns#INPUT input} and the
 * {@link SolverColumns#SETTLED settled columns}. It asks the arrays that exist at that moment. The columns that the epochs lend to the
 * graph's flow are in the payload of the graph. Coordinator only, between two steps.
 *
 * @param touched one byte a node or null
 * @param callerBytes what the caller of the solver keeps beside it until the pack
 */
record EpochLedger(ErosionState state, EpochDrainage topology, FlowRouting routing, EpochWork work, EpochTransaction proposal,
                   boolean[] touched, long callerBytes) {
    /** Without the stack scratch and the material rows, which have a lease, and without the rollback bank. */
    long columns() {
        var regions = state.regions;
        return callerBytes + state.heldBytes() + topology.heldBytes() + state.epochColumns.heldBytes(regions) + work.heldBytes(regions)
            + proposal.markBytes() + regions.bytes(touched);
    }

    /** All that stays beside a graph while it is built or routed. The bank is there from the first epoch on. */
    long besideGraph() {
        return columns() + routing.retainedStackScratchBytes() + proposal.retainedRollbackBytes();
    }
}
