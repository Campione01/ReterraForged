package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;
import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

/** Manual, synchronous domain-only allocation/CPU microbenchmark; never prepares a world or invokes the v2 solver. */
public final class FluvialStageKDomainProfile {
	private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
	private static final BooleanSupplier CANCELLED = () -> Thread.currentThread().isInterrupted();
	private static final String USAGE = "FluvialStageKDomainProfile <owner|default> <owner-preset.json|-> "
		+ "<fresh-output-directory> <iterations:2+>";
	private static final List<String> NOTES = List.of(
		"Domain-only microbenchmark of IslandDomainResolver.resolve, with the production named BALANCED config and default memo capacity. No lattice sampling, v2 solve, stored form, preparation store, client or generation timing is performed.",
		"Use a fresh JVM and the identical CLI/classpath harness for each source variant. Owner uses seed 42; default uses seed 0. Choose 11 iterations for one cold first resolve and ten warm resolves.",
		"The fixed anchor is found once before timing using the production spawn search and 64 coarse rings. First resolve is cold for the domain algorithm, not JVM/OS/terrain-cold: bootstrap, anchor search and context setup already ran.",
		"Every iteration constructs a fresh preset copy, noise lookup, uncached GeneratorContext, sampler, request and resolver before timing. The production resolver creates its fresh memo inside resolve. No memo/context/result reuse and no forced GC.",
		"Current-thread allocated bytes are exact ThreadMXBean counter differences, not heap usage, a JFR sample estimate or process-wide allocated bytes. Only the synchronous resolving thread is counted; native allocations, other threads and JIT/GC thread allocations are excluded.",
		"Current-thread CPU and whole-process CPU are counter differences, in nanosecond units with platform-dependent resolution. Process CPU also includes GC/JIT and other JVM threads, including terminated threads. Neither counter promises nanosecond accuracy.",
		"Counter snapshots are adjacent, not atomic. Preallocated snapshots put allocation reads immediately outside the wall-clock resolve boundary; no harness object is allocated between those reads. Counter-read and raw-sampler-count overhead remain included where the boundaries encompass them; nothing is subtracted or inferred from samples.",
		"Unsupported, disabled-after-enabling, negative or decreasing required CPU/allocation counters fail explicitly. Supported CPU/allocation counters are enabled in this JVM if necessary and their original enabled states are restored on exit. No player/JVM flag is required.",
		"GC values are per-collector count/time counter deltas bracketing resolve, with millisecond collection-time resolution. Unsupported GC counters are null, not zero; collector time is not necessarily stop-the-world pause time.",
		"Raw sampler calls count only real heightmap samples below the resolver's memo, excluding anchor/setup/verification. Each invocation requires the same raw-call count and descriptor identity for all iterations. Compare these exact fields between source variants too.",
		"Descriptor fingerprints are computed after timing: SHA-256 over version-tagged DataOutputStream metadata and length-prefixed sorted long arrays, separate array SHA-256 values, and the original 64-bit content hash revalidated against its fields. These are descriptor/mask identities, not v2 stored-form hashes.",
		"Setup, descriptor verification/fingerprinting, context close and report IO are outside resolve timing. Their allocation/GC effects can still influence subsequent warm runs. This microbenchmark does not establish complete-preparation or in-game speedup.");

	private FluvialStageKDomainProfile() {
	}

