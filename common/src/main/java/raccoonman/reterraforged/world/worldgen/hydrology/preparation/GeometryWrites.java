package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore.EarlyWrite;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;

/**
 * The geodesic geometry files of one island. Workers may encode them beside the vectors stream. The readback, which needs the
 * geometry workspace, the verdict and the final name keep their turn behind the vectors.
 */
final class GeometryWrites implements StoredFormFiles.BesideVectors, AutoCloseable {
	/**
	 * Each encoding holds two 64 KiB stream buffers. This many fit into the 1 MiB that the envelope grant of the vectors keeps
	 * for the plain bytes of a full verification and that a typed write and its readback do not use.
	 */
	private static final int MAXIMUM_EARLY = 4;

	private final HydrologyArtifactStore staging;
	private final long seed;
	private final IslandDomainFingerprint preset;
	private final List<GeodesicOwnership> geometry;
	private final HydrologyParallelism workers;
	private final Runnable rasterWritten;
	private final List<EarlyWrite<GeodesicOwnership>> early = new ArrayList<>();

	/** {@code rasterWritten} runs on the writing thread when the raster of the form is in place. */
	GeometryWrites(HydrologyArtifactStore staging, long seed, IslandDomainFingerprint preset, List<GeodesicOwnership> geometry,
		HydrologyParallelism workers, Runnable rasterWritten) {
		this.staging = staging;
		this.seed = seed;
		this.preset = preset;
		this.geometry = geometry;
		this.workers = workers;
		this.rasterWritten = rasterWritten;
	}

	@Override public void start() throws IOException {
		this.rasterWritten.run();
		for (var ownership : this.geometry.subList(0, Math.min(MAXIMUM_EARLY, this.geometry.size()))) {
			this.early.add(this.staging.writeEarly(this.workers, ownership.key(), ownership, this.codec(ownership), CompressionCodec.DEFLATE));
		}
	}

	/** Behind this the caller may also wait at a checkpoint of the preparation, which needs all workers gone. */
	@Override public void settle() {
		for (var write : this.early) write.settle();
	}

	/** Called once for each geometry, in the order of the list. */
	void finish(int index) throws IOException {
		if (index < this.early.size()) {
			this.early.get(index).finish();
			return;
		}
		var ownership = this.geometry.get(index);
		this.staging.write(ownership.key(), ownership, this.codec(ownership), CompressionCodec.DEFLATE);
	}

	private GeodesicOwnershipCodec codec(GeodesicOwnership ownership) {
		return new GeodesicOwnershipCodec(ownership.key(), this.seed, this.preset);
	}

	/** Returns when no worker encodes any more. Files that were not finished are gone. */
	@Override public void close() throws IOException {
		IOException first = null;
		for (var write : this.early) {
			try {
				write.close();
			} catch (IOException failure) {
				if (first == null) first = failure;
				else first.addSuppressed(failure);
			}
		}
		if (first != null) throw first;
	}
}
