package raccoonman.reterraforged.world.worldgen.util;

/** Computes the safe vertical cell count for terrain-aware noise filling. */
public final class NoiseFillHeightLimit {
    private NoiseFillHeightLimit() {
    }

    /**
     * Keeps all cells through the greater of terrain and sea level, plus a 16-block headroom for surface rules.
     * Minecraft's {@code minCellY} is a cell coordinate; the returned count never exceeds the requested count.
     */
    public static int cellCount(int minCellY, int requestedCells, int cellHeight, int terrainMaxY, int seaLevel) {
        if (requestedCells <= 0 || cellHeight <= 0) {
            return requestedCells;
        }
        int minBlockY = minCellY * cellHeight;
        int targetMaxY = Math.max(terrainMaxY, seaLevel) + 16;
        int neededCells = Math.floorDiv(targetMaxY - minBlockY + cellHeight - 1, cellHeight);
        return Math.min(requestedCells, Math.max(1, neededCells));
    }
}
