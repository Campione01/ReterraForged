package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.DataFormatException;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;

public final class Stage3HydrologyArtifactBaseline {
	private static final StringSerializer STRINGS = new StringSerializer();

	private Stage3HydrologyArtifactBaseline() {
	}

	public static void main(String[] args) throws Exception {
		Path root = Files.createTempDirectory("rtf-stage3-artifacts");
		try {
			checkDeflateInteroperability();
			checkDomainRoundTrip(root);
			checkCorruptionAndLimits(root);
			checkUnavailableCodecFallback(root);
			checkSingleFlight(root);
			System.out.println("Stage 3 hydrology artifact baseline passed");
		} finally {
			deleteTree(root);
		}
	}

	private static void checkDeflateInteroperability() throws Exception {
		byte[] payload = repeatedPayload();
		DeflateArtifactCompression codec = new DeflateArtifactCompression(DeflateArtifactCompression.DEFAULT_LEVEL);
		require(codec.available(), "JDK DEFLATE codec is unavailable");
		require(CompressionCodec.NONE.id() == 0 && CompressionCodec.fromId(1) == CompressionCodec.ZSTD
			&& codec.codec().id() == 2, "Artifact codec IDs changed");

		ByteArrayOutputStream externalFrame = new ByteArrayOutputStream();
		try (DeflaterOutputStream output = new DeflaterOutputStream(externalFrame)) {
			output.write(payload);
		}
		require(Arrays.equals(payload, codec.decompress(externalFrame.toByteArray(), payload.length, ArtifactLimits.TEST)),
			"Codec rejected a standard zlib frame");
		byte[] streamFrame = codec.compress(payload, ArtifactLimits.TEST);
		try (InflaterInputStream input = new InflaterInputStream(new ByteArrayInputStream(streamFrame))) {
			require(Arrays.equals(payload, input.readAllBytes()), "Codec output was not decodable by the JDK zlib stream");
		}

		byte[] corrupted = streamFrame.clone();
		corrupted[0] ^= 0x5A;
		require(rejectDeflate(codec, corrupted, payload.length, "Corrupted frame").getCause() instanceof DataFormatException,
			"Invalid zlib frame did not preserve its DataFormatException");
		rejectDeflate(codec, streamFrame, -1, "Negative decoded length");
		rejectDeflate(codec, streamFrame, ArtifactLimits.TEST.maximumUncompressedBytes() + 1, "Oversized decoded length");
		rejectDeflate(codec, streamFrame, payload.length + 1, "Premature end of decoded data");
		rejectDeflate(codec, streamFrame, payload.length - 1, "Excess decoded data");
		rejectDeflate(codec, Arrays.copyOf(streamFrame, streamFrame.length - 1), payload.length, "Unfinished frame");
		rejectDeflate(codec, Arrays.copyOf(streamFrame, streamFrame.length + 1), payload.length, "Trailing input");
		byte[] emptyFrame = codec.compress(new byte[0], ArtifactLimits.TEST);
		require(codec.decompress(emptyFrame, 0, ArtifactLimits.TEST).length == 0, "Empty frame did not round trip");

		ArtifactLimits exactLimit = new ArtifactLimits(streamFrame.length, payload.length);
		require(Arrays.equals(streamFrame, codec.compress(payload, exactLimit)), "Exact encoded limit changed the frame");
		boolean rejected = false;
		try {
			codec.compress(payload, new ArtifactLimits(streamFrame.length - 1, payload.length));
		} catch (IOException expected) {
			rejected = true;
		}
		require(rejected, "Oversized encoded frame was accepted");
	}

	private static ArtifactRejectedException rejectDeflate(DeflateArtifactCompression codec, byte[] frame, int length, String fixture) throws IOException {
		try {
			codec.decompress(frame, length, ArtifactLimits.TEST);
		} catch (ArtifactRejectedException expected) {
			return expected;
		}
		throw new IllegalStateException(fixture + " was accepted");
	}

