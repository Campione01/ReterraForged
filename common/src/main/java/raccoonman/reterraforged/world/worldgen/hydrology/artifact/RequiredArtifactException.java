package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;

public class RequiredArtifactException extends IOException {
	public RequiredArtifactException(String message) {
		super(message);
	}

	public RequiredArtifactException(String message, Throwable cause) {
		super(message, cause);
	}
}
