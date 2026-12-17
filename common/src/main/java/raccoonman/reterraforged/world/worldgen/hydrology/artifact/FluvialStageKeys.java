package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings.Tuple;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Key;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Layer;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.Budget;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.Named;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.QualityRule;

/**
 * K3 dependency keys for the resolved REALISTIC preparation inputs. Callers supply the verified
 * input digests for each stage. Artifact readback and admission are owned by the corresponding readers.
 */
public final class FluvialStageKeys {
	private static final int VERSION = 1;

	private FluvialStageKeys() {
	}

	/** Ownership covers the exact owned geometry, coast, outlets and guard. Terrain identifies the versioned domain sampler and its inputs. */
	public static ArtifactFingerprint domain(long worldSeed, ResourceLocation dimension, ArtifactFingerprint ownership,
			ArtifactFingerprint terrain, int domainVersion) {
		return HydrologyArtifactFingerprints.layer("k3-domain", VERSION, Long.toString(worldSeed), dimension.toString(),
			ownership.value(), terrain.value(), Integer.toString(domainVersion));
	}

	/** The sampling key covers the raw, pre-scale inputs and the effective precision and coverage rule. */
	public static ArtifactFingerprint preparedInput(ArtifactFingerprint domain, ArtifactFingerprint terrain,
			ArtifactFingerprint registry, QualityRule quality, int nodeBudget, int samplingVersion) {
		String qualityRule = switch (quality) {
			case Named named -> named.quality().getSerializedName();
			case Budget budget -> "budget";
		};
		return HydrologyArtifactFingerprints.layer("k3-prepared-input", VERSION, domain.value(), terrain.value(),
			registry.value(), qualityRule, Integer.toString(nodeBudget), Integer.toString(samplingVersion));
	}

	/** Sampled inputs identify the actual lattice and arrays. Bootstrap inputs identify the effective epoch-0 conditioning and routing inputs. */
	public static ArtifactFingerprint baseFlow(ArtifactFingerprint preparedInput, ArtifactFingerprint sampledInputs,
			ArtifactFingerprint bootstrapInputs, int bootstrapVersion, Tuple settings) {
		return withSettings("k3-base-flow", Layer.BASE_FLOW, settings, preparedInput.value(), sampledInputs.value(),
			bootstrapInputs.value(), Integer.toString(bootstrapVersion), Integer.toString(settings.evolutionSeed()),
			Double.toString(settings.lakeAmount()));
	}

	static ArtifactKey previewBaseFlow(ArtifactKey prepared, ArtifactFingerprint sampled, String ownership, Tuple settings) {
		var bootstrap = HydrologyArtifactFingerprints.layer("preview-native-bootstrap", VERSION, ownership,
			settings.runoffProfile().getSerializedName(), Integer.toString(prepared.semanticVersion()),
			Integer.toString(StoredFormFiles.PROD_ALGORITHM_VERSION));
		return new ArtifactKey(ArtifactKind.FLOW_CORE, VERSION,
			baseFlow(prepared.fingerprint(), sampled, bootstrap, VERSION, settings));
	}

	/** Active forcing covers the schedule, driver values and event and selector inputs used during committed epochs. */
	public static ArtifactFingerprint evolution(ArtifactFingerprint baseFlow, ArtifactFingerprint initialFlow,
			ArtifactFingerprint activeForcing, int driverVersion, int evolutionVersion, Tuple settings) {
		return withSettings("k3-evolution", Layer.EVOLUTION, settings, baseFlow.value(), initialFlow.value(),
			activeForcing.value(), Integer.toString(driverVersion), Integer.toString(evolutionVersion),
			Double.toString(settings.erosionStrength()), Double.toString(settings.valleyWidth()));
	}

	/** The compiler profile is versioned and the post-filter base is the overlay-free column source used by the compiler. */
	public static ArtifactFingerprint fluvial(ArtifactFingerprint evolution, ArtifactFingerprint evolvedFacts,
			ArtifactFingerprint compilerProfile, ArtifactFingerprint postFilterBase, int quantizerVersion) {
		return HydrologyArtifactFingerprints.layer("k3-fluvial", VERSION, evolution.value(), evolvedFacts.value(),
			compilerProfile.value(), postFilterBase.value(), Integer.toString(quantizerVersion));
	}

