package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;

/** Manual revision-4 stop gate, not a regular test. The caller owns the fresh output and its eventual cleanup. */
public final class StageJReferenceProbe {
	private static final long MINIMUM_FREE = 3L << 30;
	// Revision 4 on the RTF default with shoreDepth 16 (input ded5f3b2...); the frozen lab dump, without the field, gives 8509ff32...
	private static final String DEFAULT_HASH = "671371f3864bb15c85fb3fed4de20fd23671e90c8193207350c2f22dbe355d7d";
	private static final String OWNER_HASH = "86c9844b0ee81df19e290b639755a4edb94689485a2d487ecd76a4dec619b8bc";
	private static final String HEADER = "preset,seed,quality,workers,pin_matches,store_root,manifest_key,manifest_content_hash,"
		+ "domain_id,descriptor_id,descriptor_hash,descriptor_anchor,discovery_anchor,coarse_land_nodes,coarse_land_hash,"
		+ "land_bounds,sampling_bounds,origin_x,origin_z,spacing,width,height,enclosed,fine_land_nodes,excluded_nodes,owned_nodes,"
		+ "growth_steps,river_maps,units,sea_level,preset_input,settings_input,sampled_input,stored_form,"
		+ "base_elevation_hash,node_kind_hash,ownership_hash,erodibility_hash,rain_hash,solver_parameters_hash,solver_parameters_single_thread_hash";

	private StageJReferenceProbe() {}

	public static void main(String[] args) throws Exception {
		if (args.length < 3 || args.length > 4) throw new IllegalArgumentException("Usage: StageJReferenceProbe <owner-json> <fresh-scratch> <fresh-csv> [workers=16]");
		int workers = args.length == 4 ? Integer.parseInt(args[3]) : 16;
		if (workers < 1 || workers > 16) throw new IllegalArgumentException("Workers must be in 1..16");
		Path scratch = freshPath(Path.of(args[1]));
		Path csv = freshPath(Path.of(args[2]));
		if (scratch.equals(csv)) throw new IOException("Scratch and CSV must be separate paths");
		requireFree(scratch.getParent());
		requireFree(csv.getParent());
		TestContexts.bootstrapMinecraft();
		Preset owner;
		try (var input = Files.newBufferedReader(Path.of(args[0]))) {
			owner = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(input)).getOrThrow();
		}
		Files.createDirectory(scratch);
		try (var output = Files.newBufferedWriter(csv, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			output.write(HEADER);
			output.newLine();
			output.flush();
			verify("default", 0, TestContexts.legacyTerrain(TestContexts.preset(), 16), DEFAULT_HASH, scratch.resolve("default"), output, workers);
			verify("owner", 42, TestContexts.legacyTerrain(owner, owner.world().properties.shoreDepth), OWNER_HASH, scratch.resolve("owner"), output, workers);
		}
	}

