package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

/** A recognized artifact format contains a version this build does not read. */
public final class UnsupportedArtifactVersionException extends RequiredArtifactException {
	private final String format;
	private final String layer;
	private final int foundVersion;
	private final int supportedVersion;

	public UnsupportedArtifactVersionException(String format, String layer, int foundVersion, int supportedVersion) {
		super(format + " " + layer + ": unsupported version " + foundVersion + " (this build reads " + supportedVersion + ")");
		this.format = format;
		this.layer = layer;
		this.foundVersion = foundVersion;
		this.supportedVersion = supportedVersion;
	}

	public String format() {
		return this.format;
	}

	public String layer() {
		return this.layer;
	}

	public int foundVersion() {
		return this.foundVersion;
	}

	public int supportedVersion() {
		return this.supportedVersion;
	}
}
