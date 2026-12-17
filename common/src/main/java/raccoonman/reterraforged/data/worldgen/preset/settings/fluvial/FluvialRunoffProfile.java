package raccoonman.reterraforged.data.worldgen.preset.settings.fluvial;

/** Runoff choices that can be decoded with the hydrology engine unloaded. */
public enum FluvialRunoffProfile {
	LEGACY("legacy"),
	CLIMATE_REDISTRIBUTED_V1("climate-redistributed-v1");

	private final String serializedName;

	FluvialRunoffProfile(String serializedName) {
		this.serializedName = serializedName;
	}

	public String getSerializedName() {
		return this.serializedName;
	}
}
