package raccoonman.reterraforged.world.worldgen.cell;

/** Final fluvial surface/material fact carried by a Tile cell. */
public enum FluvialSurfaceType {
    NONE,
    ACTIVE_CHANNEL,
    ACTIVE_VALLEY,
    OPEN_BRANCH,
    OXBOW_LAKE,
    WETLAND,
    DRY_PALEOCHANNEL,
    TERRACE;

    public boolean hasWater() {
        return this == ACTIVE_CHANNEL || this == OPEN_BRANCH || this == OXBOW_LAKE || this == WETLAND;
    }

    public boolean isTerrace() {
        return this == TERRACE;
    }
}