package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleBinaryOperator;

import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

final class StoredFormWriter {
	private static final int SAMPLE_COUNT = 4096;
	private static final int CHANNEL_SAMPLES = 1024;
	private static final int BORDER_PAIRS = 512;

	private StoredFormWriter() {
	}

	static StoredFormFiles.Written write(HydrologyArtifactStore stage, long seed, ArtifactFingerprint input,
		ArtifactFingerprint settings, String domain, int units, ArtifactFingerprint sampled, HydrologyResult solved,
		HydrologyParallelism scheduler, BooleanSupplier cancelled) throws IOException {
		return write(stage, seed, input, settings, domain, units, sampled, solved, scheduler, cancelled, ComputationProfile.STANDARD);
	}

	static StoredFormFiles.Written write(HydrologyArtifactStore stage, long seed, ArtifactFingerprint input,
		ArtifactFingerprint settings, String domain, int units, ArtifactFingerprint sampled, HydrologyResult solved,
		HydrologyParallelism scheduler, BooleanSupplier cancelled, ComputationProfile profile) throws IOException {
		return write(stage, seed, input, settings, domain, units, sampled, solved, scheduler, cancelled, profile, StoredFormFiles.GrantObserver.NONE);
	}

	static StoredFormFiles.Written write(HydrologyArtifactStore stage, long seed, ArtifactFingerprint input,
		ArtifactFingerprint settings, String domain, int units, ArtifactFingerprint sampled, HydrologyResult solved,
		HydrologyParallelism scheduler, BooleanSupplier cancelled, ComputationProfile profile,
		StoredFormFiles.GrantObserver grant) throws IOException {
		return write(stage, seed, input, settings, domain, units, sampled, solved, scheduler, cancelled, profile, grant, StoredFormFiles.BesideVectors.NOTHING);
	}

	static StoredFormFiles.Written write(HydrologyArtifactStore stage, long seed, ArtifactFingerprint input,
		ArtifactFingerprint settings, String domain, int units, ArtifactFingerprint sampled, HydrologyResult solved,
		HydrologyParallelism scheduler, BooleanSupplier cancelled, ComputationProfile profile,
		StoredFormFiles.GrantObserver grant, StoredFormFiles.BesideVectors beside) throws IOException {
		return StoredFormFiles.write(stage, seed, input, settings, domain, units, sampled, solved.stored,
			ArtifactFingerprint.parse(solved.contentHash), scheduler, cancelled, profile, grant, beside);
	}

	static void verify(HydrologyArtifactStore stage, StoredFormFiles.Written files, HydrologyResult solved,
		DoubleBinaryOperator baseHeight, BooleanSupplier cancelled, String expectedDomainId, int expectedUnitsPerNormalized,
		ArtifactFingerprint expectedInputContentHash) throws IOException {
		verify(stage, files, solved, baseHeight, cancelled, expectedDomainId, expectedUnitsPerNormalized, expectedInputContentHash,
			ComputationProfile.STANDARD);
	}

	static void verify(HydrologyArtifactStore stage, StoredFormFiles.Written files, HydrologyResult solved,
		DoubleBinaryOperator baseHeight, BooleanSupplier cancelled, String expectedDomainId, int expectedUnitsPerNormalized,
		ArtifactFingerprint expectedInputContentHash, ComputationProfile profile) throws IOException {
		verify(stage, files, solved, baseHeight, cancelled, expectedDomainId, expectedUnitsPerNormalized,
			expectedInputContentHash, profile, StoredFormFiles.GrantObserver.NONE);
	}

	static void verify(HydrologyArtifactStore stage, StoredFormFiles.Written files, HydrologyResult solved,
		DoubleBinaryOperator baseHeight, BooleanSupplier cancelled, String expectedDomainId, int expectedUnitsPerNormalized,
		ArtifactFingerprint expectedInputContentHash, ComputationProfile profile,
		StoredFormFiles.GrantObserver grant) throws IOException {
		verify(stage, files, solved, baseHeight, cancelled, expectedDomainId, expectedUnitsPerNormalized,
			expectedInputContentHash, profile, grant, HydrologyParallelism.direct());
	}

