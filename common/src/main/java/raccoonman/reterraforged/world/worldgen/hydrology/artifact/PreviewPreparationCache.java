package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.PresetFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest.IslandEntryV3;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.StopReason;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.IslandReport;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/** Optional disk reuse for one canonical editor Start. All writes wait for verified READY publication. */
public final class PreviewPreparationCache implements AutoCloseable {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");

	private final HydrologyArtifactStore store;
	private final HydrologyPreviewCache cache;
	private final long epoch;
	private final FluvialRepository.Identity identity;
	private final IslandDomainFingerprint domain;
	private final ComputationProfile profile;
	private final ArtifactFingerprint scope;
	private final ArtifactKey requestKey;
	private final int budget;
	private final int maximumIslands;
	private final boolean spawnFirst;
	private final int timeBudgetSeconds;
	private final PreviewRequestIndexArtifact memberIndex;
	private final PreviewRequestIndexArtifact fallbackIndex;
	private final PreviewRequestIndexArtifact requestIndex;
	private final PreviewPreparedInputs prepared;
	private final List<HydrologyPreviewCache.Lease> members = new ArrayList<>();
	private final Set<ArtifactKey> reused = new HashSet<>();
	private final Map<ArtifactKey, PendingMember> pendingMembers = new LinkedHashMap<>();
	private final Map<ArtifactKey, EvolutionSummaryArtifact.Summary> summaries = new LinkedHashMap<>();

	public static @Nullable PreviewPreparationCache open(HydrologyArtifactStore store, Preset preset, HolderGetter<Noise> noises,
		long seed, ArtifactFingerprint terrain, ArtifactFingerprint shaping, @Nullable BlockPos center, boolean spawnFirst, int timeBudgetSeconds,
		ComputationProfile profile, boolean authorRills) {
		var cache = HydrologyPreviewCache.forStore(store.directory());
		if (cache == null) return null;
		try {
			return new PreviewPreparationCache(store, cache, preset, noises, seed, terrain, shaping, center, spawnFirst, timeBudgetSeconds, profile, authorRills);
		} catch (IOException failure) {
			LOGGER.debug("Preview identity could not be cached", failure);
			return null;
		}
	}

	private PreviewPreparationCache(HydrologyArtifactStore store, HydrologyPreviewCache cache, Preset preset, HolderGetter<Noise> noises,
		long seed, ArtifactFingerprint terrain, ArtifactFingerprint shaping, @Nullable BlockPos center, boolean spawnFirst, int timeBudgetSeconds,
		ComputationProfile profile, boolean authorRills)
		throws IOException {
		this.store = store;
		this.cache = cache;
		this.epoch = cache.epoch();
		var levels = FluvialRepository.Identity.of(preset, seed);
		this.identity = new FluvialRepository.Identity(seed, terrain, shaping, levels.unitsPerNormalized(), levels.seaLevel());
		this.domain = IslandDomainFingerprint.from(preset);
		this.profile = profile;
		var settings = preset.fluvialErosion();
		this.budget = settings.quality.nodeBudget();
		this.maximumIslands = settings.effectiveMaximumComputedIslands(preset.world().continent.continentType);
		this.spawnFirst = spawnFirst && this.maximumIslands > 1;
		this.timeBudgetSeconds = timeBudgetSeconds;
		var inputs = HydrologyArtifactFingerprints.previewScope(seed, terrain, shaping, this.domain,
			FluvialTransportIdentities.noiseFingerprint(noises), settings.quality.getSerializedName(), this.budget);
		// Both READY indexes include filtered placements. Droplet terrain samples and published keys stay independent of this digest.
		int rillVersion = authorRills && RiverPieces.CREEKS.on() ? RillPlanArtifact.STEPS_VERSION : RillPlanArtifact.PAYLOAD_VERSION;
		this.scope = HydrologyArtifactFingerprints.layer("preview-rill-plan", RillPlanArtifact.SEMANTIC_VERSION,
			profile.bind("preview-start-profile", inputs).value(), Boolean.toString(authorRills),
			Integer.toString(rillVersion), PresetFingerprints.filters(preset.filters()));
		var properties = preset.world().properties;
		String selected = properties.spawnType == SpawnType.USER_SELECTED ? properties.spawnX + "," + properties.spawnZ : "automatic";
		this.memberIndex = new PreviewRequestIndexArtifact(store.directory(), seed, terrain, shaping, false, profile);
		this.fallbackIndex = new PreviewRequestIndexArtifact(store.directory(), seed, terrain, shaping, false, ComputationProfile.FAST);
		this.requestIndex = new PreviewRequestIndexArtifact(store.directory(), seed, terrain, shaping, true, profile);
		this.requestKey = HydrologyArtifactFingerprints.previewIndex("preview-request", this.requestIndex.version(), this.scope, properties.spawnType.getSerializedName(),
			selected, point(center), Integer.toString(this.maximumIslands),
			this.maximumIslands == 1 ? "single-island" : settings.worldPolicy.getSerializedName(),
			Boolean.toString(this.spawnFirst), Integer.toString(timeBudgetSeconds));
		this.prepared = new PreviewPreparedInputs(cache, store, this.epoch);
	}

