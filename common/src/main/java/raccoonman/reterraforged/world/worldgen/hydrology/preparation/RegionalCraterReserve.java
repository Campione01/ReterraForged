package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.function.IntConsumer;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.RegionalPipes;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CraterReserve;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;

/** Adapt the terrain only during preparation. A large field already resolves overlapping regional pipes. */
public record RegionalCraterReserve(RegionalPipes pipes) implements CraterReserve {
    @Nullable
    public static CraterReserve of(Heightmap terrain) {
        if (terrain.regionalPipes() == null) return null;
        return terrain.volcanoes() != null ? terrain.volcanoes()::reserved : new RegionalCraterReserve(terrain.regionalPipes());
    }

    @Nullable
    static CraterReserve nearby(Heightmap terrain, double x, double z, int columns, int rows, double spacing, int padding) {
        if (terrain.volcanoes() == null && terrain.regionalPipes() != null
                && !terrain.regionalPipes().nearby(x, z, columns, rows, spacing, padding)) return null;
        return of(terrain);
    }

    @Override
    public boolean reserved(int x, int z, int padding) {
        return pipes.reserved(x, z, padding);
    }

    // A large island can have just one regional cone. Skip empty rectangles even on coarse levels.
    @Override
    public void freeze(HydrologyInput input, byte[] kind, IntConsumer wall) {
        int reach = CraterReserve.support(input.spacing);
        final int side = 64;
        for (int row = 0; row < input.height; row += side) {
            int rows = Math.min(side, input.height - row);
            for (int col = 0; col < input.width; col += side) {
                input.control.check();
                int cols = Math.min(side, input.width - col);
                if (!pipes.nearby(input.originX + col * input.spacing, input.originZ + row * input.spacing,
                        cols, rows, input.spacing, reach)) continue;
                for (int j = row; j < row + rows; j++) {
                    int z = (int) Math.round(input.originZ + j * input.spacing);
                    for (int i = col; i < col + cols; i++) {
                        int k = j * input.width + i;
                        if (kind[k] == HydrologyInput.OCEAN || kind[k] == HydrologyInput.OUTSIDE) continue;
                        int x = (int) Math.round(input.originX + i * input.spacing);
                        if (pipes.reserved(x, z, reach)) wall.accept(k);
                    }
                }
            }
        }
    }
}
