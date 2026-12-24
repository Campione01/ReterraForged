package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.util.Set;

import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;

/** The imported base is included in every selection. */
public record ExportSelection(boolean allReady, Set<String> canonicalIds) {
	public ExportSelection {
		if (canonicalIds == null || (allReady && !canonicalIds.isEmpty()) || canonicalIds.size() > WorldFluvialManifestV4.MAXIMUM_ISLANDS
			|| canonicalIds.stream().anyMatch(id -> !LandmassEntry.isDomainId(id))) {
			throw new IllegalArgumentException("Invalid selection of explored fluvial islands");
		}
		canonicalIds = Set.copyOf(canonicalIds);
	}

	public static ExportSelection all() {
		return new ExportSelection(true, Set.of());
	}

	public static ExportSelection explored(Set<String> canonicalIds) {
		return new ExportSelection(false, canonicalIds);
	}
}