	public LandmassPreparation.PreparedInputReuse preparedInputs() {
		return this.prepared;
	}

	public @Nullable FluvialPreparationResult restoreRequest(Runnable check) throws FluvialPreparationRefusedException {
		return this.restore(this.requestKey, null, this.requestIndex, check);
	}

	public record Member(ArtifactKey key, LandmassPreparation.Plan plan) {}

	public Member member(LandmassPreparation.Plan plan, @Nullable BlockPos selectedSpawn) {
		if (!this.profile.equals(plan.profile()) && !plan.profile().isFast()) throw new IllegalArgumentException("Preview plan has a different computation profile");
		var descriptor = plan.descriptor();
		var lattice = plan.initialLattice();
		String grid = lattice.originX() + "," + lattice.originZ() + "," + lattice.spacing() + "," + lattice.width()
			+ "," + lattice.height() + "," + lattice.enclosed();
		return new Member(HydrologyArtifactFingerprints.previewIndex("preview-member", this.memberIndex.version(), this.scope, descriptor.id().value(),
			Long.toUnsignedString(descriptor.contentHash()), grid, point(selectedSpawn)), plan);
	}

	private record PendingMember(PreviewRequestIndexArtifact index, FluvialPreparationResult result) {}

	// Bind the FAST receipt to the original STANDARD plan, separately from an explicitly requested FAST solve.
	private ArtifactKey fallbackKey(Member member) {
		return HydrologyArtifactFingerprints.previewIndex("preview-member-fallback", this.fallbackIndex.version(),
			ComputationProfile.FAST.bind("preview-fallback", member.key().fingerprint()));
	}

	public @Nullable FluvialPreparationResult restoreMember(Member member, boolean allowFallback, Runnable check) throws FluvialPreparationRefusedException {
		// A region beyond full mode's limit already has a FAST plan under the STANDARD request.
		if (!this.profile.equals(member.plan().profile())) return this.restore(this.fallbackKey(member), member.plan(), this.fallbackIndex, check);
		var restored = this.restore(member.key(), member.plan(), this.memberIndex, check);
		if (restored != null || !allowFallback) return restored;
		return this.restore(this.fallbackKey(member), member.plan(), this.fallbackIndex, check);
	}