	private static void verify(String name, long seed, Preset preset, String pinned, Path root, BufferedWriter out, int workers) throws Exception {
		requireFree(root.getParent());
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		preset.fluvialErosion().maximumComputedIslands = 1;
		var request = new FluvialPreparationRequest(preset, TestContexts.noise(preset), seed);
		var discovery = describe(preset, request);
		var descriptor = discovery.descriptor();
		var store = new HydrologyArtifactStore(root, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		var provenance = new AtomicReference<InputDetails>();
		var service = new FluvialPreparationService(store, workers, StageJReferenceProbe::availableHeap, input -> {
			if (input.erosion.threads != workers) throw new IllegalStateException("Solver did not receive the requested worker count");
			if (!provenance.compareAndSet(null, InputDetails.of(input))) throw new IllegalStateException("Reference request solved more than one island");
			return HydrologySolver.solve(input);
		});
		FluvialPreparationResult result;
		try {
			result = service.prepare(request, () -> false, ignored -> {});
		} catch (IOException failure) {
			System.err.printf("STAGE_J_REFERENCE refused %s seed=%d descriptor=%s discoveryAnchor=%s sampler=%s%n", name, seed,
				descriptor, discovery.anchor(), provenance.get());
			throw failure;
		}
		var details = provenance.get();
		if (result.islands().size() != 1 || details == null) throw new IOException("Expected a single reference island for " + name);
		var entry = result.manifest().island(0);
		var report = result.islands().getFirst();
		var lattice = report.lattice();
		var reread = FluvialRepository.verify(result.storeRoot(), result.manifestKey(), FluvialRepository.Identity.of(preset, seed));
		if (!entry.equals(reread.island(0))) throw new IOException("Reference publication did not round-trip: " + name);
		boolean same = pinned.equals(report.storedFormHash().value()) && report.excludedNodes() == 0;
		long[] coarseLand = descriptor.coarseLandMask();
		writeRow(out, name, seed, FluvialQuality.BALANCED, workers, same, result.storeRoot(), result.manifestKey().fingerprint(),
			Long.toUnsignedString(result.manifest().contentHash(), 16), entry.domainId(), descriptor.id().value(),
			Long.toUnsignedString(descriptor.contentHash(), 16), descriptor.canonicalAnchorX() + ":" + descriptor.canonicalAnchorZ(),
			discovery.anchor(), coarseLand.length, digest(coarseLand.length, bytes -> { for (long p : coarseLand) bytes.putLong(p); }),
			descriptor.landBounds(), descriptor.samplingBounds(), lattice.originX(), lattice.originZ(), lattice.spacing(), lattice.width(),
			lattice.height(), lattice.enclosed(), report.landNodes(), report.excludedNodes(), report.ownedNodes(), report.growthSteps(),
			entry.riverContinents().length, report.unitsPerNormalized(), report.seaLevel(), result.inputFingerprint(), result.settingsFingerprint(),
			report.inputContentHash(), report.storedFormHash(), details.base(), details.kinds(), details.ownership(), details.rock(), details.rain(), details.parameters(), details.singleThreadParameters());
		System.out.printf("STAGE_J_REFERENCE %s seed=%d pin=%s id=%s descriptor=%s/%s discoveryAnchor=%s land=%s sampling=%s lattice=%s input=%s stored=%s manifest=%s store=%s%n",
			name, seed, same ? "MATCH" : "MISMATCH", entry.domainId(), descriptor.id().value(), Long.toUnsignedString(descriptor.contentHash(), 16),
			discovery.anchor(), descriptor.landBounds(), descriptor.samplingBounds(), lattice, report.inputContentHash(), report.storedFormHash(),
			result.manifestKey().fingerprint(), result.storeRoot());
		if (!same) throw new IOException("Reference pin changed for " + name + ": expected " + pinned + ", got " + report.storedFormHash()
			+ "; excluded=" + report.excludedNodes() + "; solver input=" + details);
		requireFree(root.getParent());
	}

	private static Discovery describe(Preset preset, FluvialPreparationRequest request) throws IOException {
		var context = GeneratorContext.makeUncached(preset, request.noises(), (int) request.worldSeed(), 3, 0, 2, null);
		try {
			var config = IslandDomainResolver.Config.production(FluvialQuality.BALANCED.nodeBudget());
			var sampler = TerrainSurfaceSampler.heightmap(context.generator.getHeightmap());
			var center = preset.world().properties.spawnType.getSearchCenter(context);
			var anchor = PreparationDomains.anchor(center, sampler, config.coarseSpacing(), 64, () -> false);
			if (anchor == null) throw new IOException("Reference spawn search found no anchor");
			var descriptor = new IslandDomainResolver(config).resolve(new IslandDomainResolver.Request(request.worldSeed(), IslandDomainFingerprint.from(preset),
				anchor.getX(), anchor.getZ(), sampler, () -> false, ignored -> {}));
			return new Discovery(anchor.getX() + ":" + anchor.getZ(), descriptor);
		} finally {
			context.close();
		}
	}

	private static long availableHeap() {
		Runtime vm = Runtime.getRuntime();
		return vm.maxMemory() - (vm.totalMemory() - vm.freeMemory());
	}

	private static Path freshPath(Path path) throws IOException {
		Path absolute = path.toAbsolutePath().normalize();
		if (absolute.getParent() == null) throw new IOException("Do not use a drive root as output: " + absolute);
		Path resolved = absolute.getParent().toRealPath().resolve(absolute.getFileName());
		if (Files.exists(resolved, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw new IOException("Output already exists: " + resolved);
		return resolved;
	}

	private static void requireFree(Path parent) throws IOException {
		if (Files.getFileStore(parent).getUsableSpace() <= MINIMUM_FREE) throw new IOException("Stage J needs more than 3 GiB free at " + parent);
	}

	private static void writeRow(BufferedWriter out, Object... values) throws IOException {
		if (values.length != HEADER.split(",").length) throw new IOException("Reference CSV schema mismatch");
		for (int i = 0; i < values.length; i++) {
			if (i > 0) out.write(',');
			out.write('"');
			out.write(values[i].toString().replace("\"", "\"\""));
			out.write('"');
		}
		out.newLine();
		out.flush();
	}

	private static String hashFloats(float[] values) {
		return digest(values.length, bytes -> { for (float v : values) bytes.putInt(Float.floatToRawIntBits(v)); });
	}

	private static String hashBytes(byte[] values) {
		return digest(values.length, bytes -> { for (byte v : values) bytes.put(v); });
	}

	private static String digest(int length, Consumer<DigestBuffer> sink) {
		var bytes = new DigestBuffer();
		bytes.putInt(length);
		sink.accept(bytes);
		return bytes.finish();
	}

	private record Discovery(String anchor, HydrologyDomainDescriptor descriptor) {}

	static String parameterHash(Map<String, Object> parameters, boolean singleThread) {
		var canonical = new TreeMap<>(parameters);
		if (!(canonical.get("threads") instanceof Integer threads) || threads < 1) {
			throw new IllegalArgumentException("Expected a positive integer threads parameter");
		}
		if (singleThread) canonical.put("threads", 1);
		return hashBytes(canonical.toString().getBytes(StandardCharsets.UTF_8));
	}

	private record InputDetails(String base, String kinds, String ownership, String rock, String rain, String parameters, String singleThreadParameters) {
		static InputDetails of(HydrologyInput input) {
			var params = new TreeMap<>(input.erosion.asMap());
			input.network.asMap().forEach((key, value) -> params.put("network." + key, value));
			input.read.asMap().forEach((key, value) -> params.put("read." + key, value));
			return new InputDetails(hashFloats(input.baseElevation), hashBytes(input.nodeKind), hashBytes(input.owned),
				hashFloats(input.erodibility), hashFloats(input.rain), parameterHash(params, false), parameterHash(params, true));
		}
	}

	private static final class DigestBuffer {
		private final MessageDigest digest;
		private final ByteBuffer bytes = ByteBuffer.allocate(64 * 1024);

		DigestBuffer() {
			try {
				this.digest = MessageDigest.getInstance("SHA-256");
			} catch (NoSuchAlgorithmException unavailable) {
				throw new IllegalStateException(unavailable);
			}
		}

		void put(byte value) { if (!this.bytes.hasRemaining()) this.flush(); this.bytes.put(value); }
		void putInt(int value) { if (this.bytes.remaining() < Integer.BYTES) this.flush(); this.bytes.putInt(value); }
		void putLong(long value) { if (this.bytes.remaining() < Long.BYTES) this.flush(); this.bytes.putLong(value); }

		private void flush() {
			this.digest.update(this.bytes.array(), 0, this.bytes.position());
			this.bytes.clear();
		}

		String finish() { this.flush(); return HexFormat.of().formatHex(this.digest.digest()); }
	}
}
