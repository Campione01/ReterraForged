package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;

final class ArtifactRejectedException extends IOException {
	ArtifactRejectedException(String message) {
		super(message);
	}

	ArtifactRejectedException(String message, Throwable cause) {
		super(message, cause);
	}
}