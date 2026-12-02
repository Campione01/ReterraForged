package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;

public sealed interface ExportResult permits ExportResult.Published, ExportResult.Refused {
	record Published(Path output, int readyIslands, long zipBytes, ArtifactFingerprint manifestDigest) implements ExportResult {
		public Published {
			Objects.requireNonNull(output);
			Objects.requireNonNull(manifestDigest);
			if (readyIslands < 1 || zipBytes < 1) throw new IllegalArgumentException("A published hydrology export must be complete");
		}
	}

	record Refused(ExportFailure reason, String detail, Optional<LimitExceeded> limit) implements ExportResult {
		public Refused {
			Objects.requireNonNull(reason);
			Objects.requireNonNull(detail);
			Objects.requireNonNull(limit);
			if ((reason == ExportFailure.LIMIT_EXCEEDED) != limit.isPresent()) {
				throw new IllegalArgumentException("A limit refusal requires its measured size and bound");
			}
		}
	}

	/** The measured count when the export reached its refusal. */
	record LimitExceeded(Limit kind, long actual, long maximum) {
		public LimitExceeded {
			Objects.requireNonNull(kind);
			if (maximum < 0 || actual <= maximum) throw new IllegalArgumentException("The export limit was not exceeded");
		}
	}

	enum Limit {
		ISLANDS,
		ZIP_BYTES,
		BUNDLE_BYTES,
		DECODED_BYTES,
		GEOMETRY_REFERENCES
	}
}
