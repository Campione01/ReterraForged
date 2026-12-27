package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * What a solve for publication gives back between its last steps, each time after the last reader, so that the next step finds
 * room in the heap instead of growing it. The other outputs hand everything to their caller. The ledger still counts what goes
 * here, like the workspace that its figures are taken from.
 */
final class PublicationHandover {
    private PublicationHandover() {}

    /** After the last epoch. The network reads the receivers, the basins and the layout of its flow and no transported volume. */
    static void toNetwork(ErosionSolver.Result solved) {
        if (solved.adaptiveFlow instanceof RegularFlow flow) {
            // The surface of the last flow lies in step columns of the epochs.
            var columns = solved.state.packColumns;
            if (columns != null && flow.grid != null) {
                columns.take(flow.grid.surface);
                columns.take(flow.grid.hint);
                columns.take(flow.grid.closed);
            }
            flow.keepRoutes();
        }
        solved.releaseSediment();
    }

    /** After the belt has routed for the last time. Coverage, corridors and landforms read the layout of the flow. */
    static void toPack(ErosionSolver.Result solved, AdaptiveEpochInput epoch, Runnable releaseMaterial) {
        if (epoch != null && RiverPieces.table()) {
            epoch.surface().endRouting();
            // Packing reads the final stack, areas and receivers, never the traversal pages or transported port volumes.
            releaseMaterial.run();
        }
        if (solved.adaptiveFlow instanceof RegularFlow flow) flow.keepLayout();
        solved.upliftTouched = null;
        solved.state.lastDrop = null;
    }

    /** After the landforms. The survey and the rills read the settled terrain, its lakes and its loose layers by node. */
    static void toSurvey(ErosionSolver.Result solved) {
        solved.adaptiveFlow = null;
        solved.routing.keepReceivers();
        solved.state.keepSettledTerrain();
    }
}
