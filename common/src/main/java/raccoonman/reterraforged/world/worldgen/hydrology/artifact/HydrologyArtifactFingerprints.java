package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;

public final class HydrologyArtifactFingerprints {
	public static final int DOMAIN_VERSION = 1;
	public static final int FLOW_VERSION = 1;
	public static final int NETWORK_VERSION = 1;
	public static final int GEOMETRY_VERSION = 1;
	public static final int EVOLUTION_VERSION = 1;
	public static final int FLUVIAL_VERSION = 1;
	public static final int MANIFEST_VERSION = 1;

	private HydrologyArtifactFingerprints() {
	}

	public static ArtifactFingerprint domain(long seed, IslandDomainFingerprint preset, int algorithmVersion, String domainId) {
		return layer(
			"domain", DOMAIN_VERSION,
			Long.toString(seed), preset.value(), Integer.toString(algorithmVersion), domainId
		);
	}

	public static ArtifactFingerprint domain(HydrologyDomainDescriptor descriptor) {
		return domain(descriptor.seed(), descriptor.presetFingerprint(), descriptor.algorithmVersion(), descriptor.id().value());
	}

	public static ArtifactFingerprint unresolvedDomain(long seed, IslandDomainFingerprint preset, int algorithmVersion, int anchorX, int anchorZ) {
		return layer(
			"domain-request", DOMAIN_VERSION,
			Long.toString(seed), preset.value(), Integer.toString(algorithmVersion),
			Integer.toString(anchorX), Integer.toString(anchorZ)
		);
	}

	public static ArtifactFingerprint flow(ArtifactFingerprint domain, IslandDomainFingerprint terrain, int algorithmVersion, int coarseSpacing, int refinedSpacing) {
		return layer(
			"flow", FLOW_VERSION,
			domain.value(), terrain.value(), Integer.toString(algorithmVersion),
			Integer.toString(coarseSpacing), Integer.toString(refinedSpacing)
		);
	}

	public static ArtifactFingerprint geometry(ArtifactFingerprint network, int algorithmVersion, String profileSettingsFingerprint) {
		return layer("geometry", GEOMETRY_VERSION, network.value(), Integer.toString(algorithmVersion), profileSettingsFingerprint);
	}

	public static ArtifactFingerprint evolution(ArtifactFingerprint flow, String settingsFingerprint, int algorithmVersion, long topologyHash) {
		return layer("evolution", EVOLUTION_VERSION, flow.value(), settingsFingerprint, Integer.toString(algorithmVersion), Long.toUnsignedString(topologyHash));
	}

	public static ArtifactFingerprint fluvial(ArtifactFingerprint evolution, int algorithmVersion, long contentHash) {
		return layer("fluvial", FLUVIAL_VERSION, evolution.value(), Integer.toString(algorithmVersion), Long.toUnsignedString(contentHash));
	}

	public static ArtifactFingerprint manifest(long seed, String presetFingerprint, String settingsFingerprint, ArtifactFingerprint... landscapes) {
		String[] components = new String[3 + landscapes.length];
		components[0] = Long.toString(seed);
		components[1] = presetFingerprint;
		components[2] = settingsFingerprint;
		for (int index = 0; index < landscapes.length; index++) components[index + 3] = landscapes[index].value();
		return layer("manifest", MANIFEST_VERSION, components);
	}

	public static ArtifactFingerprint raster(long seed, ArtifactFingerprint input, ArtifactFingerprint settings, String domainId,
		int algorithmVersion, int storedFormVersion, double originX, double originZ, double spacing, int width, int height,
		ArtifactFingerprint storedFormHash) {
		return layer("raster", RasterContainer.SEMANTIC_VERSION, Long.toString(seed), input.value(), settings.value(), domainId,
			Integer.toString(algorithmVersion), Integer.toString(storedFormVersion), Double.toString(originX), Double.toString(originZ),
			Double.toString(spacing), Integer.toString(width), Integer.toString(height), storedFormHash.value());
	}