	private static void checkDomainRoundTrip(Path root) throws Exception {
		HydrologyArtifactStore store = deflateStore(root.resolve("round-trip"));
		HydrologyDomainDescriptor domain = domain();
		ArtifactFingerprint domainFingerprint = HydrologyArtifactFingerprints.domain(domain);
		ArtifactKey domainKey = new ArtifactKey(ArtifactKind.DOMAIN, HydrologyArtifactFingerprints.DOMAIN_VERSION, domainFingerprint);
		require(store.write(domainKey, domain, new DomainArtifactSerializer()) == CompressionCodec.DEFLATE, "DEFLATE was not selected for a healthy runtime");
		reportSize(store, domainKey, new DomainArtifactSerializer().serialize(domain).length);
		HydrologyDomainDescriptor restoredDomain = store.read(domainKey, new DomainArtifactSerializer()).orElseThrow();
		require(restoredDomain.id().equals(domain.id()) && restoredDomain.contentHash() == domain.contentHash(), "Domain artifact identity changed after round trip");
		require(Arrays.equals(restoredDomain.coastline(), domain.coastline()), "Domain coastline changed after round trip");

		try (var paths = Files.list(store.directory())) {
			require(paths.noneMatch(path -> path.getFileName().toString().endsWith(".tmp")), "Atomic artifact write left a temporary file");
		}
	}

	private static void reportSize(HydrologyArtifactStore store, ArtifactKey key, int rawBytes) throws IOException {
		long fileBytes = Files.size(store.directory().resolve(key.fileName()));
		System.out.printf("%s payload: %d raw bytes, %d DEFLATE bytes (%d with envelope)%n",
			key.kind(), rawBytes, fileBytes - ArtifactEnvelope.HEADER_BYTES, fileBytes);
	}

	private static void checkCorruptionAndLimits(Path root) throws Exception {
		HydrologyArtifactStore store = deflateStore(root.resolve("corruption"));
		ArtifactKey key = stringKey("checksum");
		store.write(key, "verified-payload", STRINGS);
		Path path = store.directory().resolve(key.fileName());
		byte[] bytes = Files.readAllBytes(path);
		bytes[bytes.length - 1] ^= 0x01;
		Files.write(path, bytes);
		require(store.read(key, STRINGS).isEmpty() && !Files.exists(path), "Checksum failure was not rejected and removed");

		ArtifactKey hashKey = stringKey("decoded-hash");
		store.write(hashKey, "verified-payload", STRINGS);
		Path hashPath = store.directory().resolve(hashKey.fileName());
		byte[] wrongHash = Files.readAllBytes(hashPath);
		wrongHash[ArtifactEnvelope.HEADER_BYTES - Integer.BYTES - ArtifactFingerprint.BYTE_LENGTH] ^= 0x01;
		Files.write(hashPath, wrongHash);
		require(store.read(hashKey, STRINGS).isEmpty() && !Files.exists(hashPath), "Decoded SHA-256 failure was not rejected and removed");

		ArtifactKey truncatedKey = stringKey("truncated");
		store.write(truncatedKey, "truncated-payload", STRINGS);
		Path truncatedPath = store.directory().resolve(truncatedKey.fileName());
		byte[] truncated = Files.readAllBytes(truncatedPath);
		Files.write(truncatedPath, Arrays.copyOf(truncated, truncated.length - 3));
		require(store.read(truncatedKey, STRINGS).isEmpty(), "Truncated artifact was accepted");

		ArtifactKey oversizedKey = stringKey("oversized");
		store.write(oversizedKey, "small", STRINGS);
		Path oversizedPath = store.directory().resolve(oversizedKey.fileName());
		byte[] oversized = Files.readAllBytes(oversizedPath);
		ByteBuffer.wrap(oversized).putInt(44, ArtifactLimits.TEST.maximumUncompressedBytes() + 1);
		Files.write(oversizedPath, oversized);
		require(store.read(oversizedKey, STRINGS).isEmpty(), "Oversized decoded length was accepted");

		ArtifactKey sourceKey = stringKey("identity-source");
		ArtifactKey targetKey = stringKey("identity-target");
		store.write(sourceKey, "identity", STRINGS);
		Files.copy(store.directory().resolve(sourceKey.fileName()), store.directory().resolve(targetKey.fileName()));
		require(store.read(targetKey, STRINGS).isEmpty(), "Mismatched fingerprint envelope was accepted");
	}

