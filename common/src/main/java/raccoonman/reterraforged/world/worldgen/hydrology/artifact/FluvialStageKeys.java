package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.util.ArrayList;
import java.util.List;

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
