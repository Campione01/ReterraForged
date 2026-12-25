package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.InputRules;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** Early J4 stop gate. No store/publication or runtime wiring; one fixed reference case per invocation. */
public final class StageJ4IdentityPinProbe {
	private static final String DEFAULT_PIN = "4cc0c906d98167b0c6085157f49927e9dc0e378eaee8b23aea18592f56d0608a";
	private static final String OWNER_PIN = "39a5ad4776b6911fd0d7f1f81331e8263b067090ca49c60121ef324b4a2ce209";
	private static final String DEFAULT_INPUT = "e9cfa411f9f24fc7d9368531593bf286cbc59fde3a85c35d17576ae9a0e46ee5";
	private static final String OWNER_INPUT = "18fe3329bd8e3a8cd73a2e794c46f89f06cc727e1992bc3b3f9cf1c981ce62c4";

	public static void main(String[] args) throws Exception {
		if (args.length != 3 || !List.of("default", "owner").contains(args[0])) {
			throw new IllegalArgumentException("StageJ4IdentityPinProbe <default|owner> <owner-json|-> <fresh-output-directory>");
		}
		Path requested = Path.of(args[2]).toAbsolutePath().normalize();
		Path root = Files.createDirectory(requested.getParent().toRealPath().resolve(requested.getFileName()));
		if (Files.getFileStore(root).getUsableSpace() < 3L << 30) throw new IOException("Below 3 GiB disk floor");
		TestContexts.bootstrapMinecraft();
		boolean owner = args[0].equals("owner");
		Preset preset;
		if (owner) {
			try (var input = Files.newBufferedReader(Path.of(args[1]))) {
				preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(input)).getOrThrow();
			}
		} else preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		int x = owner ? 21760 : 2304, z = owner ? 17920 : 1536;
		long seed = owner ? 42 : 0;
		String pin = owner ? OWNER_PIN : DEFAULT_PIN, oldInput = owner ? OWNER_INPUT : DEFAULT_INPUT;
		int budget = FluvialQuality.BALANCED.nodeBudget();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), (int) seed, 3, 0, 2, null);
		var scheduler = new HydrologyScheduler(new HydrologyScheduler.Config("RTF-J4-pin", 1, 16, 4, 4));
		try {
			var terrain = TerrainSurfaceSampler.heightmap(context.generator.getHeightmap());
			var request = IslandDomainResolver.Request.create(seed, IslandDomainFingerprint.from(preset), x, z, terrain);
			var before = new IslandDomainResolver(IslandDomainResolver.Config.production(budget)).resolve(request);
			var after = new CanonicalLandmassResolver().resolveContaining(request).orElseThrow();
			var domain = new LinkedHashMap<String, Object>();
			domain.put("case", args[0]);
			domain.put("base", "1f03d23");
			domain.put("before", describe(before));
			domain.put("after", describe(after));
			domain.put("removedCoarse", difference(before.coarseLandMask(), after.coarseLandMask()));
			domain.put("addedCoarse", difference(after.coarseLandMask(), before.coarseLandMask()));
			write(root.resolve("domain.json"), domain);
			var a = sample(context, scheduler, before, budget, false);
			String replay = SampledInputFingerprint.of(a.lattice(), a.sampled(), () -> false).value();
			if (!replay.equals(oldInput)) throw new AssertionError("Baseline input replay differs: " + replay + " expected " + oldInput);
			var b = sample(context, scheduler, after, budget, false);
			var c = sample(context, scheduler, after, budget, true);
			var result = new LinkedHashMap<String, Object>();
			result.put("case", args[0]);
			result.put("baseInputVerified", replay);
			result.put("expectedStored", pin);
			result.put("baselineInput", describe(a));
			result.put("graphOnlyInput", describe(b));
			result.put("canonicalInput", describe(c));
			result.put("rules1to3Changes", changes(a, b));
			result.put("rules4to5Changes", changes(b, c));
			result.put("seaOwnershipReasons", seaReasons(c, after, terrain));
			result.put("mode", "diagnostic only; existing editor/runtime entry points are not switched");
			int solverSeed = FluvialInputFingerprint.solverSeed(seed, preset.fluvialErosion().evolutionSeed);
			var threads = new ArrayList<Thread>();
			try {
				java.util.concurrent.ThreadFactory factory = task -> {
					Thread thread = new Thread(task, "RTF-J4-pin-solve");
					thread.setPriority(4);
					threads.add(thread);
					return thread;
				};
				var graphSolved = HydrologySolver.solve(SolveBackends.input(b.lattice(), b.sampled(), preset.fluvialErosion(), solverSeed,
					16, SolveControl.NONE, factory));
				result.put("graphOnlyStored", graphSolved.contentHash);
				result.put("graphOnlyExcludedNodes", graphSolved.excludedNodes);
				result.put("graphOnlyOutputOwnership", outputOwnership(b, graphSolved.stored, after, terrain));
				var input = SolveBackends.input(c.lattice(), c.sampled(), preset.fluvialErosion(), solverSeed, 16, SolveControl.NONE, task -> {
					Thread thread = new Thread(task, "RTF-J4-pin-solve");
					thread.setPriority(4);
					threads.add(thread);
					return thread;
				});
				var solved = HydrologySolver.solve(input);
				result.put("actualStored", solved.contentHash);
				result.put("excludedNodes", solved.excludedNodes);
				result.put("canonicalOutputOwnership", outputOwnership(c, solved.stored, after, terrain));
				result.put("empty", solved.empty);
				result.put("pinMatches", pin.equals(solved.contentHash));
				write(root.resolve("result.json"), result);
				System.out.printf("J4_PIN %s expected=%s actual=%s excluded=%d match=%s%n", args[0], pin, solved.contentHash,
					solved.excludedNodes, pin.equals(solved.contentHash));
				if (!pin.equals(solved.contentHash)) throw new AssertionError("J4_PIN_STOP: fixed stored form moved; inspect rule-by-rule input evidence");
			} finally {
				for (Thread thread : threads) thread.join();
			}
		} finally {
			try { scheduler.closeAndAwait(); } finally { context.close(); }
		}
	}

	private static LatticeSampler.SampledLattice sample(GeneratorContext context, HydrologyScheduler scheduler,
		HydrologyDomainDescriptor descriptor, int budget, boolean canonical) throws Exception {
		var lattice = PreparationLattice.plan(descriptor.samplingBounds(), descriptor.canonicalAnchorX(), descriptor.canonicalAnchorZ(), budget);
		if (!lattice.enclosed()) throw new AssertionError("The fixed reference became a cut");
		LatticeSampler.GrowthPreflight preflight = (old, next, reclaimable, added) -> {
			if (FluvialPreparationService.requiredHeap(next.nodes()) > Runtime.getRuntime().maxMemory()) {
				throw new IllegalStateException("Diagnostic lattice exceeds the declared heap");
			}
		};
		return canonical ? LatticeSampler.sampleCanonicalGrowing(context, lattice, descriptor, scheduler, () -> false, ignored -> {}, budget, preflight)
			: LatticeSampler.sampleGrowing(context, lattice, descriptor.coarseLandMask(), descriptor.coarseSpacing(), descriptor.canonicalAnchorX(),
				descriptor.canonicalAnchorZ(), scheduler, () -> false, ignored -> {}, ignored -> false, budget, preflight);
	}

	private static Map<String, Object> describe(HydrologyDomainDescriptor d) {
		return Map.of("id", d.id().value(), "content", Long.toUnsignedString(d.contentHash(), 16), "canonicalX", d.canonicalAnchorX(),
			"canonicalZ", d.canonicalAnchorZ(), "coarseNodes", d.coarseLandMask().length, "landBounds", d.landBounds(),
			"samplingBounds", d.samplingBounds(), "algorithmVersion", d.algorithmVersion());
	}

	private static Map<String, Object> describe(LatticeSampler.SampledLattice sample) throws Exception {
		var a = sample.sampled();
		return Map.of("lattice", sample.lattice(), "growthSteps", sample.growthSteps(), "landNodes", a.landNodes(),
			"sampledHash", SampledInputFingerprint.of(sample.lattice(), a, () -> false).value(), "elevation", hash(a.baseElevation()),
			"kinds", hash(a.nodeKind()), "owned", hash(a.owned()), "erodibility", hash(a.erodibility()), "rain", hash(a.rain()));
	}

	private static long[] difference(long[] a, long[] b) {
		return Arrays.stream(a).filter(n -> Arrays.binarySearch(b, n) < 0).toArray();
	}

	private static Map<String, Object> changes(LatticeSampler.SampledLattice before, LatticeSampler.SampledLattice after) {
		var old = before.lattice();
		var next = after.lattice();
		long matched = 0, heights = 0, kinds = 0, owned = 0, rock = 0, rain = 0;
		var examples = new ArrayList<Map<String, Integer>>();
		for (int j = 0; j < next.height(); j++) {
			int z = next.blockZ(j);
			long row = (long) z - old.originZ();
			if (row < 0 || row % old.spacing() != 0 || row / old.spacing() >= old.height()) continue;
			for (int i = 0; i < next.width(); i++) {
				int x = next.blockX(i);
				long col = (long) x - old.originX();
				if (col < 0 || col % old.spacing() != 0 || col / old.spacing() >= old.width()) continue;
				int a = (int) (row / old.spacing()) * old.width() + (int) (col / old.spacing()), b = j * next.width() + i;
				var left = before.sampled(); var right = after.sampled();
				matched++;
				heights += raw(left.baseElevation()[a]) != raw(right.baseElevation()[b]) ? 1 : 0;
				rock += raw(left.erodibility()[a]) != raw(right.erodibility()[b]) ? 1 : 0;
				rain += raw(left.rain()[a]) != raw(right.rain()[b]) ? 1 : 0;
				if (left.nodeKind()[a] != right.nodeKind()[b]) {
					kinds++;
					if (examples.size() < 24) examples.add(Map.of("x", x, "z", z, "beforeKind", (int) left.nodeKind()[a], "afterKind", (int) right.nodeKind()[b]));
				}
				owned += left.owned()[a] != right.owned()[b] ? 1 : 0;
			}
		}
		return Map.of("sameLattice", old.equals(next), "commonCoordinates", matched, "heightChanges", heights, "kindChanges", kinds,
			"ownedChanges", owned, "erodibilityChanges", rock, "rainChanges", rain, "kindExamples", examples);
	}

	private static Map<String, Integer> seaReasons(LatticeSampler.SampledLattice sample, HydrologyDomainDescriptor descriptor,
		TerrainSurfaceSampler terrain) {
		var lattice = sample.lattice(); var data = sample.sampled();
		byte[] rawRing = InputRules.ownership(data.nodeKind(), lattice.width(), lattice.height(), NodeKindBuilder.ringNodes(lattice.spacing()));
		var geometry = new LandmassOwnership(descriptor, terrain, () -> false);
		int other = 0, far = 0;
		for (int n = 0; n < rawRing.length; n++) {
			if (rawRing[n] == 0 || data.owned()[n] != 0 || data.nodeKind()[n] != HydrologyInput.OCEAN) continue;
			int x = lattice.blockX(n % lattice.width()), z = lattice.blockZ(n / lattice.width());
			if (geometry.siteRegionOwns(x, z)) far++; else other++;
		}
		return Map.of("clearedByOtherNearestCoarse", other, "clearedBy768Limit", far);
	}

	private static Map<String, Object> outputOwnership(LatticeSampler.SampledLattice sample, StoredForm stored,
		HydrologyDomainDescriptor descriptor, TerrainSurfaceSampler terrain) {
		var lattice = sample.lattice(); var data = sample.sampled();
		var geometry = new LandmassOwnership(descriptor, terrain, () -> false);
		int lost = 0, outside = 0, stillNearest = 0;
		var examples = new ArrayList<Map<String, Object>>();
		for (int n = 0; n < data.owned().length; n++) {
			if (data.nodeKind()[n] != HydrologyInput.LAND || data.owned()[n] == 0) continue;
			int i = n % lattice.width(), j = n / lattice.width();
			var tile = stored.tiles[(j / StoredForm.TILE) * stored.header.tilesX + i / StoredForm.TILE];
			int flags = tile == null ? 0 : tile.flags[(j % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE
				+ i % StoredForm.TILE + StoredForm.APRON_LO] & 255;
			if ((flags & StoredForm.OUTSIDE) != 0) outside++;
			if ((flags & StoredForm.OWNED) != 0) continue;
			lost++;
			int x = lattice.blockX(i), z = lattice.blockZ(j);
			boolean belongs = geometry.siteRegionOwns(x, z);
			if (belongs) stillNearest++;
			if (examples.size() < 24) examples.add(Map.of("x", x, "z", z, "outputFlags", flags, "nearestStillThisDomain", belongs));
		}
		return Map.of("inputLandWithoutOutputOwned", lost, "inputLandWithOutputOutside", outside,
			"lostOwnedStillNearestThisDomain", stillNearest, "examples", examples);
	}

	private static int raw(float x) { return Float.floatToRawIntBits(x); }
	private static String hash(float[] values) throws Exception {
		var digest = MessageDigest.getInstance("SHA-256");
		var buffer = ByteBuffer.allocate(65536);
		buffer.putInt(values.length);
		for (float value : values) {
			if (buffer.remaining() < 4) { digest.update(buffer.array(), 0, buffer.position()); buffer.clear(); }
			buffer.putInt(raw(value));
		}
		digest.update(buffer.array(), 0, buffer.position());
		return HexFormat.of().formatHex(digest.digest());
	}
	private static String hash(byte[] values) throws Exception {
		var digest = MessageDigest.getInstance("SHA-256");
		digest.update(ByteBuffer.allocate(4).putInt(values.length).array());
		digest.update(values);
		return HexFormat.of().formatHex(digest.digest());
	}
	private static void write(Path path, Object value) throws IOException {
		try (var writer = Files.newBufferedWriter(path, StandardOpenOption.CREATE_NEW)) {
			new GsonBuilder().setPrettyPrinting().create().toJson(value, writer);
		}
	}
}
