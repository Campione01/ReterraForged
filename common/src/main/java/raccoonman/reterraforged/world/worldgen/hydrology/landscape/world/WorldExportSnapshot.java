package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;

/** One committed view, with the imported islands first and the selected explored islands in canonical ID order. */
public record WorldExportSnapshot(FluvialTransportIdentity identity, int baseCount, List<WorldFluvialManifestV4.Island> islands,
	Map<String, CanonicalLandmassFile.Prepared> prepared, HydrologyArtifactStore artifacts) {
	public WorldExportSnapshot {
		Objects.requireNonNull(identity);
		islands = List.copyOf(islands);
		prepared = Map.copyOf(prepared);
		Objects.requireNonNull(artifacts);
	}
}