	private static void checkUnavailableCodecFallback(Path root) throws Exception {
		Path cacheRoot = root.resolve("codec-fallback");
		HydrologyArtifactStore deflate = deflateStore(cacheRoot);
		ArtifactKey deflateKey = stringKey("deflate-retained");
		deflate.write(deflateKey, "deflate", STRINGS);
		Path deflatePath = deflate.directory().resolve(deflateKey.fileName());
		HydrologyArtifactStore noneOnlyReader = new HydrologyArtifactStore(cacheRoot, ArtifactLimits.TEST, HydrologyArtifactCodecs.noneOnly(), CompressionCodec.NONE);
		require(noneOnlyReader.read(deflateKey, STRINGS).isEmpty() && Files.isRegularFile(deflatePath), "Unavailable DEFLATE codec did not behave as a non-destructive cache miss");

		byte[] reservedCodec = Files.readAllBytes(deflatePath);
		reservedCodec[Integer.BYTES + Short.BYTES + Byte.BYTES] = (byte) CompressionCodec.ZSTD.id();
		Files.write(deflatePath, reservedCodec);
		require(deflate.read(deflateKey, STRINGS).isEmpty() && Files.isRegularFile(deflatePath), "Reserved Zstd codec did not behave as a non-destructive cache miss");

		ArtifactKey noneKey = stringKey("none-fallback");
		require(noneOnlyReader.write(noneKey, "none", STRINGS) == CompressionCodec.NONE, "NONE fallback was not selected");
		require(noneOnlyReader.read(noneKey, STRINGS).orElseThrow().equals("none"), "NONE artifact did not round trip");
	}

	private static void checkSingleFlight(Path root) throws Exception {
		HydrologyArtifactStore store = new HydrologyArtifactStore(root.resolve("single-flight"), ArtifactLimits.TEST, HydrologyArtifactCodecs.noneOnly(), CompressionCodec.NONE);
		ArtifactKey key = stringKey("single-flight");
		AtomicInteger computations = new AtomicInteger();
		ExecutorService executor = Executors.newFixedThreadPool(4);
		try {
			CompletableFuture<String> first = store.readThrough(key, STRINGS, () -> computeOnce(computations), executor);
			List<CompletableFuture<String>> requests = java.util.stream.IntStream.range(0, 15)
				.mapToObj(index -> store.readThrough(key, STRINGS, () -> computeOnce(computations), executor))
				.toList();
			first.join();
			for (CompletableFuture<String> request : requests) require(request.join().equals("single-result"), "Single-flight result changed");
			require(computations.get() == 1, "Concurrent artifact requests performed duplicate computation");
		} finally {
			executor.shutdownNow();
		}
	}

	private static String computeOnce(AtomicInteger computations) {
		computations.incrementAndGet();
		try {
			Thread.sleep(50L);
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(interrupted);
		}
		return "single-result";
	}

	private static HydrologyDomainDescriptor domain() {
		long seed = 42L;
		IslandDomainFingerprint preset = new IslandDomainFingerprint("1".repeat(64));
		HydrologyBounds landBounds = new HydrologyBounds(-16, -16, 16, 16);
		HydrologyBounds samplingBounds = new HydrologyBounds(-32, -32, 32, 32);
		long[] land = { HydrologyDomainDescriptor.pack(-1, 0), HydrologyDomainDescriptor.pack(0, 0), HydrologyDomainDescriptor.pack(1, 0) };
		long[] coastline = { HydrologyDomainDescriptor.pack(-1, 0), HydrologyDomainDescriptor.pack(1, 0) };
		long[] outlets = { HydrologyDomainDescriptor.pack(1, 0) };
		long hash = HydrologyDomainIntegrity.hash(seed, preset.value(), 1, 0, 0, landBounds, samplingBounds, 16, 8, 2, land, coastline, outlets);
		return new HydrologyDomainDescriptor(
			HydrologyDomainId.create(seed, preset, 0, 0, 1), seed, preset, 1, 0, 0,
			landBounds, samplingBounds, 16, 8, 2, land, coastline, outlets, hash
		);
	}

	private static ArtifactKey stringKey(String name) {
		return new ArtifactKey(ArtifactKind.MANIFEST, 1, ArtifactFingerprint.hashUtf8(name));
	}

	private static HydrologyArtifactStore deflateStore(Path root) throws IOException {
		return new HydrologyArtifactStore(root, ArtifactLimits.TEST, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
	}

	private static byte[] repeatedPayload() {
		byte[] line = "RFC1950-DEFLATE-hydrology-artifact\n".getBytes(StandardCharsets.UTF_8);
		byte[] payload = new byte[line.length * 4096];
		for (int offset = 0; offset < payload.length; offset += line.length) System.arraycopy(line, 0, payload, offset, line.length);
		return payload;
	}

	private static void deleteTree(Path root) throws IOException {
		if (!Files.exists(root)) return;
		try (var paths = Files.walk(root)) {
			for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
		}
	}

	private static void require(boolean condition, String message) {
		if (!condition) throw new IllegalStateException(message);
	}

	private static final class StringSerializer implements ArtifactSerializer<String> {
		@Override
		public byte[] serialize(String value) {
			return value.getBytes(StandardCharsets.UTF_8);
		}

		@Override
		public String deserialize(byte[] payload) {
			return new String(payload, StandardCharsets.UTF_8);
		}
	}
}