	/** Binds the standard filter path used by certified native owner columns. */
	public static ArtifactFingerprint filteredOwnerBase(ArtifactFingerprint terrain, ArtifactFingerprint owner,
			int tileSide, int borderChunks) {
		return HydrologyArtifactFingerprints.layer("k3-filtered-owner-columns", VERSION, terrain.value(), owner.value(),
			Integer.toString(tileSide), Integer.toString(borderChunks));
	}

	/** The verified native owner product also carries the exact predecessor identities it was built from. */
	public static Map<String, String> completedOwner(long seed, String owner, ArtifactFingerprint terrain,
			ArtifactFingerprint ownership, ArtifactFingerprint sampled, ArtifactFingerprint bootstrap,
			ArtifactFingerprint forcing, ArtifactFingerprint filtered, ArtifactFingerprint finalFacts,
			QualityRule quality, int nodeBudget, Tuple settings, int producer, int schema) {
		var domain = HydrologyArtifactFingerprints.layer("k3-canonical-owner-snapshot", VERSION,
			Long.toString(seed), owner, terrain.value(), ownership.value());
		var prepared = preparedInput(domain, terrain, terrain, quality, nodeBudget, 1);
		var base = baseFlow(prepared, sampled, bootstrap, 1, settings);
		var evolution = evolution(base, bootstrap, forcing, 1, producer, settings);
		var compiler = HydrologyArtifactFingerprints.layer("k3-exact-block-compiler", VERSION,
			Integer.toString(producer), Integer.toString(schema));
		var complete = fluvial(evolution, finalFacts, compiler, filtered, 1);
		return Map.of("owner", domain.value(), "prepared", prepared.value(), "baseFlow", base.value(),
			"evolution", evolution.value(), "fluvial", complete.value());
	}

	/** Policy is the decoded M1 token. The verified members retain their canonical manifest order. */
	public static ArtifactFingerprint manifest(AdmissionContext context, String worldPolicy, List<ReadyEntry> readyEntries) {
		List<String> components = new ArrayList<>(List.of(Long.toString(context.worldSeed()), context.dimension().toString(),
			context.mode().getSerializedName(), context.normalizedWorldInputs().value(), worldPolicy, Integer.toString(readyEntries.size())));
		for (ReadyEntry entry : readyEntries) {
			components.add(entry.key().value());
		}
		return HydrologyArtifactFingerprints.layer("k3-manifest", VERSION, components.toArray(String[]::new));
	}

	private static ArtifactFingerprint withSettings(String name, Layer firstLayer, Tuple settings, String... components) {
		List<String> fields = new ArrayList<>(List.of(components));
		fields.add(Integer.toString(EffectiveFluvialSettings.MAPPING_VERSION));
		for (Key key : Key.values()) {
			if (key.firstLayer() == firstLayer && settings.activeRound6Fields().contains(key)) {
				fields.add(FluvialSettingCatalog.descriptor(key).path());
				fields.add(Integer.toString(settings.round6().value(key)));
			}
		}
		return HydrologyArtifactFingerprints.layer(name, VERSION, fields.toArray(String[]::new));
	}

	/** World inputs contain normalized admission claims, including terrain, registry, generator dimensions and producer versions. */
	public record AdmissionContext(long worldSeed, ResourceLocation dimension, HydrologyMode mode,
			ArtifactFingerprint normalizedWorldInputs) {
	}

	/** Coverage identifies the canonical member and its observed footprint. The Fluvial key carries that member's quality and node budget. */
	public record ReadyEntry(ArtifactFingerprint fluvial, ArtifactFingerprint coverage, ArtifactFingerprint artifacts,
			ArtifactFingerprint geometry) {
		private ArtifactFingerprint key() {
			return HydrologyArtifactFingerprints.layer("k3-ready-entry", VERSION, this.fluvial.value(), this.coverage.value(),
				this.artifacts.value(), this.geometry.value());
		}
	}
}
