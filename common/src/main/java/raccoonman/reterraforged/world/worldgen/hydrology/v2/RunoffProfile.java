package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Water contribution to the fluvial routing graph. */
public enum RunoffProfile {
    LEGACY("legacy"),
    CLIMATE_REDISTRIBUTED_V1("climate-redistributed-v1");

    private final String serializedName;

    RunoffProfile(String serializedName) {
        this.serializedName = serializedName;
    }

    public String getSerializedName() {
        return serializedName;
    }
}