	private @Nullable FluvialPreparationResult restore(ArtifactKey key, @Nullable LandmassPreparation.Plan plan,
		PreviewRequestIndexArtifact index, Runnable check) throws FluvialPreparationRefusedException {
		if (this.cache.epoch() != this.epoch) return null;
		try (var indexLease = this.cache.pin(Set.of(key))) {
			check.run();
			var cached = this.store.read(key, index).orElse(null);
			if (cached == null || !this.matchesRequest(cached, plan)) return null;
			var files = new HashSet<ArtifactKey>();
			if (plan == null) files.add(cached.manifestKey());
			for (var entry : cached.manifest().islands()) {
				files.add(entry.rasterKey());
				files.add(entry.vectorsKey());
				if (entry.rills() != null) files.add(entry.rills());
				files.addAll(cached.canonicalLandmasses().get(entry.domainId()).geometryKeys());
			}
			var lease = this.cache.pin(files);
			boolean keep = false;
			try {
				if (plan == null) this.verifyManifest(cached);
				this.verifyMembers(cached, index == this.fallbackIndex ? ComputationProfile.FAST : this.profile, check);
				check.run();
				if (plan == null) {
					if (!this.store.retainPreviewReady(files, this.epoch)) return null;
				} else {
					if (this.cache.epoch() != this.epoch) return null;
					this.members.add(lease);
					this.reused.addAll(files);
					keep = true;
				}
				return cached;
			} finally {
				if (!keep) lease.close();
			}
		} catch (IOException | FluvialOverlayUnavailableException invalid) {
			if (LandmassStore.isMemoryFailure(invalid)) throw FluvialPreparationRefusedException.previewMemory(invalid);
			LOGGER.debug("Preview READY cache could not be reused", invalid);
			return null;
		}
	}

	private boolean matchesRequest(FluvialPreparationResult result, @Nullable LandmassPreparation.Plan plan) {
		if (plan == null) {
			var dispatch = result.dispatch();
			if (dispatch == null || dispatch.requestedCount() != this.maximumIslands || dispatch.timeBudgetSeconds() != this.timeBudgetSeconds
				|| this.spawnFirst && dispatch.verifiedCount() != 1) return false;
			if (!this.spawnFirst && dispatch.stopReason() == StopReason.DEFERRED_TO_EXPLORATION) return false;
			return dispatch.deferredIslands().stream().allMatch(island -> island.quality().nodeBudget() == this.budget);
		}
		if (result.manifest().islandCount() != 1) return false;
		var descriptor = plan.descriptor();
		var cached = result.canonicalLandmasses().get(descriptor.id().value());
		return cached != null && cached.descriptor().contentHash() == descriptor.contentHash()
			&& cached.nodeBudget() == plan.rule().nodeBudget();
	}

	private void verifyManifest(FluvialPreparationResult cached) throws IOException {
		var manifest = this.store.readRequired(cached.manifestKey(), new WorldFluvialManifestSerializer.V3(
			cached.manifestKey(), this.identity.seed(), this.identity.inputFingerprint(), this.identity.settingsFingerprint()));
		if (manifest.contentHash() != cached.manifest().contentHash() || !Arrays.equals(manifest.islands(), cached.manifest().islands())) {
			throw new IOException("The preview request differs from its READY manifest");
		}
	}

	private void verifyMembers(FluvialPreparationResult cached, ComputationProfile expected, Runnable check) throws IOException, FluvialOverlayUnavailableException {
		var files = new HashSet<ArtifactKey>();
		var entries = cached.manifest().islands();
		for (int i = 0; i < entries.length; i++) {
			check.run();
			var entry = entries[i];
			var canonical = cached.canonicalLandmasses().get(entry.domainId());
			var report = cached.islands().get(i);
			if (!canonical.descriptor().presetFingerprint().equals(this.domain) || canonical.nodeBudget() != this.budget
				|| !canonical.profile().equals(expected)) {
				throw new IOException("The preview member differs from its requested terrain, quality or computation profile");
			}
			var header = FluvialRepository.verifyCachedIsland(this.store, cached.manifest(), entry, this.identity);
			if (entry.rills() != null) RillPlanArtifact.read(this.store, entry.rills(), entry.domainId(), entry.storedFormHash());
			if (!header.profile().equals(canonical.profile()) || !header.inputContentHash().equals(report.inputContentHash())
				|| header.unitsPerNormalized() != report.unitsPerNormalized()
				|| header.seaLevel() != report.seaLevel() || this.size(entry.rasterKey()) != report.rasterBytes()
				|| this.size(entry.vectorsKey()) != report.vectorsBytes()) {
				throw new IOException("The preview report differs from its READY files");
			}
			for (ArtifactKey geometry : canonical.geometryKeys()) {
				check.run();
				if (files.add(geometry)) this.store.verifyRequired(geometry, null);
			}
		}
	}