	public static ArtifactFingerprint vectors(ArtifactFingerprint raster, ArtifactFingerprint storedFormHash) {
		return layer("vectors", VectorsArtifactSerializer.SEMANTIC_VERSION, raster.value(), storedFormHash.value());
	}

	public static ArtifactFingerprint bindComputationProfile(String stage, ArtifactFingerprint original, int profileId, int revision) {
		return layer(stage, 1, original.value(), Integer.toString(profileId), Integer.toString(revision));
	}

	static ArtifactFingerprint previewScope(long seed, ArtifactFingerprint terrain, ArtifactFingerprint shaping,
		IslandDomainFingerprint domain, ArtifactFingerprint noises, String quality, int budget) {
		return layer("preview-start", PreviewRequestIndexArtifact.SEMANTIC_VERSION, Long.toString(seed), terrain.value(),
			shaping.value(), domain.value(), noises.value(), quality, Integer.toString(budget),
			Integer.toString(StoredFormFiles.PROD_ALGORITHM_VERSION), Integer.toString(StoredFormFiles.STORED_FORM_VERSION),
			Integer.toString(RasterContainer.SEMANTIC_VERSION), Integer.toString(VectorsArtifactSerializer.SEMANTIC_VERSION),
			Integer.toString(WorldFluvialManifest.V3.SEMANTIC_VERSION));
	}

	static ArtifactKey previewIndex(String kind, int version, ArtifactFingerprint scope, String... selection) {
		var fields = new ArrayList<String>(selection.length + 1);
		fields.add(scope.value());
		fields.addAll(List.of(selection));
		return new ArtifactKey(ArtifactKind.REQUEST_INDEX, version, layer(kind, version, fields.toArray(String[]::new)));
	}

	public static ArtifactKey evolutionSummary(ArtifactKey raster) {
		if (raster.kind() != ArtifactKind.RASTER) throw new IllegalArgumentException("Expected the verified fluvial raster key");
		return new ArtifactKey(ArtifactKind.EVOLUTION, EvolutionSummaryArtifact.SEMANTIC_VERSION,
			layer("preview-evolution-summary", EvolutionSummaryArtifact.SEMANTIC_VERSION, raster.fingerprint().value()));
	}

	public static ArtifactFingerprint manifestV3(long seed, ArtifactFingerprint input, ArtifactFingerprint settings,
		WorldFluvialManifest.IslandEntryV3... islands) {
		List<String> components = new ArrayList<>();
		components.add(Long.toString(seed));
		components.add(input.value());
		components.add(settings.value());
		components.add(Integer.toString(islands.length));
		for (WorldFluvialManifest.IslandEntryV3 island : islands) {
			components.add(island.rasterFingerprint().value());
			components.add(island.vectorsFingerprint().value());
			components.add(Integer.toString(island.ownedMinX()));
			components.add(Integer.toString(island.ownedMinZ()));
			components.add(Integer.toString(island.ownedMaxX()));
			components.add(Integer.toString(island.ownedMaxZ()));
			long[] continents = island.riverContinents();
			components.add(Integer.toString(continents.length));
			for (long continent : continents) {
				components.add(Long.toString(continent));
			}
			if (island.rills() != null) components.add("rills/" + island.rills().fingerprint().value());
		}
		return layer("manifest", WorldFluvialManifest.V3.SEMANTIC_VERSION, components.toArray(String[]::new));
	}

	static ArtifactFingerprint layer(String name, int version, String... components) {
		StringBuilder canonical = new StringBuilder("reterraforged-hydrology\u0000")
			.append(name).append('\u0000').append(version);
		for (String component : components) {
			if (component == null) throw new IllegalArgumentException("Artifact fingerprint component cannot be null");
			canonical.append('\u0000').append(component.length()).append(':').append(component);
		}
		return ArtifactFingerprint.hash(canonical.toString().getBytes(StandardCharsets.UTF_8));
	}
}
