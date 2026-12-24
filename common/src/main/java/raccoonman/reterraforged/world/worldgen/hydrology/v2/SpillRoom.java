package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * The workspace of one certification as far as it has come. The levels of both surfaces exist from its start. Working arrays and
 * plates are made for the panels that are read, often for none, so every step asks the owner before it makes them. What was asked
 * for stays until the certification ends. Coordinator only, while no pass of the workers runs.
 */
final class SpillRoom {
    private final DrainageJoins.ProofOwner owner;
    private final RegionalSpill.Grid grid;
    private final SpillWorkspacePlan.Retained carried;
    private final int lanes;
    private final boolean local, tracing;
    private int workers, panels;

    /** Asks for the levels and the directories. Without the local proof (local is false) every panel is read, so it asks for all. */
    SpillRoom(DrainageJoins.ProofOwner owner, RegionalSpill.Grid grid, SpillWorkspacePlan.Retained carried, int lanes,
              boolean local, boolean tracing) {
        this.owner = owner;
        this.grid = grid;
        this.carried = carried;
        this.lanes = lanes;
        this.local = local;
        this.tracing = tracing;
        ask(local ? 0 : Math.min(lanes, grid.panels()), local ? 0 : grid.panels());
    }

    /**
     * Before the read set grows to so many panels, and before workers take scratch. Any number of workers leads to the same
     * joins, so the owner has to find room for the panels and for one worker. More run at once where there is room for them.
     *
     * @return how many of {@code workers} may take scratch at once, at least one
     */
    int reserve(int workers, int panels) {
        int least = Math.max(this.workers, Math.min(workers, 1));
        panels = Math.max(panels, this.panels);
        if (least != this.workers || panels != this.panels) ask(least, panels);
        for (int more = workers; more > this.workers; more = (more + this.workers) / 2) {
            if (owner.spillWorkspaceIfFree(plan(more, panels), plan(more, grid.panels()).withQueue(grid))) this.workers = more;
        }
        return Math.min(workers, this.workers);
    }

    private void ask(int workers, int panels) {
        owner.spillWorkspace(plan(workers, panels));
        this.workers = workers;
        this.panels = panels;
    }

    private SpillWorkspacePlan plan(int workers, int panels) {
        return SpillWorkspacePlan.soFar(grid, carried, lanes, workers, panels, local, tracing);
    }
}
