package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The directions of a flow whose receivers a test has set by hand. */
final class FlowLinks {
    private FlowLinks() {}

    static void directions(FlowRouting flow, Lattice lattice) {
        for (int i = 0; i < lattice.size; i++) {
            int direction = -1;
            if (flow.receiver[i] >= 0) {
                for (int k = 0; k < 8; k++) if (flow.receiver[i] == i + lattice.offset[k]) direction = k;
                if (direction < 0) throw new IllegalArgumentException("node " + i + " drains to no neighbour");
            }
            flow.direction[i] = (byte) direction;
        }
    }
}
