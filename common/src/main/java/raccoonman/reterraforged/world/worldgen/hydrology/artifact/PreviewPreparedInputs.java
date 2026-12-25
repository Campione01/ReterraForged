package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.PresetFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation;

/** One preview run's optional prepared-input cache. Publish its staged outputs only after READY. */
public final class PreviewPreparedInputs implements LandmassPreparation.PreparedInputReuse, AutoCloseable {
	private final HydrologyPreviewCache cache;
	private final HydrologyArtifactStore live;
	private final long epoch;
	private final Map<String, Sampled> stagedInputs = new HashMap<>();
	private @Nullable HydrologyArtifactStore staging;

	public PreviewPreparedInputs(HydrologyPreviewCache cache) throws IOException {
		this(cache, cache.artifacts(), cache.epoch());
	}

	PreviewPreparedInputs(HydrologyPreviewCache cache, HydrologyArtifactStore live, long epoch) {
		this.cache = cache;
		this.live = live;
		this.epoch = epoch;
	}

	public static ArtifactKey key(LandmassPreparation.PreparedInputRequest request) throws IOException {
		var descriptor = request.descriptor();
		var noise = FluvialTransportIdentities.noiseFingerprint(request.noiseRegistry());
		String quality = request.quality() instanceof LandmassPreparation.Named named ? named.quality().getSerializedName() : "budget";
		String identity = "prepared-input-v2\n" + PresetFingerprints.FILTER_ALGORITHM_VERSION + '\n' + descriptor.seed() + '\n' + descriptor.id().value() + '\n'
			+ descriptor.contentHash() + '\n' + request.terrainFingerprint().value() + '\n' + noise.value() + '\n'
			+ quality + '\n' + request.nodeBudget();
		return new ArtifactKey(ArtifactKind.PREPARED_INPUT, PreparedInputsArtifact.SEMANTIC_VERSION, ArtifactFingerprint.hashUtf8(identity));
	}

	@Override
	public @Nullable LandmassPreparation.PreparedInput restore(LandmassPreparation.PreparedInputRequest request,
		LandmassPreparation.PreparedInputAdmission admission) throws IOException {
		ArtifactKey key = key(request);
		try (var entryLease = this.cache.pin(Set.of(key))) {
			var stored = this.live.read(key, new PreparedInputsArtifact(request.nodeBudget(), admission));
			if (stored.isEmpty()) return null;
			var data = stored.get();
			try (var geometryLease = this.cache.pin(Set.copyOf(data.geometryKeys()))) {
				var geometry = new ArrayList<GeodesicOwnership>();
				long retained = 0L;
				for (var ref : data.geometryKeys()) {
					var codec = new GeodesicOwnershipCodec(ref, request.descriptor().seed(), request.descriptor().presetFingerprint());
					var prefix = new ByteArrayOutputStream(512) {
						@Override public synchronized void write(byte[] bytes, int offset, int length) {
							super.write(bytes, offset, Math.min(length, 512 - this.size()));
						}
					};
					var envelope = this.live.verifyRequired(ref, prefix);
					long workspace = codec.requiredReadHeapBytes(envelope, prefix.toByteArray());
					if (workspace > Long.MAX_VALUE - retained) throw new IOException("Prepared-input geometry workspace is too large");
					retained += workspace;
					admission.admit(data.lattice(), retained);
					geometry.add(this.live.readRequired(ref, codec));
				}
				if (this.cache.epoch() != this.epoch) return null;
				return data.toPreparedInput(geometry);
			}
		}
	}

	@Override
	public void sampled(LandmassPreparation.PreparedInputRequest request, LandmassPreparation.PreparedInput input) throws IOException {
		if (this.cache.epoch() != this.epoch) return;
		if (this.staging == null) this.staging = this.live.createStaging();
		var codec = new PreparedInputsArtifact(request.nodeBudget(), (lattice, workspace) -> {
			long readback = 14L * lattice.nodes() + workspace + (8L << 20);
			if (AdmissionCollector.freeHeap() < readback) throw new IOException("Insufficient heap for optional prepared-input readback");
		});
		var data = PreparedInputsArtifact.Data.capture(input);
		ArtifactKey key = key(request);
		this.staging.write(key, data, codec, CompressionCodec.DEFLATE);
		this.stagedInputs.put(request.descriptor().id().value(), new Sampled(key, data.geometryKeys()));
	}

	/** Move only optional artifacts produced by the current Clear generation. */
	public void publishReady(Set<String> readyDomains) throws IOException {
		if (this.staging == null) return;
		try {
			this.cache.publishIfCurrent(this.epoch, () -> {
				for (var value : this.stagedInputs.entrySet()) {
					var sample = value.getValue();
					if (readyDomains.contains(value.getKey())) {
						for (var geometry : sample.geometry()) this.live.verifyRequired(geometry, null);
					} else if (!this.staging.remove(sample.key())) {
						throw new IOException("Could not discard an uncommitted prepared input");
					}
				}
				this.live.publishFrom(this.staging);
				this.cache.enforceQuota(HydrologyPreviewCache.QUOTA_BYTES);
			});
		} finally {
			this.close();
		}
	}

	@Override
	public void close() throws IOException {
		if (this.staging == null) return;
		var stage = this.staging;
		this.staging = null;
		this.stagedInputs.clear();
		stage.discardStaging();
	}

	private record Sampled(ArtifactKey key, List<ArtifactKey> geometry) {}
}