	private long size(ArtifactKey key) throws IOException {
		return Files.size(this.store.directory().resolve(key.fileName()));
	}

	public Set<ArtifactKey> reusedFiles() {
		return Set.copyOf(this.reused);
	}

	public void remember(Member member, IslandEntryV3 entry, IslandReport report, CanonicalLandmassFile.Prepared canonical,
		HydrologyResult solved) {
		if (this.cache.epoch() != this.epoch) return;
		var manifest = WorldFluvialManifest.V3.create(this.identity.seed(), this.identity.inputFingerprint(), this.identity.settingsFingerprint(),
			new IslandEntryV3[] { ordinal(entry, 0) });
		var result = new FluvialPreparationResult(this.store.directory(), manifest, List.of(report), 0,
			List.of(), Map.of(entry.domainId(), canonical));
		if (canonical.profile().isFast() && !this.profile.isFast()) {
			this.pendingMembers.put(this.fallbackKey(member), new PendingMember(this.fallbackIndex, result));
		} else {
			this.pendingMembers.put(member.key(), new PendingMember(this.memberIndex, result));
		}
		try {
			this.summaries.put(HydrologyArtifactFingerprints.evolutionSummary(entry.rasterKey()), EvolutionSummaryArtifact.capture(solved));
		} catch (IllegalArgumentException invalid) {
			LOGGER.debug("Preview evolution statistics could not be cached", invalid);
		}
	}

	public static IslandEntryV3 ordinal(IslandEntryV3 entry, int ordinal) {
		if (entry.selectionOrdinal() == ordinal) return entry;
		return new IslandEntryV3(ordinal, entry.domainId(), entry.rasterFingerprint(), entry.vectorsFingerprint(), entry.storedFormHash(),
			entry.originX(), entry.originZ(), entry.width(), entry.height(), entry.spacing(), entry.ownedMinX(), entry.ownedMinZ(),
			entry.ownedMaxX(), entry.ownedMaxZ(), entry.enclosed(), entry.riverContinents(), entry.rills());
	}

	/** Independent of whole-request cache reuse, including when Start authors rills. */
	public void publishFlow(ArtifactKey raster, PreviewFlowArea area) {
		this.write(PreviewFlowArea.key(raster), area, PreviewFlowArea.codec());
	}

	public void publishReady(FluvialPreparationResult ready) {
		if (this.cache.epoch() != this.epoch) return;
		// The request index encodes a single profile. A mixed set publishes individual receipts.
		if (this.timeBudgetSeconds == 0 && ready.canonicalLandmasses().values().stream().allMatch(m -> m.profile().equals(this.profile))) {
			this.write(this.requestKey, ready, this.requestIndex);
		}
		this.pendingMembers.forEach((key, member) -> this.write(key, member.result(), member.index()));
		for (var summary : this.summaries.entrySet()) this.write(summary.getKey(), summary.getValue(), EvolutionSummaryArtifact.INSTANCE);
		try {
			this.prepared.publishReady(ready.canonicalLandmasses().keySet());
		} catch (IOException failure) {
			LOGGER.debug("Prepared preview inputs could not be published", failure);
		}
	}

	private <T> void write(ArtifactKey key, T value, ArtifactSerializer<T> serializer) {
		if (this.cache.epoch() != this.epoch) return;
		try {
			this.store.writeOptionalPreview(key, value, serializer, this.epoch);
		} catch (IOException | IllegalArgumentException failure) {
			LOGGER.debug("Optional preview data could not be published", failure);
		}
	}

	private static String point(@Nullable BlockPos position) {
		return position == null ? "automatic" : position.getX() + "," + position.getZ();
	}

	@Override
	public void close() {
		try {
			this.prepared.close();
		} catch (IOException failure) {
			LOGGER.debug("Prepared preview staging could not be discarded", failure);
		} finally {
			this.members.forEach(HydrologyPreviewCache.Lease::close);
		}
	}
}