	/** The base height is only read on the calling thread. */
	static void verify(HydrologyArtifactStore stage, StoredFormFiles.Written files, HydrologyResult solved,
		DoubleBinaryOperator baseHeight, BooleanSupplier cancelled, String expectedDomainId, int expectedUnitsPerNormalized,
		ArtifactFingerprint expectedInputContentHash, ComputationProfile profile,
		StoredFormFiles.GrantObserver grant, HydrologyParallelism workers) throws IOException {
		checkCancelled(cancelled);
		var core = solved.stored.header;
		var coreHash = ArtifactFingerprint.parse(solved.contentHash);
		var readParameters = core.read.asMap().entrySet().stream()
			.map(entry -> new RasterContainer.ReadParameter(entry.getKey(), ((Number) entry.getValue()).doubleValue())).toList();
		var expectedHeader = new RasterContainer.Header(core.version, StoredFormFiles.PROD_ALGORITHM_VERSION, expectedDomainId,
			core.originX, core.originZ, core.spacing, core.width, core.height, core.seaLevel, readParameters,
			expectedUnitsPerNormalized, StoredForm.TILE, StoredForm.APRON_LO, StoredForm.APRON_HI, core.tilesX, core.tilesZ,
			coreHash, expectedInputContentHash, profile);
		try {
			var pages = reserveVerification(solved.stored, grant);
			try (var raster = stage.openRaster(files.raster())) {
				if (!expectedHeader.equals(raster.header()) || !coreHash.equals(files.storedFormHash())) {
					throw new RequiredArtifactException("Stored fluvial raster header does not match the expected domain, units, provenance, profile or solve");
				}
				var view = StoredFormFiles.verificationView(stage, raster, files, solved.stored, cancelled, pages, workers);
				compareSamples(FluvialReader.forVerification(solved.stored), FluvialReader.forVerification(view),
					baseHeight, expectedDomainId, cancelled);
				checkCancelled(cancelled);
			}
		} finally {
			grant.resize(0);
		}
	}

	private static StoredFormFiles.GrantObserver reserveVerification(StoredForm form, StoredFormFiles.GrantObserver grant) {
		if (grant == StoredFormFiles.GrantObserver.NONE) return grant;
		long peak = StoredFormFiles.actualVerificationBytes(form, ArtifactLimits.PREVIEW);
		grant.resize(peak);
		// Keep the complete grant through both readers. A damaged page can still demand
		// more than the frozen form predicted, while the index and envelope remain live.
		long fixed = Math.addExact(RasterContainer.actualRetainedIndexBytes(form), StoredFormFiles.aprioriEnvelopeBytes(ArtifactLimits.PREVIEW));
		long available = peak - fixed;
		return bytes -> {
			if (bytes > available) grant.resize(Math.addExact(fixed, bytes));
		};
	}

