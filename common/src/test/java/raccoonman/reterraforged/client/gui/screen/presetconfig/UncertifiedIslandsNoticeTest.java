package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkipReason;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkippedCandidate;

/**
 * The editor's notices for islands whose full-mode network could not be certified. What a fixed set did with them is read from the
 * result and the settings it was prepared with: a neighbour that Start computed with Quick Hydrology is a FAST member of the result,
 * and a skip that is left has no other mode to fall back to.
 */
class UncertifiedIslandsNoticeTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	private static final long SEED = 42L;

	@Test
	void aMixedFixedSetCountsTheQuickHydrologyMembersAndTheSkipThatIsLeft(@TempDir Path scratch) {
		var skipped = List.of(skip(9, SkipReason.ADAPTIVE_SUPPORT_UNCERTIFIED), skip(8, SkipReason.NO_COASTAL_BASIN));
		var profiles = List.of(ComputationProfile.STANDARD, ComputationProfile.FAST, ComputationProfile.FAST, ComputationProfile.STANDARD);
		check(scratch, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, false, skipped, profiles, 2, 1, List.of(RTFTranslationKeys.GUI_FLUVIAL_NOTICES,
			RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_ISLANDS, RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_KEPT_ISLAND));
	}

	@Test
	void aFixedSetAskedForQuickHydrologyHasNoFallbackMembersToCount(@TempDir Path scratch) {
		var profiles = List.of(ComputationProfile.FAST, ComputationProfile.FAST);
		check(scratch, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, true, List.of(skip(9, SkipReason.ADAPTIVE_SUPPORT_UNCERTIFIED)), profiles, 0, 1,
			List.of(RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_KEPT_ISLAND));
		check(scratch, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, true, List.of(), profiles, 0, 0, List.of());
	}

	@Test
	void anExplorationWorldCountsItsSkipsAsQuickHydrologyAndKeepsNone(@TempDir Path scratch) {
		var skipped = List.of(skip(9, SkipReason.ADAPTIVE_SUPPORT_UNCERTIFIED), skip(8, SkipReason.ADAPTIVE_SUPPORT_UNCERTIFIED));
		var profiles = List.of(ComputationProfile.STANDARD, ComputationProfile.FAST);
		check(scratch, FluvialWorldPolicy.FOLLOWS_EXPLORATION, false, skipped, profiles, 2, 0, List.of(RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_ISLANDS));
	}

	@Test
	void aFixedSetThatNeededNoFallbackHasNothingToSay(@TempDir Path scratch) {
		check(scratch, FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, false, List.of(), List.of(ComputationProfile.STANDARD, ComputationProfile.STANDARD), 0, 0, List.of());
	}

	@Test
	void theNoticeUsesTheSettingsTheResultWasPreparedWithNotTheCurrentOnes(@TempDir Path scratch) {
		Preset preset = preset(FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, false);
		var prepared = prepared(scratch, preset, List.of(skip(9, SkipReason.ADAPTIVE_SUPPORT_UNCERTIFIED)),
			List.of(ComputationProfile.STANDARD, ComputationProfile.FAST));
		RealisticPreparation preparation = new RealisticPreparation(scratch);
		try {
			var result = preparation.new ServiceResult(null, prepared, new FluvialRepository.Opened(null, null, prepared.manifest()), preset.copy(), null);
			preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.FOLLOWS_EXPLORATION;
			preset.fluvialErosion().fastMode = true;
			assertEquals(new FluvialNotices.UncertifiedCounts(1, 1), FluvialNotices.uncertifiedCounts(result));
		} finally {
			preparation.close();
		}
	}

	private static void check(Path scratch, FluvialWorldPolicy policy, boolean requestFast, List<SkippedCandidate> skipped, List<ComputationProfile> profiles,
		int quick, int kept, List<String> notices) {
		Preset preset = preset(policy, requestFast);
		var prepared = prepared(scratch, preset, skipped, profiles);
		assertEquals(new FluvialNotices.UncertifiedCounts(quick, kept), FluvialNotices.uncertifiedCounts(prepared, policy, requestFast));
		RealisticPreparation preparation = new RealisticPreparation(scratch);
		try {
			var result = preparation.new ServiceResult(null, prepared, new FluvialRepository.Opened(null, null, prepared.manifest()), preset.copy(), null);
			assertEquals(new FluvialNotices.UncertifiedCounts(quick, kept), FluvialNotices.uncertifiedCounts(result));
			Component summary = FluvialNotices.summaryNotice(result);
			if (notices.isEmpty()) {
				assertNull(summary);
				return;
			}
			var keys = new ArrayList<String>();
			var counts = new ArrayList<Object>();
			collect(summary, keys, counts);
			assertEquals(notices, keys);
			if (quick > 1) assertEquals(quick, counts.getFirst());
		} finally {
			preparation.close();
		}
	}

	private static Preset preset(FluvialWorldPolicy policy, boolean fast) {
		Preset preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.fluvialErosion().maximumComputedIslands = 4;
		preset.fluvialErosion().worldPolicy = policy;
		preset.fluvialErosion().fastMode = fast;
		return preset;
	}

	private static FluvialPreparationResult prepared(Path scratch, Preset preset, List<SkippedCandidate> skipped, List<ComputationProfile> profiles) {
		var entry = new WorldFluvialManifest.IslandEntryV3(0, "0".repeat(32), ArtifactFingerprint.hashUtf8("islands-raster"),
			ArtifactFingerprint.hashUtf8("islands-vectors"), ArtifactFingerprint.hashUtf8("islands-stored"), 0, 0, 4, 4, 16, 0, 0, 48, 48, true, new long[0]);
		var manifest = WorldFluvialManifest.V3.create(SEED, FluvialInputFingerprint.from(preset), FluvialInputFingerprint.settings(preset.fluvialErosion()),
			new WorldFluvialManifest.IslandEntryV3[] { entry });
		Map<String, CanonicalLandmassFile.Prepared> canonical = new LinkedHashMap<>();
		for (int i = 0; i < profiles.size(); i++) {
			var descriptor = descriptor(i + 1);
			canonical.put(descriptor.id().value(), new CanonicalLandmassFile.Prepared(descriptor, 100, List.of(), profiles.get(i)));
		}
		return new FluvialPreparationResult(scratch, manifest, List.of(), 0L, skipped, canonical);
	}

	private static SkippedCandidate skip(int index, SkipReason reason) {
		return new SkippedCandidate(index * 256, 0, Integer.toHexString(0x100 + index).repeat(11).substring(0, 32), reason, "");
	}

	private static HydrologyDomainDescriptor descriptor(int gridX) {
		var kind = LandmassKind.COARSE;
		long node = HydrologyDomainDescriptor.pack(gridX, 1);
		int x = gridX * kind.spacing(), z = kind.spacing();
		var fingerprint = new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("uncertified notice domain").value());
		var land = new HydrologyBounds(x, z, x, z);
		var sampling = land.expand(192);
		long[] nodes = { node };
		long hash = HydrologyDomainIntegrity.hash(SEED, fingerprint.value(), kind.identityVersion(), x, z, land, sampling, kind.spacing(), 16, 2, nodes, nodes, nodes);
		return new HydrologyDomainDescriptor(HydrologyDomainId.create(SEED, fingerprint, x, z, kind.identityVersion()), SEED, fingerprint,
			kind.identityVersion(), x, z, land, sampling, kind.spacing(), 16, 2, nodes, nodes, nodes, hash);
	}

	private static void collect(Component component, List<String> keys, List<Object> counts) {
		if (component.getContents() instanceof TranslatableContents translatable) {
			keys.add(translatable.getKey());
			for (Object argument : translatable.getArgs()) {
				if (argument instanceof Component nested) collect(nested, keys, counts);
				else counts.add(argument);
			}
		}
		component.getSiblings().forEach(sibling -> collect(sibling, keys, counts));
	}
}
