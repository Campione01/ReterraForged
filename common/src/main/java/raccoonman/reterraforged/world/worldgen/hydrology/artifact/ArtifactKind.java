package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

public enum ArtifactKind {
	DOMAIN(1, "domain"),
	FLOW_CORE(2, "flow"),
	HYDROLOGY(3, "hydro"),
	MANIFEST(4, "manifest"),
	FLUVIAL(5, "fluvial"),
	EVOLUTION(6, "evolution"),
	RASTER(7, "raster"),
	VECTORS(8, "vectors"),
	PREPARED_INPUT(9, "prepared-input"),
	REQUEST_INDEX(10, "request"),
	RILLS(11, "rills");

	private final int id;
	private final String extension;

	ArtifactKind(int id, String extension) {
		this.id = id;
		this.extension = extension;
	}

	public int id() {
		return this.id;
	}

	public String extension() {
		return this.extension;
	}

	public static ArtifactKind fromId(int id) {
		for (ArtifactKind kind : values()) {
			if (kind.id == id) return kind;
		}
		throw new IllegalArgumentException("Unknown hydrology artifact kind: " + id);
	}
}