	static void compareSamples(FluvialReader original, FluvialReader decoded, DoubleBinaryOperator baseHeight,
		String domain, BooleanSupplier cancelled) throws IOException {
		var random = new Random(ByteBuffer.wrap(ArtifactFingerprint.hashUtf8(domain).bytes()).getLong());
		var header = original.header();
		var vectors = original.vectors();
		var expected = new BlockSample();
		var actual = new BlockSample();
		var shore = original.adaptiveFacts().lakeShore();
		if (shore != null) {
			for (var column : shore.columns()) {
				checkCancelled(cancelled);
				int x = column.x(), z = column.z();
				original.sample(x, z, column.base(), expected);
				decoded.sample(x, z, column.base(), actual);
				if (!actual.owned || actual.landform != BlockSample.LAKE || actual.lake != column.lake()
					|| !sameBits(actual.bed, column.bed()) || !sameBits(actual.water, column.level())) {
					throw new RequiredArtifactException("Stored fluvial sample lost its certified shore at (" + x + ", " + z + ")");
				}
				requireSameSample(expected, actual, x, z);
			}
		}
		long minX = (long) Math.ceil(header.originX);
		long minZ = (long) Math.ceil(header.originZ);
		long width = (long) Math.floor(header.originX + (header.width - 1) * header.spacing) - minX + 1;
		long height = (long) Math.floor(header.originZ + (header.height - 1) * header.spacing) - minZ + 1;
		int channels = Math.min(vectors.x.length, CHANNEL_SAMPLES);
		int xBorders = header.tilesX - 1;
		int zBorders = header.tilesZ - 1;
		int pairs = xBorders + zBorders == 0 ? 0 : BORDER_PAIRS;
		int interior = SAMPLE_COUNT - channels - 2 * pairs;

		// Sample the full lattice on a jittered grid, then concentrate on vector vertices and both sides of tile borders.
		int columns = 64;
		int rows = Math.ceilDiv(interior, columns);
		for (int i = 0; i < interior; i++) {
			long x = minX + (long) ((i % columns + random.nextDouble()) * width / columns);
			long z = minZ + (long) ((i / columns + random.nextDouble()) * height / rows);
			compareSample(original, decoded, baseHeight, cancelled, expected, actual, (int) x, (int) z);
		}
		int vertexStart = channels == 0 ? 0 : random.nextInt(vectors.x.length);
		for (int i = 0; i < channels; i++) {
			int vertex = (int) ((vertexStart + (long) i * vectors.x.length / channels) % vectors.x.length);
			int x = Math.round(vectors.x[vertex]);
			int z = Math.round(vectors.z[vertex]);
			compareSample(original, decoded, baseHeight, cancelled, expected, actual, x, z);
		}
		int borderStart = pairs == 0 ? 0 : random.nextInt(xBorders + zBorders);
		double tileWidth = StoredForm.TILE * header.spacing;
		for (int i = 0; i < pairs; i++) {
			int border = (borderStart + i) % (xBorders + zBorders);
			if (border < xBorders) {
				int x = (int) Math.ceil(header.originX + (border + 1) * tileWidth);
				int z = (int) (minZ + (long) (random.nextDouble() * height));
				compareSample(original, decoded, baseHeight, cancelled, expected, actual, x - 1, z);
				compareSample(original, decoded, baseHeight, cancelled, expected, actual, x, z);
			} else {
				int x = (int) (minX + (long) (random.nextDouble() * width));
				int z = (int) Math.ceil(header.originZ + (border - xBorders + 1) * tileWidth);
				compareSample(original, decoded, baseHeight, cancelled, expected, actual, x, z - 1);
				compareSample(original, decoded, baseHeight, cancelled, expected, actual, x, z);
			}
		}
	}

	private static void compareSample(FluvialReader original, FluvialReader decoded, DoubleBinaryOperator baseHeight,
		BooleanSupplier cancelled, BlockSample expected, BlockSample actual, int x, int z) throws IOException {
		checkCancelled(cancelled);
		double base = baseHeight.applyAsDouble(x, z);
		original.sampleForClassification(x, z, base, expected);
		decoded.sampleForClassification(x, z, base, actual);
		requireSameSample(expected, actual, x, z);
	}

	private static void requireSameSample(BlockSample expected, BlockSample actual, int x, int z) throws RequiredArtifactException {
		if (expected.owned != actual.owned || expected.absolute != actual.absolute || expected.landform != actual.landform
			|| expected.stream != actual.stream || expected.lake != actual.lake || expected.relict != actual.relict
			|| expected.terraceLevel != actual.terraceLevel || expected.entrenched != actual.entrenched
			|| expected.cliffBand != actual.cliffBand
			|| !sameBits(expected.height, actual.height) || !sameBits(expected.correction, actual.correction)
			|| !sameBits(expected.water, actual.water) || !sameBits(expected.bed, actual.bed)
			|| !sameBits(expected.channelWidth, actual.channelWidth) || !sameBits(expected.relative, actual.relative)
			|| !sameBits(expected.floor, actual.floor) || !sameBits(expected.distanceToWater, actual.distanceToWater)
			|| !sameBits(expected.alluvium, actual.alluvium)) {
			throw new RequiredArtifactException("Stored fluvial sample differs from the solve at (" + x + ", " + z + ")");
		}
	}

	private static boolean sameBits(double a, double b) {
		return Double.doubleToRawLongBits(a) == Double.doubleToRawLongBits(b);
	}

	private static void checkCancelled(BooleanSupplier cancelled) {
		if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) {
			throw new CancellationException("Fluvial stored form verification was cancelled");
		}
	}
}
