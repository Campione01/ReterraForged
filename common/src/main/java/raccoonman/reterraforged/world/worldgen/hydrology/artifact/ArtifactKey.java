package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

public record ArtifactKey(ArtifactKind kind, int semanticVersion, ArtifactFingerprint fingerprint) {
	public ArtifactKey {
		if (kind == null || fingerprint == null) throw new IllegalArgumentException("Artifact key fields cannot be null");
		if (semanticVersion <= 0) throw new IllegalArgumentException("Artifact semantic version must be positive");
	}

	public String fileName() {
		return this.fingerprint.value() + suffix(this.kind);
	}

	public static String suffix(ArtifactKind kind) {
		return "." + kind.extension() + ".rtfh";
	}

	public static boolean isFileName(String name) {
		int prefixLength = ArtifactFingerprint.BYTE_LENGTH * 2;
		if (name.length() <= prefixLength || name.charAt(prefixLength) != '.') return false;
		for (int index = 0; index < prefixLength; index++) {
			char character = name.charAt(index);
			if ((character < '0' || character > '9') && (character < 'a' || character > 'f')) return false;
		}
		String suffix = name.substring(prefixLength);
		for (ArtifactKind kind : ArtifactKind.values()) {
			if (suffix.equals(suffix(kind))) return true;
		}
		return false;
	}
}