	public static void main(String[] args) throws Exception {
		if (args.length == 1 && args[0].equals("--help")) {
			System.out.println(USAGE);
			NOTES.forEach(System.out::println);
			return;
		}
		Options options = Options.parse(args);
		try (var meters = new Meters()) {
			TestContexts.bootstrapMinecraft();
			byte[] source = options.ownerFile() == null ? null : Files.readAllBytes(options.ownerFile());
			Preset preset = source == null ? Presets.makeRTFDefault()
				: Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(new String(source, StandardCharsets.UTF_8))).getOrThrow();
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			preset.fluvialErosion().quality = FluvialQuality.BALANCED;
			IslandDomainFingerprint fingerprint = IslandDomainFingerprint.from(preset);
			var config = IslandDomainResolver.Config.production(FluvialQuality.BALANCED.nodeBudget());
			long anchorStart = System.nanoTime();
			Anchor anchor = findAnchor(preset, options.seed(), config.coarseSpacing());
			long anchorNanos = System.nanoTime() - anchorStart;
			Path output = freshOutput(options.output());
			var metadata = new JsonObject();
			metadata.addProperty("harness", FluvialStageKDomainProfile.class.getName());
			metadata.addProperty("usage", USAGE);
			metadata.addProperty("preset", options.presetName());
			metadata.addProperty("presetPath", options.ownerFile() == null ? null : options.ownerFile().toString());
			metadata.addProperty("presetFileSha256", source == null ? null : HexFormat.of().formatHex(sha256().digest(source)));
			metadata.addProperty("presetDomainFingerprint", fingerprint.value());
			metadata.addProperty("seed", options.seed());
			metadata.addProperty("quality", FluvialQuality.BALANCED.name());
			metadata.addProperty("namedQualityNodeBudget", FluvialQuality.BALANCED.nodeBudget());
			metadata.addProperty("memoCapacity", IslandDomainResolver.DEFAULT_MEMO_CAPACITY);
			metadata.add("resolverConfig", JSON.toJsonTree(config));
			metadata.add("anchor", JSON.toJsonTree(anchor));
			metadata.addProperty("anchorSetupWallNanos", anchorNanos);
			metadata.addProperty("iterations", options.iterations());
			metadata.addProperty("javaVersion", System.getProperty("java.version"));
			metadata.addProperty("vmName", System.getProperty("java.vm.name"));
			metadata.addProperty("maxHeapBytes", Runtime.getRuntime().maxMemory());
			metadata.addProperty("currentThreadId", meters.threadId);
			metadata.addProperty("threadCpuEnabledBefore", meters.cpuEnabledBefore);
			metadata.addProperty("threadAllocationEnabledBefore", meters.allocationEnabledBefore);
			metadata.addProperty("resolverClassResource", IslandDomainResolver.class.getResource("IslandDomainResolver.class").toString());
			metadata.add("interpretation", JSON.toJsonTree(NOTES));
			write(output.resolve("metadata.json"), metadata);
			Signature reference = null;
			for (int iteration = 1; iteration <= options.iterations(); iteration++) {
				Signature measured = iteration(options, preset, fingerprint, config, anchor, meters, output, iteration);
				if (reference != null && !reference.equals(measured)) {
					throw new AssertionError("Domain identity/raw sampler count changed at iteration " + iteration + "; actual report retained");
				}
				reference = measured;
			}
			var complete = new JsonObject();
			complete.addProperty("status", "complete");
			complete.addProperty("iterations", options.iterations());
			complete.addProperty("coldWarmSignaturesMatch", true);
			complete.add("signature", JSON.toJsonTree(reference));
			write(output.resolve("complete.json"), complete);
		}
	}

	private static Signature iteration(Options options, Preset preset, IslandDomainFingerprint fingerprint,
		IslandDomainResolver.Config config, Anchor anchor, Meters meters, Path output, int iteration) throws IOException {
		var report = new JsonObject();
		report.addProperty("iteration", iteration);
		report.addProperty("temperature", iteration == 1 ? "cold-first-resolve" : "warm-fresh-context-and-memo");
		String name = String.format(Locale.ROOT, "iteration-%02d-%s.json", iteration, iteration == 1 ? "cold" : "warm");
		Stamp before = new Stamp(meters.collectors.size()), after = new Stamp(meters.collectors.size());
		GeneratorContext context = null;
		CountingSampler sampler = null;
		boolean measured = false;
		Signature signature;
		try {
			long setupStart = System.nanoTime();
			context = context(preset.copy(), options.seed());
			sampler = new CountingSampler(TerrainSurfaceSampler.heightmap(context.generator.getHeightmap()));
			var resolver = new IslandDomainResolver(config);
			var request = new IslandDomainResolver.Request(options.seed(), fingerprint, anchor.x(), anchor.z(), sampler,
				CANCELLED, ignored -> {});
			report.addProperty("setupWallNanos", System.nanoTime() - setupStart);
			HydrologyDomainDescriptor descriptor;
			meters.begin(before);
			try {
				descriptor = resolver.resolve(request);
			} finally {
				meters.end(after);
				measured = true;
			}
			report.add("resolve", meters.delta(before, after));
			long verifyStart = System.nanoTime();
			signature = new Signature(sampler.calls, identity(descriptor));
			report.addProperty("verificationWallNanos", System.nanoTime() - verifyStart);
			report.add("signature", JSON.toJsonTree(signature));
			report.addProperty("status", "resolved");
		} catch (RuntimeException | Error | IOException failure) {
			report.addProperty("status", "failed");
			report.addProperty("failure", failure.toString());
			if (sampler != null) report.addProperty("rawSamplerCallsBeforeFailure", sampler.calls);
			if (measured) report.add("resolve", meters.delta(before, after));
			throw failure;
		} finally {
			try {
				if (context != null) {
					long closeStart = System.nanoTime();
					context.close();
					report.addProperty("contextCloseWallNanos", System.nanoTime() - closeStart);
				}
			} finally {
				write(output.resolve(name), report);
			}
		}
		System.out.printf(Locale.ROOT, "STAGE_K_DOMAIN iteration=%d raw_calls=%d wall_ns=%d thread_cpu_ns=%d allocated_bytes=%d descriptor=%s%n",
			iteration, signature.rawSamplerCalls(), after.wall - before.wall, after.cpu - before.cpu,
			after.allocated - before.allocated, signature.descriptor().descriptorSha256());
		return signature;
	}

	private static Anchor findAnchor(Preset preset, long seed, int spacing) {
		GeneratorContext context = context(preset.copy(), seed);
		try {
			var sampler = new CountingSampler(TerrainSurfaceSampler.heightmap(context.generator.getHeightmap()));
			SpawnType spawnType = preset.world().properties.spawnType;
			BlockPos center = spawnType.getSearchCenter(context);
			if (spawnType == SpawnType.USER_SELECTED) {
				var selected = new TerrainSurfaceSampler.Sample();
				sampler.sample(center.getX(), center.getZ(), selected);
				if (!selected.land()) throw new IllegalArgumentException("The selected spawn is not on land");
			}
			BlockPos anchor = PreparationDomains.anchor(center, sampler, spacing, 64, CANCELLED);
			if (anchor == null) throw new IllegalStateException("No land anchor in 64 coarse rings");
			return new Anchor(center.getX(), center.getZ(), anchor.getX(), anchor.getZ(), sampler.calls);
		} finally {
			context.close();
		}
	}

	private static GeneratorContext context(Preset preset, long seed) {
		return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), (int) seed,
			TestContexts.TILE_SIZE, 0, TestContexts.BATCH_COUNT, null);
	}

	static DescriptorIdentity identity(HydrologyDomainDescriptor descriptor) throws IOException {
		long[] land = descriptor.coarseLandMask(), coast = descriptor.coastline(), outlets = descriptor.outletBoundary();
		long content = HydrologyDomainIntegrity.hash(descriptor.seed(), descriptor.presetFingerprint().value(),
			descriptor.algorithmVersion(), descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), descriptor.landBounds(),
			descriptor.samplingBounds(), descriptor.coarseSpacing(), descriptor.refinementSpacing(), descriptor.oceanGuardCells(),
			land, coast, outlets);
		if (content != descriptor.contentHash()) throw new IllegalStateException("Descriptor content hash failed revalidation");
		MessageDigest digest = sha256();
		try (var data = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
			data.writeUTF("stage-k-domain-descriptor-v1");
			data.writeUTF(descriptor.id().value());
			data.writeLong(descriptor.seed());
			data.writeUTF(descriptor.presetFingerprint().value());
			data.writeInt(descriptor.algorithmVersion());
			data.writeInt(descriptor.canonicalAnchorX());
			data.writeInt(descriptor.canonicalAnchorZ());
			bounds(data, descriptor.landBounds());
			bounds(data, descriptor.samplingBounds());
			data.writeInt(descriptor.coarseSpacing());
			data.writeInt(descriptor.refinementSpacing());
			data.writeInt(descriptor.oceanGuardCells());
			longs(data, land);
			longs(data, coast);
			longs(data, outlets);
			data.writeLong(content);
		}
		return new DescriptorIdentity(descriptor.id().value(), Long.toUnsignedString(content, 16), HexFormat.of().formatHex(digest.digest()),
			arrayHash(land), arrayHash(coast), arrayHash(outlets), land.length, coast.length, outlets.length,
			descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), descriptor.landBounds(), descriptor.samplingBounds());
	}

	private static String arrayHash(long[] values) throws IOException {
		MessageDigest digest = sha256();
		try (var data = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
			data.writeUTF("stage-k-domain-long-array-v1");
			longs(data, values);
		}
		return HexFormat.of().formatHex(digest.digest());
	}

	private static void longs(DataOutputStream data, long[] values) throws IOException {
		data.writeInt(values.length);
		for (long value : values) data.writeLong(value);
	}

	private static void bounds(DataOutputStream data, HydrologyBounds bounds) throws IOException {
		data.writeInt(bounds.minX());
		data.writeInt(bounds.minZ());
		data.writeInt(bounds.maxX());
		data.writeInt(bounds.maxZ());
	}

	private static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException impossible) {
			throw new AssertionError(impossible);
		}
	}

	private static Path freshOutput(Path requested) throws IOException {
		Path absolute = requested.toAbsolutePath().normalize();
		if (absolute.getParent() == null) throw new IOException("A fresh task-owned output directory is required");
		return Files.createDirectory(absolute.getParent().toRealPath().resolve(absolute.getFileName())).toRealPath();
	}

	private static void write(Path path, JsonObject report) throws IOException {
		try (var writer = Files.newBufferedWriter(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			JSON.toJson(report, writer);
		}
	}

	static long requiredDelta(String name, long before, long after) {
		if (before < 0 || after < before) throw new IllegalStateException(name + " counter unavailable or decreased: " + before + " -> " + after);
		return after - before;
	}

	record Options(String presetName, Path ownerFile, Path output, int iterations) {
		static Options parse(String[] args) {
			if (args.length != 4 || !List.of("owner", "default").contains(args[0])) throw new IllegalArgumentException(USAGE);
			int iterations = Integer.parseInt(args[3]);
			if (iterations < 2 || (args[0].equals("default") != args[1].equals("-"))) throw new IllegalArgumentException(USAGE);
			return new Options(args[0], args[0].equals("default") ? null : Path.of(args[1]).toAbsolutePath().normalize(),
				Path.of(args[2]), iterations);
		}

		long seed() {
			return presetName.equals("owner") ? 42 : 0;
		}
	}

	private record Anchor(int centerX, int centerZ, int x, int z, long rawSamplerCalls) {
	}

	private record Signature(long rawSamplerCalls, DescriptorIdentity descriptor) {
	}

	record DescriptorIdentity(String domainId, String contentHashHex, String descriptorSha256,
		String coarseLandMaskSha256, String coastlineSha256, String outletBoundarySha256, int coarseLandNodes,
		int coastlineNodes, int outletNodes, int canonicalAnchorX, int canonicalAnchorZ,
		HydrologyBounds landBounds, HydrologyBounds samplingBounds) {
	}

	private static final class CountingSampler implements TerrainSurfaceSampler {
		private final TerrainSurfaceSampler delegate;
		private long calls;

		private CountingSampler(TerrainSurfaceSampler delegate) {
			this.delegate = delegate;
		}

		@Override
		public void sample(int x, int z, Sample sample) {
			this.calls++;
			this.delegate.sample(x, z, sample);
		}
	}

	private static final class Stamp {
		private final long[] gcCount, gcMillis;
		private long wall, cpu, allocated, process;

		private Stamp(int collectors) {
			this.gcCount = new long[collectors];
			this.gcMillis = new long[collectors];
		}
	}

	private static final class Meters implements AutoCloseable {
		private final ThreadMXBean threads;
		private final OperatingSystemMXBean os;
		private final List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();
		private final long threadId = Thread.currentThread().threadId();
		private final boolean cpuEnabledBefore, allocationEnabledBefore;

		private Meters() {
			if (!(ManagementFactory.getThreadMXBean() instanceof ThreadMXBean supported)
				|| !supported.isCurrentThreadCpuTimeSupported() || !supported.isThreadAllocatedMemorySupported()) {
				throw new IllegalStateException("Supported current-thread CPU and allocation counters are required");
			}
			if (!(ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean process)
				|| process.getProcessCpuTime() < 0) throw new IllegalStateException("Supported process CPU counter is required");
			this.threads = supported;
			this.os = process;
			this.cpuEnabledBefore = supported.isThreadCpuTimeEnabled();
			this.allocationEnabledBefore = supported.isThreadAllocatedMemoryEnabled();
			try {
				if (!this.cpuEnabledBefore) supported.setThreadCpuTimeEnabled(true);
				if (!this.allocationEnabledBefore) supported.setThreadAllocatedMemoryEnabled(true);
				if (!supported.isThreadCpuTimeEnabled() || !supported.isThreadAllocatedMemoryEnabled()) {
					throw new IllegalStateException("Required thread counters could not be enabled");
				}
				requiredDelta("thread CPU", 0, supported.getCurrentThreadCpuTime());
				requiredDelta("thread allocated bytes", 0, supported.getThreadAllocatedBytes(this.threadId));
			} catch (RuntimeException | Error failure) {
				close();
				throw failure;
			}
		}

		private void begin(Stamp stamp) {
			gc(stamp);
			stamp.process = this.os.getProcessCpuTime();
			stamp.cpu = this.threads.getCurrentThreadCpuTime();
			stamp.allocated = this.threads.getThreadAllocatedBytes(this.threadId);
			stamp.wall = System.nanoTime();
		}

		private void end(Stamp stamp) {
			stamp.wall = System.nanoTime();
			stamp.allocated = this.threads.getThreadAllocatedBytes(this.threadId);
			stamp.cpu = this.threads.getCurrentThreadCpuTime();
			stamp.process = this.os.getProcessCpuTime();
			gc(stamp);
		}

		private void gc(Stamp stamp) {
			for (int i = 0; i < this.collectors.size(); i++) {
				stamp.gcCount[i] = this.collectors.get(i).getCollectionCount();
				stamp.gcMillis[i] = this.collectors.get(i).getCollectionTime();
			}
		}

		private JsonObject delta(Stamp before, Stamp after) {
			var json = new JsonObject();
			json.addProperty("wallNanos", after.wall - before.wall);
			json.addProperty("currentThreadCpuNanos", requiredDelta("thread CPU", before.cpu, after.cpu));
			json.addProperty("currentThreadAllocatedBytes", requiredDelta("thread allocated bytes", before.allocated, after.allocated));
			json.addProperty("processCpuNanos", requiredDelta("process CPU", before.process, after.process));
			var gc = new JsonArray();
			for (int i = 0; i < this.collectors.size(); i++) {
				var collector = new JsonObject();
				collector.addProperty("name", this.collectors.get(i).getName());
				collector.addProperty("collectionCountDelta", optionalDelta(before.gcCount[i], after.gcCount[i]));
				collector.addProperty("collectionTimeMillisDelta", optionalDelta(before.gcMillis[i], after.gcMillis[i]));
				gc.add(collector);
			}
			json.add("gcCollectors", gc);
			return json;
		}

		private static Long optionalDelta(long before, long after) {
			return before < 0 || after < before ? null : after - before;
		}

		@Override
		public void close() {
			if (!this.allocationEnabledBefore) this.threads.setThreadAllocatedMemoryEnabled(false);
			if (!this.cpuEnabledBefore) this.threads.setThreadCpuTimeEnabled(false);
		}
	}
}
