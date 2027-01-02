package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.function.IntConsumer;

/** Native ground that lava and its enclosing rock keep. Ownership of that land stays with the island. */
@FunctionalInterface
public interface CraterReserve {
    /** Whether the support about a block reaches a live vent. Any preparation lane may ask. */
    boolean reserved(int x, int z, int padding);

    static int support(double spacing) {
        return (int) Math.ceil(Math.sqrt(2.0) * HydrologySolver.FROZEN_BAND * spacing);
    }

    /** Mark the full cubic footprint, including pits between nodes. Recompute it on each lattice of a schedule. */
    default void freeze(HydrologyInput input, byte[] kind, IntConsumer wall) {
        int reach = support(input.spacing);
        for (int row = 0; row < input.height; row++) {
            input.control.check();
            int z = (int) Math.round(input.originZ + row * input.spacing);
            for (int col = 0, i = row * input.width; col < input.width; col++, i++) {
                if (kind[i] == HydrologyInput.OCEAN || kind[i] == HydrologyInput.OUTSIDE) continue;
                int x = (int) Math.round(input.originX + col * input.spacing);
                if (reserved(x, z, reach)) wall.accept(i);
            }
        }
    }
}
