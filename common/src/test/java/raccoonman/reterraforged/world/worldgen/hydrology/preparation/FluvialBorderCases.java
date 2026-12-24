package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.InputRules;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Manual Stage G experiment. Samples the production terrain, but never changes the published prepare path. */
public final class FluvialBorderCases {
	private static final int WORKERS = 16;
	private static final int RANGE = 2048;
	private static final int FINE = 4;
	private static final BooleanSupplier RUNNING = () -> false;
	private static final int WATER = 0x223A52;
	private static final int LAND = 0xD8C8AA;
	private static final int CONNECTED = 0x73A887;
	private static final int OWNED_LAND = 0x2B8550;
	private static final int OWNED_WATER = 0x74B6CC;
	private static final Color ORANGE = new Color(0xFFCD6D);

	private FluvialBorderCases() {
	}

	public static void main(String[] args) throws IOException {
		if (args.length == 3 && "--compare".equals(args[1])) {
			compare(Path.of(args[0]), Path.of(args[2]));
			return;
		}
		if (args.length == 2 && "--repeats".equals(args[1])) {
			countRepeats(Path.of(args[0]));
			return;
		}
		if (args.length != 3) throw new IllegalArgumentException(
			"Usage: FluvialBorderCases <owner.json> (<fresh-picture-dir> <scratch-dir> | --compare <new-csv> | --repeats)");
		var pictures = Files.createDirectory(Path.of(args[1]));
		var scratch = Path.of(args[2]).toRealPath();
		checkSpace(scratch);
		TestContexts.bootstrapMinecraft();
		Preset owner;
		try (var reader = Files.newBufferedReader(Path.of(args[0]))) {
			owner = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
		}
		run("default-48", Presets.makeRTFDefault(), 48, -384, 400, pictures, scratch);
		run("owner-4", owner, 4, -5760, -23544, pictures, scratch);
	}

	private static void countRepeats(Path ownerFile) throws IOException {
		TestContexts.bootstrapMinecraft();
		Preset owner;
		try (var reader = Files.newBufferedReader(ownerFile)) {
			owner = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
		}
		countRepeats("owner", owner, 42, FluvialQuality.BALANCED);
		countRepeats("owner", owner, 42, FluvialQuality.DETAILED);
		countRepeats("default", Presets.makeRTFDefault(), 0, FluvialQuality.DETAILED);
	}

	private static void countRepeats(String name, Preset preset, int seed, FluvialQuality quality) throws IOException {
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = quality;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed, 3, 0, 2, null);
		try {
			var heightmap = context.generator.getHeightmap();
			var actual = TerrainSurfaceSampler.heightmap(heightmap);
			var walker = StackWalker.getInstance();
			var all = new LongOpenHashSet();
			var window = new LongOpenHashSet();
			long[] calls = new long[3];
			TerrainSurfaceSampler observed = (x, z, result) -> {
				long point = HydrologyDomainDescriptor.pack(x, z);
				boolean repeated = !all.add(point);
				calls[0]++;
				boolean inWindow = walker.walk(stack -> stack.anyMatch(frame -> frame.getClassName().equals(IslandDomainResolver.class.getName())
					&& frame.getMethodName().equals("classifyLocalConnection")));
				if (inWindow) {
					calls[1]++;
					window.add(point);
					if (repeated) calls[2]++;
				}
				actual.sample(x, z, result);
			};
			int budget = quality.nodeBudget();
			var config = IslandDomainResolver.Config.production(budget);
			var origin = preset.world().properties.spawnType.getSearchCenter(context);
			var anchor = PreparationDomains.anchor(origin, actual, config.coarseSpacing(), 64, RUNNING);
			var domains = PreparationDomains.discover(heightmap, observed, anchor, seed, IslandDomainFingerprint.from(preset),
				config, budget, preset.fluvialErosion().effectiveMaximumComputedIslands(preset.world().continent.continentType), RUNNING);
			System.out.printf("REPEATS %s %d %s resolver_calls=%d resolver_unique=%d local_calls=%d local_unique=%d local_already_seen=%d%n",
				name, seed, quality, calls[0], all.size(), calls[1], window.size(), calls[2]);
			for (var domain : domains) {
				var lattice = domain.plan(budget);
				long total = 0, onGround = 0, earlierResolverOnly = 0;
				for (int z = lattice.originZ(); z <= lattice.maxZ(); z += 64) {
					for (int x = lattice.originX(); x <= lattice.maxX(); x += 64) {
						total++;
						if ((x - lattice.originX()) % lattice.spacing() == 0 && (z - lattice.originZ()) % lattice.spacing() == 0) {
							onGround++;
						} else if (all.contains(HydrologyDomainDescriptor.pack(x, z))) {
							earlierResolverOnly++;
						}
					}
				}
				System.out.printf("DRIVER_REPEATS %s %d %s lattice=%d ground=%d driver_calls=%d on_ground=%d resolver_only=%d%n",
					name, seed, quality, lattice.spacing(), lattice.nodes(), total, onGround, earlierResolverOnly);
			}
		} finally {
			context.close();
		}
	}

	private static void compare(Path ownerFile, Path csv) throws IOException {
		checkSpace(csv.toAbsolutePath().getParent());
		TestContexts.bootstrapMinecraft();
		Preset owner;
		try (var reader = Files.newBufferedReader(ownerFile)) {
			owner = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
		}
		try (var writer = Files.newBufferedWriter(csv, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
			var scheduler = new HydrologyScheduler(new HydrologyScheduler.Config("BorderControl", 1, WORKERS, 4, 4))) {
			writer.write("preset,seed,variant,status,land,removed_land,solver_excluded,stored_hash,identical_input");
			writer.newLine();
			for (boolean personal : new boolean[] {false, true}) {
				String name = personal ? "owner" : "default";
				Preset preset = personal ? owner : Presets.makeRTFDefault();
				preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
				preset.fluvialErosion().quality = FluvialQuality.DRAFT;
				var noises = TestContexts.noise(preset);
				for (int seed = 0; seed < 50; seed++) {
					checkSpace(csv.toAbsolutePath().getParent());
					var context = GeneratorContext.makeUncached(preset, noises, seed, 3, 0, 2, null);
					try {
						var heightmap = context.generator.getHeightmap();
						int budget = FluvialQuality.DRAFT.nodeBudget();
						var config = IslandDomainResolver.Config.production(budget);
						var sampler = TerrainSurfaceSampler.heightmap(heightmap);
						var origin = preset.world().properties.spawnType.getSearchCenter(context);
						var anchor = PreparationDomains.anchor(origin, sampler, config.coarseSpacing(), 64, RUNNING);
						var domain = PreparationDomains.discover(heightmap, sampler, anchor, seed, IslandDomainFingerprint.from(preset),
							config, budget, 1, RUNNING).getFirst();
						var grid = domain.plan(budget);
						if (!grid.enclosed()) throw new AssertionError("Baseline census plan drift " + name + " " + seed);
						boolean refused = seed == (personal ? 4 : 48);
						LatticeSampler.Sampled ground;
						if (refused) {
							var cut = asCut(grid);
							var drivers = LatticeSampler.sample(context, cut, domain.coarseLand(), domain.coarseSpacing(), domain.anchorX(), domain.anchorZ(),
								scheduler, RUNNING, ignored -> {}, ignored -> false);
							var all = sample(grid, heightmap, scheduler, null);
							var connected = productionFlood(all, domain);
							if (!connected.touchesBorder()) throw new AssertionError("Known case no longer reaches border");
							byte[] kinds = InputRules.nodeKinds(drivers.baseElevation(), connected.seen(), drivers.seaLevel());
							for (int i = 0; i < kinds.length; i++) {
								if (all.land()[i] != 0 && connected.seen()[i] == 0) kinds[i] = HydrologyInput.OUTSIDE;
							}
							ground = new LatticeSampler.Sampled(drivers.baseElevation(), kinds, new byte[kinds.length], drivers.erodibility(),
								drivers.rain(), drivers.riverContinents(), connected.count(), drivers.seaLevel(), drivers.unitsPerNormalized());
						} else {
							ground = LatticeSampler.sample(context, grid, domain.coarseLand(), domain.coarseSpacing(), domain.anchorX(), domain.anchorZ(),
								scheduler, RUNNING, ignored -> {}, ignored -> false);
						}
						byte[] land = new byte[grid.nodes()];
						for (int i = 0; i < land.length; i++) if (ground.nodeKind()[i] == HydrologyInput.LAND) land[i] = 1;
						var mask = new Mask(grid, land);
						int solverSeed = FluvialInputFingerprint.solverSeed(seed, preset.fluvialErosion().evolutionSeed);
						var first = refused ? Comparison.refusal(ground.landNodes(), 0) : runComparison(grid, ground, preset, solverSeed, 0);
						if (!refused && !first.status().equals("READY")) throw new AssertionError("Previously READY baseline changed: " + name + seed);
						writeComparison(writer, name, seed, "baseline", first, false);
						var cardinal = flood(mask, seeds(grid, domain, true), 1, false, null, 0);
						var oneCell = collar(mask, domain);
						var limited = productionFlood(oneCell, domain);
						var four = compareVariant(grid, ground, cardinal, first, refused, preset, solverSeed);
						var narrow = compareVariant(grid, ground, limited, first, refused, preset, solverSeed);
						writeComparison(writer, name, seed, "4-neighbour", four, four == first);
						writeComparison(writer, name, seed, "1-coarse-cell-collar", narrow, narrow == first);
						writer.flush();
					} finally {
						context.close();
					}
					if ((seed + 1) % 5 == 0) System.out.printf("COMPARE %s completed %d/50%n", name, seed + 1);
				}
			}
		}
	}

	private static Mask collar(Mask mask, PreparationDomains.Domain domain) {
		int spacing = domain.coarseSpacing();
		var grown = new LongOpenHashSet();
		for (long coarse : domain.coarseLand()) {
			int x = HydrologyDomainDescriptor.unpackX(coarse), z = HydrologyDomainDescriptor.unpackZ(coarse);
			for (int dz = -1; dz <= 1; dz++) {
				for (int dx = -1; dx <= 1; dx++) grown.add(HydrologyDomainDescriptor.pack(x + dx, z + dz));
			}
		}
		byte[] land = mask.land().clone();
		var g = mask.grid();
		for (int j = 0, n = 0; j < g.height(); j++) {
			int z = Math.floorDiv(g.blockZ(j) + spacing / 2, spacing);
			for (int i = 0; i < g.width(); i++, n++) {
				int x = Math.floorDiv(g.blockX(i) + spacing / 2, spacing);
				if (land[n] != 0 && !grown.contains(HydrologyDomainDescriptor.pack(x, z))) land[n] = 0;
			}
		}
		return new Mask(g, land);
	}

	private static Comparison compareVariant(PreparationLattice grid, LatticeSampler.Sampled ground, Flood found, Comparison baseline,
		boolean baselineRefused, Preset preset, int seed) {
		int removed = ground.landNodes() - found.count();
		if (found.touchesBorder()) return Comparison.refusal(found.count(), removed);
		if (!baselineRefused && removed == 0) return baseline;
		byte[] kind = ground.nodeKind().clone();
		for (int n = 0; n < kind.length; n++) {
			if (kind[n] == HydrologyInput.LAND && found.seen()[n] == 0) kind[n] = HydrologyInput.OUTSIDE;
		}
		var modified = new LatticeSampler.Sampled(ground.baseElevation(), kind,
			InputRules.ownership(kind, grid.width(), grid.height(), InputRules.OWN_RING), ground.erodibility(),
			ground.rain(), ground.riverContinents(), found.count(), ground.seaLevel(), ground.unitsPerNormalized());
		return runComparison(grid, modified, preset, seed, removed);
	}

	private static Comparison runComparison(PreparationLattice grid, LatticeSampler.Sampled sampled, Preset preset, int seed, int removed) {
		var result = SolveBackends.cpu(WORKERS).solve().apply(SolveBackends.input(grid, sampled, preset.fluvialErosion(), seed, WORKERS,
			SolveControl.NONE, Thread.ofPlatform().daemon().priority(4).name("BorderVariant-", 0).factory()));
		return new Comparison(result.empty ? "NO_COASTAL_BASIN" : result.excludedNodes == 0 ? "READY" : "LAND_EXCLUDED",
			sampled.landNodes(), removed, Integer.toString(result.excludedNodes), result.empty ? "" : result.contentHash);
	}

	private static void writeComparison(java.io.BufferedWriter out, String name, int seed, String variant, Comparison c, boolean unchanged) throws IOException {
		out.write(String.join(",", name, Integer.toString(seed), variant, c.status(), Integer.toString(c.land()),
			Integer.toString(c.removed()), c.excluded(), c.hash(), Boolean.toString(unchanged)));
		out.newLine();
	}

	private record Comparison(String status, int land, int removed, String excluded, String hash) {
		static Comparison refusal(int land, int removed) { return new Comparison("ISLAND_NOT_ENCLOSED", land, removed, "", ""); }
	}

	private static void run(String name, Preset preset, int seed, int bx, int bz, Path pictures, Path scratch) throws IOException {
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		var noises = TestContexts.noise(preset);
		var request = new FluvialPreparationRequest(preset, noises, seed);
		int budget = FluvialQuality.DRAFT.nodeBudget();
		var config = IslandDomainResolver.Config.production(budget);
		checkSpace(scratch);
		try {
			new FluvialPreparationService(scratch.resolve(name + "-refuse"), WORKERS).prepare(request, RUNNING, ignored -> {});
			throw new AssertionError("The original service should refuse " + name);
		} catch (IOException expected) {
			var refusal = FluvialPreparationRefusedException.find(expected);
			if (refusal == null || refusal.kind() != FluvialPreparationRefusedException.Kind.ISLAND_NOT_ENCLOSED
				|| !new FluvialPreparationRefusedException.Border(bx, bz).equals(refusal.border())) throw expected;
		}

		var context = GeneratorContext.makeUncached(preset, noises, seed, 3, 0, 2, null);
		try (var scheduler = new HydrologyScheduler(new HydrologyScheduler.Config("BorderCase", 1, WORKERS, 4, 4))) {
			var heightmap = context.generator.getHeightmap();
			var sampler = TerrainSurfaceSampler.heightmap(heightmap);
			var center = preset.world().properties.spawnType.getSearchCenter(context);
			var anchor = PreparationDomains.anchor(center, sampler, config.coarseSpacing(), 64, RUNNING);
			if (anchor == null) throw new AssertionError("No anchor for " + name);
			var seen = new LongOpenHashSet();
			var seenLand = new LongOpenHashSet();
			var domains = PreparationDomains.discover(heightmap, (x, z, output) -> {
				sampler.sample(x, z, output);
				long key = HydrologyDomainDescriptor.pack(x, z);
				seen.add(key);
				if (output.land()) seenLand.add(key);
			}, anchor, seed, IslandDomainFingerprint.from(preset), config, budget,
				preset.fluvialErosion().effectiveMaximumComputedIslands(preset.world().continent.continentType), RUNNING);
			if (domains.size() != 1) throw new AssertionError("Expected one island for " + name);
			var domain = domains.getFirst();
			var original = domain.plan(budget);
			if (!original.enclosed()) throw new AssertionError("Original case is not planned as enclosed");
			var originalMask = sample(original, heightmap, scheduler, null);
			var reached = productionFlood(originalMask, domain);
			if (reached.count() == 0 || !reached.has(bx, bz) || !onBorder(original, bx, bz)) {
				throw new AssertionError("Unreproduced refusal contact: " + name);
			}
			int side = bx == original.originX() ? -1 : bx == original.maxX() ? 1 : 0;
			if (side == 0) throw new AssertionError("Expected west or east contact, got " + bx + ", " + bz);
			var contacts = borderRuns(name, originalMask, reached);
			System.out.printf(Locale.ROOT, "CASE %s center=%d,%d anchor=%d,%d box=%d,%d..%d,%d spacing=%d coarse=%d contact=%d,%d resolverContact=%s%n",
				name, center.getX(), center.getZ(), anchor.getX(), anchor.getZ(), original.originX(), original.originZ(),
				original.maxX(), original.maxZ(), original.spacing(), domain.coarseLand().length, bx, bz,
				seen.contains(HydrologyDomainDescriptor.pack(bx, bz)));
			report(name, "refuse", original, reached.count(), null, null, "ISLAND_NOT_ENCLOSED");

			var extended = growGrid(original, side == -1 ? RANGE : 0, 0, side == 1 ? RANGE : 0, 0);
			var overview = sample(extended, heightmap, scheduler, originalMask);
			draw(pictures.resolve(name + "-overview.png"), name + " / DRAFT lattice", overview,
				productionFlood(overview, domain), original, domain, bx, bz, null, null);

			var fine = sample(new PreparationLattice(bx - RANGE, bz - RANGE, FINE, 1024, 1024, true), heightmap, scheduler, null);
			var route = bridgeRoute(originalMask, domain, bx, bz);
			var bridge = sample(route.grid(), heightmap, scheduler, fine);
			var bridgeSeeds = seeds(bridge.grid(), domain, true);
			var bridgeReach = flood(bridge, bridgeSeeds, 1, true, null, 0);
			var zoomReach = new byte[fine.grid().nodes()];
			for (int j = 0; j < fine.grid().height(); j++) {
				for (int i = 0; i < fine.grid().width(); i++) {
					if (bridgeReach.has(fine.grid().blockX(i), fine.grid().blockZ(j))) zoomReach[j * fine.grid().width() + i] = 1;
				}
			}
			boolean routeFitsContact = bridge.grid().equals(fine.grid());
			draw(pictures.resolve(name + "-contact-4bpp.png"), name + " / contact at 4 blocks per pixel",
				fine, new Flood(fine, zoomReach, 0, new boolean[4]), original, domain, bx, bz, null, routeFitsContact ? route : null);
			if (!routeFitsContact) {
				draw(pictures.resolve(name + "-bridge-4bpp.png"), name + " / DRAFT connection traced on 4-block samples",
					bridge, bridgeReach, original, domain, bx, bz, null, route);
			}
			measureNeck(name, bridge, bridgeSeeds, bx, bz, bridgeReach, domain, original, seen, seenLand);
			measureExterior(name, original, reached, bx, side, RANGE, heightmap, scheduler);

			int solverSeed = FluvialInputFingerprint.solverSeed(seed, preset.fluvialErosion().evolutionSeed);
			var cut = asCut(original);
			var cutResult = solve(name, "cut", cut, preset, request, context, domain, solverSeed, scheduler, scratch);
			draw(pictures.resolve(name + "-cut.png"), name + " / simulated cut", originalMask, reached,
				original, domain, bx, bz, cutResult, null);

			var widened = originalMask;
			var connected = reached;
			int[] extension = new int[4];
			int rounds = 0;
			boolean capped = false;
			while (connected.touchesBorder()) {
				int[] attempted = extension.clone();
				for (int k = 0; k < attempted.length; k++) {
					if (connected.border()[k]) attempted[k] += 2 * config.coarseSpacing();
				}
				var next = growGrid(original, attempted[0], attempted[1], attempted[2], attempted[3]);
				if (next.nodes() > budget) {
					capped = true;
					System.out.printf("GROW_LIMIT %s next=%d budget=%d%n", name, next.nodes(), budget);
					break;
				}
				extension = attempted;
				widened = sample(next, heightmap, scheduler, widened);
				connected = productionFlood(widened, domain);
				rounds++;
			}
			var grown = capped ? asCut(widened.grid()) : widened.grid();
			System.out.printf("GROW %s rounds=%d sides_requested=%s enclosed=%s%n", name, rounds, Arrays.toString(extension), grown.enclosed());
			int further = side < 0 ? original.originX() - grown.originX() : grown.maxX() - original.maxX();
			if (further > RANGE && grown.enclosed()) {
				measureExterior(name, original, reached, bx, side, further + RANGE, heightmap, scheduler);
			}
			var growResult = solve(name, "grow", grown, preset, request, context, domain, solverSeed, scheduler, scratch);
			draw(pictures.resolve(name + "-grow.png"), name + " / simulated grow" + (capped ? " (budget cut)" : ""),
				widened, connected, original, domain, bx, bz, growResult, null);
			if (contacts == 0) throw new AssertionError("No connected border nodes in " + name);
		} finally {
			context.close();
		}
	}

	private static PreparedOwnership solve(String name, String remedy, PreparationLattice grid, Preset preset, FluvialPreparationRequest request,
		GeneratorContext context, PreparationDomains.Domain domain, int seed, HydrologyScheduler scheduler, Path scratch) throws IOException {
		checkSpace(scratch);
		var sampled = LatticeSampler.sample(context, grid, domain.coarseLand(), domain.coarseSpacing(), domain.anchorX(), domain.anchorZ(),
			scheduler, RUNNING, ignored -> {}, ignored -> false);
		var backend = SolveBackends.cpu(WORKERS);
		var result = backend.solve().apply(SolveBackends.input(grid, sampled, preset.fluvialErosion(), seed, WORKERS,
			SolveControl.NONE, Thread.ofPlatform().daemon().priority(4).name("BorderSolve-", 0).factory()));
		if (result.empty) {
			report(name, remedy, grid, sampled.landNodes(), 0, result.excludedNodes, "NO_COASTAL_BASIN");
			return null;
		}
		var ownership = PreparedOwnership.of(grid, result.stored, RUNNING);
		if (grid.enclosed() && result.excludedNodes != 0) {
			report(name, remedy, grid, sampled.landNodes(), ownership.nodes(), result.excludedNodes, "LAND_EXCLUDED");
			return ownership;
		}
		// Write, verify and publish the experimental result only inside its separate scratch store.
		var store = new HydrologyArtifactStore(scratch.resolve(name + "-" + remedy), ArtifactLimits.PREVIEW,
			HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		var artifacts = store.createStaging();
		var provenance = SampledInputFingerprint.of(grid, sampled, RUNNING);
		var files = StoredFormWriter.write(artifacts, request.worldSeed(), request.inputFingerprint(), request.settingsFingerprint(),
			domain.id(), sampled.unitsPerNormalized(), provenance, result, scheduler, RUNNING);
		var base = new Cell();
		StoredFormWriter.verify(artifacts, files, result, (x, z) -> {
			context.generator.getHeightmap().applyTerrain(base.reset(), (float) x, (float) z);
			return base.height * sampled.unitsPerNormalized();
		}, RUNNING, domain.id(), sampled.unitsPerNormalized(), provenance);
		var b = ownership.bounds();
		var entry = new WorldFluvialManifest.IslandEntryV3(0, domain.id(), files.raster().fingerprint(), files.vectors().fingerprint(),
			files.storedFormHash(), grid.originX(), grid.originZ(), grid.width(), grid.height(), grid.spacing(),
			b.minX(), b.minZ(), b.maxX(), b.maxZ(), grid.enclosed(), sampled.riverContinents());
		var manifest = WorldFluvialManifest.V3.create(request.worldSeed(), request.inputFingerprint(), request.settingsFingerprint(),
			new WorldFluvialManifest.IslandEntryV3[] {entry});
		var serializer = new WorldFluvialManifestSerializer.V3(manifest.key(), request.worldSeed(), request.inputFingerprint(), request.settingsFingerprint());
		artifacts.write(manifest.key(), manifest, serializer, CompressionCodec.DEFLATE);
		var verified = artifacts.readRequired(manifest.key(), serializer);
		if (verified.contentHash() != manifest.contentHash() || !Arrays.equals(verified.islands(), manifest.islands())) {
			throw new IOException("Trial manifest differs after read-back");
		}
		store.publishVerified(artifacts, List.of(files.raster(), files.vectors()), manifest.key());
		report(name, remedy, grid, sampled.landNodes(), ownership.nodes(), result.excludedNodes, "READY_SCRATCH");
		return ownership;
	}

	private static void report(String name, String remedy, PreparationLattice grid, int land, Integer owned, Integer excluded, String status) {
		System.out.printf("TRIAL %s %s spacing=%d width=%d height=%d enclosed=%s land=%d owned=%s excluded=%s nodes=%d heap_bytes=%d status=%s%n",
			name, remedy, grid.spacing(), grid.width(), grid.height(), grid.enclosed(), land,
			owned == null ? "NA" : owned, excluded == null ? "NA" : excluded, grid.nodes(),
			FluvialPreparationService.requiredHeap(grid.nodes()), status);
	}

	private static PreparationLattice asCut(PreparationLattice l) {
		return new PreparationLattice(l.originX(), l.originZ(), l.spacing(), l.width(), l.height(), false);
	}

	private static PreparationLattice growGrid(PreparationLattice l, int west, int north, int east, int south) {
		int s = l.spacing();
		int w = Math.ceilDiv(west, s), n = Math.ceilDiv(north, s);
		return new PreparationLattice(l.originX() - w * s, l.originZ() - n * s, s,
			l.width() + w + Math.ceilDiv(east, s), l.height() + n + Math.ceilDiv(south, s), true);
	}

	private static Mask sample(PreparationLattice grid, Heightmap heightmap, HydrologyScheduler scheduler, Mask previous) {
		var land = new byte[grid.nodes()];
		scheduler.forBands(grid.height(), 8, RUNNING, (from, to) -> {
			try (var resource = Cell.getResource()) {
				var cell = resource.get();
				for (int j = from; j < to; j++) {
					int z = grid.blockZ(j);
					for (int i = 0; i < grid.width(); i++) {
						int x = grid.blockX(i);
						int n = j * grid.width() + i;
						if (previous != null && previous.contains(x, z)) {
							land[n] = previous.land()[previous.index(x, z)];
						} else {
							heightmap.applyTerrain(cell.reset(), x, z);
							if (cell.continentEdge > heightmap.controlPoints().shallowOcean && cell.height > heightmap.levels().water) land[n] = 1;
						}
					}
				}
			}
		});
		return new Mask(grid, land);
	}

	private static int[] seeds(PreparationLattice grid, PreparationDomains.Domain domain, boolean coarse) {
		if (!coarse) {
			return new int[] {nearest(grid, domain.anchorX(), domain.anchorZ())};
		}
		return Arrays.stream(domain.coarseLand()).mapToInt(key -> nearest(grid,
			HydrologyDomainDescriptor.unpackX(key) * domain.coarseSpacing(),
			HydrologyDomainDescriptor.unpackZ(key) * domain.coarseSpacing())).filter(n -> n >= 0).toArray();
	}

	private static int nearest(PreparationLattice grid, int x, int z) {
		int s = grid.spacing();
		int i = Math.floorDiv(x - grid.originX() + s / 2, s), j = Math.floorDiv(z - grid.originZ() + s / 2, s);
		return i < 0 || i >= grid.width() || j < 0 || j >= grid.height() ? -1 : j * grid.width() + i;
	}

	/** Follow a shortest route on the actual failed lattice, to locate the coarse island outside a cropped contact view. */
	private static BridgeRoute bridgeRoute(Mask original, PreparationDomains.Domain domain, int bx, int bz) {
		var grid = original.grid();
		int[] starts = seeds(grid, domain, true);
		boolean[] targets = new boolean[grid.nodes()];
		for (int n : starts) targets[n] = true;
		int[] prev = new int[grid.nodes()];
		Arrays.fill(prev, -1);
		int[] queue = new int[grid.nodes()];
		int origin = original.index(bx, bz);
		queue[0] = origin;
		prev[origin] = origin;
		int end = 1;
		for (int head = 0; head < end; head++) {
			int n = queue[head], i = n % grid.width(), j = n / grid.width();
			if (targets[n]) {
				int minX = bx - RANGE, minZ = bz - RANGE, maxX = bx + RANGE - FINE, maxZ = bz + RANGE - FINE;
				int length = 1;
				for (int at = n; at != origin; at = prev[at], length++) {
					int x = grid.blockX(at % grid.width()), z = grid.blockZ(at / grid.width());
					minX = Math.min(minX, x - 512);
					minZ = Math.min(minZ, z - 512);
					maxX = Math.max(maxX, x + 512);
					maxZ = Math.max(maxZ, z + 512);
				}
				System.out.printf("ROUTE coarse_seed_projection=%d,%d route_target=%d,%d box_4bpp=%d,%d..%d,%d%n",
					grid.blockX(i), grid.blockZ(j), bx, bz, minX, minZ, maxX, maxZ);
				int[] xz = new int[2 * length];
				for (int at = n, k = 0; k < xz.length; at = prev[at]) {
					xz[k++] = grid.blockX(at % grid.width());
					xz[k++] = grid.blockZ(at / grid.width());
				}
				return new BridgeRoute(
					new PreparationLattice(minX, minZ, FINE, (maxX - minX) / FINE + 1, (maxZ - minZ) / FINE + 1, true), xz);
			}
			for (int z = Math.max(0, j - 1); z <= Math.min(grid.height() - 1, j + 1); z++) {
				for (int x = Math.max(0, i - 1); x <= Math.min(grid.width() - 1, i + 1); x++) {
					int next = z * grid.width() + x;
					if (prev[next] == -1 && original.land()[next] != 0) {
						prev[next] = n;
						queue[end++] = next;
					}
				}
			}
		}
		throw new IllegalStateException("Failed lattice contact has no route to a coarse seed");
	}

	private record BridgeRoute(PreparationLattice grid, int[] xz) {
	}

	private static Flood productionFlood(Mask mask, PreparationDomains.Domain domain) {
		return flood(mask, seeds(mask.grid(), domain, mask.grid().enclosed()), 1, true, null, 0);
	}

	/** Keep going after the first border hit to measure all contacts. Connectivity is otherwise the sampled rule. */
	private static Flood flood(Mask mask, int[] starts, int stride, boolean diagonal, int[] clearance, int minimum) {
		var grid = mask.grid();
		var seen = new byte[grid.nodes()];
		var queue = new int[grid.nodes()];
		int count = 0;
		for (int n : starts) {
			if (n >= 0 && seen[n] == 0 && mask.land()[n] != 0 && (clearance == null || clearance[n] >= minimum)) {
				seen[n] = 1;
				queue[count++] = n;
			}
		}
		var border = new boolean[4];
		for (int head = 0; head < count; head++) {
			int n = queue[head], i = n % grid.width(), j = n / grid.width();
			border[0] |= i < stride;
			border[1] |= j < stride;
			border[2] |= i + stride >= grid.width();
			border[3] |= j + stride >= grid.height();
			for (int dz = -1; dz <= 1; dz++) {
				int z = j + dz * stride;
				if (z < 0 || z >= grid.height()) continue;
				for (int dx = -1; dx <= 1; dx++) {
					if (!diagonal && dx != 0 && dz != 0) continue;
					int x = i + dx * stride;
					if (x < 0 || x >= grid.width()) continue;
					int next = z * grid.width() + x;
					if (seen[next] == 0 && mask.land()[next] != 0 && (clearance == null || clearance[next] >= minimum)) {
						seen[next] = 1;
						queue[count++] = next;
					}
				}
			}
		}
		return new Flood(mask, seen, count, border);
	}

	private static int borderRuns(String name, Mask mask, Flood connected) {
		var g = mask.grid();
		int total = 0;
		for (int k = 0; k < 4; k++) {
			boolean vertical = k % 2 == 0;
			int len = vertical ? g.height() : g.width();
			int first = -1;
			for (int i = 0; i <= len; i++) {
				int x = vertical ? (k == 0 ? g.originX() : g.maxX()) : g.blockX(Math.min(i, len - 1));
				int z = vertical ? g.blockZ(Math.min(i, len - 1)) : (k == 1 ? g.originZ() : g.maxZ());
				if (i < len && connected.has(x, z)) {
					if (first < 0) first = i;
				} else if (first >= 0) {
					int start = vertical ? g.blockZ(first) : g.blockX(first);
					int nodes = i - first;
					total += nodes;
					System.out.printf("CONTACT %s %s from=%d to=%d nodes=%d footprint_blocks=%d%n", name,
						new String[] {"west", "north", "east", "south"}[k], start, start + (nodes - 1) * g.spacing(), nodes, nodes * g.spacing());
					first = -1;
				}
			}
		}
		return total;
	}

	private static boolean onBorder(PreparationLattice grid, int x, int z) {
		return x == grid.originX() || x == grid.maxX() || z == grid.originZ() || z == grid.maxZ();
	}

	private static void measureNeck(String name, Mask fine, int[] starts, int bx, int bz, Flood eight,
		PreparationDomains.Domain domain, PreparationLattice original, LongOpenHashSet seen, LongOpenHashSet seenLand) {
		var g = fine.grid();
		int contact = fine.index(bx, bz);
		var four = flood(fine, starts, 1, false, null, 0);
		var clearance = clearance(fine);
		int widest = 0;
		if (four.seen()[contact] != 0) {
			for (int low = 1, high = clearance[contact]; low <= high;) {
				int middle = (low + high) / 2;
				if (flood(fine, starts, 1, false, clearance, middle).seen()[contact] != 0) {
					widest = middle;
					low = middle + 1;
				} else {
					high = middle - 1;
				}
			}
		}
		System.out.printf("NECK %s coarse_seeds_in_crop=%d connects4=%s connects8=%s clearance_cells=%d width_blocks=%d touches_crop4=%s touches_crop8=%s%n",
			name, starts.length, four.seen()[contact] != 0, eight.seen()[contact] != 0,
			widest, widest == 0 ? 0 : (2 * widest - 1) * FINE, four.touchesBorder(), eight.touchesBorder());
		for (int spacing : new int[] {8, 16, 32, 64, 128, 256}) {
			var card = flood(fine, starts, spacing / FINE, false, null, 0);
			var diag = flood(fine, starts, spacing / FINE, true, null, 0);
			System.out.printf("PHASE %s spacing=%d four_nodes=%d eight_nodes=%d four_contact_band=%s eight_contact_band=%s%n",
				name, spacing, card.count(), diag.count(), nearContact(card, bx, bz, spacing), nearContact(diag, bx, bz, spacing));
		}
		int seenNear = 0, landNear = 0, coarseHit = 0, omittedLand = 0, toCoarse = Integer.MAX_VALUE;
		int boundaryMinX = Integer.MAX_VALUE;
		int boundaryMaxX = Integer.MIN_VALUE;
		for (long point : domain.coarseLand()) {
			int x = HydrologyDomainDescriptor.unpackX(point) * domain.coarseSpacing();
			int z = HydrologyDomainDescriptor.unpackZ(point) * domain.coarseSpacing();
			toCoarse = Math.min(toCoarse, Math.max(Math.abs(x - bx), Math.abs(z - bz)));
			boundaryMinX = Math.min(boundaryMinX, x);
			boundaryMaxX = Math.max(boundaryMaxX, x);
		}
		var coarse = new LongOpenHashSet(domain.coarseLand());
		int interiorSide = bx == original.originX() ? 1 : -1;
		for (var it = seen.iterator(); it.hasNext();) {
			long point = it.nextLong();
			int x = HydrologyDomainDescriptor.unpackX(point), z = HydrologyDomainDescriptor.unpackZ(point);
			int inward = (x - bx) * interiorSide;
			if (inward < 0 || inward > 3 * domain.coarseSpacing() || Math.abs(z - bz) > 3 * domain.coarseSpacing()) continue;
			seenNear++;
			if (seenLand.contains(point)) {
				landNear++;
				if (Math.floorMod(x, domain.coarseSpacing()) == 0 && Math.floorMod(z, domain.coarseSpacing()) == 0) {
					coarseHit++;
					if (!coarse.contains(HydrologyDomainDescriptor.pack(x / domain.coarseSpacing(), z / domain.coarseSpacing()))) omittedLand++;
				}
			}
		}
		System.out.printf("GUARD_TRACE %s resolver_sampled_total=%d inside_collar_near_contact=%d land_seen=%d grid256_land=%d not_joined_grid256_land=%d nearest_coarse_chebyshev=%d nearest_coarse_x_gap=%d crop=%d,%d..%d,%d%n",
			name, seen.size(), seenNear, landNear, coarseHit, omittedLand, toCoarse,
			interiorSide == 1 ? boundaryMinX - bx : bx - boundaryMaxX, g.originX(), g.originZ(), g.maxX(), g.maxZ());
	}

	private static boolean nearContact(Flood flood, int x, int z, int spacing) {
		for (int dz = -spacing / 2; dz <= spacing / 2; dz += FINE) {
			for (int dx = -spacing / 2; dx <= spacing / 2; dx += FINE) {
				if (flood.has(x + dx, z + dz)) return true;
			}
		}
		return false;
	}

	/** Distance to the nearest dry sample on the 4-block grid, in Chebyshev steps (square clearance). */
	private static int[] clearance(Mask mask) {
		var g = mask.grid();
		var distances = new int[g.nodes()];
		Arrays.fill(distances, Integer.MAX_VALUE);
		var queue = new int[g.nodes()];
		int end = 0;
		for (int n = 0; n < g.nodes(); n++) {
			if (mask.land()[n] == 0) {
				distances[n] = 0;
				queue[end++] = n;
			}
		}
		if (end == 0) throw new IllegalStateException("No dry/ocean sample in neck crop");
		for (int head = 0; head < end; head++) {
			int n = queue[head], i = n % g.width(), j = n / g.width();
			for (int y = Math.max(0, j - 1); y <= Math.min(g.height() - 1, j + 1); y++) {
				for (int x = Math.max(0, i - 1); x <= Math.min(g.width() - 1, i + 1); x++) {
					int m = y * g.width() + x;
					if (distances[m] == Integer.MAX_VALUE) {
						distances[m] = distances[n] + 1;
						queue[end++] = m;
					}
				}
			}
		}
		return distances;
	}

	private static void measureExterior(String name, PreparationLattice original, Flood connected, int bx, int side, int range,
		Heightmap heightmap, HydrologyScheduler scheduler) {
		int minX = side < 0 ? bx - range : bx + FINE;
		int width = range / FINE;
		int originZ = original.originZ() - RANGE;
		int height = (original.maxZ() + RANGE - originZ) / FINE + 1;
		var outside = sample(new PreparationLattice(minX, originZ, FINE, width, height, true), heightmap, scheduler, null);
		byte[] seen = new byte[outside.grid().nodes()];
		int[] queue = new int[seen.length];
		int count = 0, clippedCount = 0;
		long total = 0;
		for (int row = 0; row < original.height(); row++) {
			int z0 = original.blockZ(row);
			if (!connected.has(bx, z0)) continue;
			for (int dz = -FINE; dz <= FINE; dz += FINE) {
				int n0 = outside.index(bx + side * FINE, z0 + dz);
				if (seen[n0] != 0 || outside.land()[n0] == 0) continue;
				queue[0] = n0;
				seen[n0] = 1;
				int end = 1, x0 = width, zMin = height, x1 = -1, zMax = -1;
				for (int head = 0; head < end; head++) {
					int n = queue[head], i = n % width, j = n / width;
					x0 = Math.min(x0, i);
					x1 = Math.max(x1, i);
					zMin = Math.min(zMin, j);
					zMax = Math.max(zMax, j);
					for (int y = Math.max(0, j - 1); y <= Math.min(height - 1, j + 1); y++) {
						for (int x = Math.max(0, i - 1); x <= Math.min(width - 1, i + 1); x++) {
							int m = y * width + x;
							if (seen[m] == 0 && outside.land()[m] != 0) {
								seen[m] = 1;
								queue[end++] = m;
							}
						}
					}
				}
				count++;
				total += end;
				boolean clipped = zMin == 0 || zMax == height - 1 || (side < 0 ? x0 == 0 : x1 == width - 1);
				if (clipped) clippedCount++;
				System.out.printf("EXTERIOR_COMPONENT %s range=%d component=%d four_block_nodes=%d area_blocks2=%d box=%d,%d..%d,%d clipped=%s%n",
					name, range, count, end, (long) end * FINE * FINE,
					outside.grid().blockX(x0), outside.grid().blockZ(zMin), outside.grid().blockX(x1), outside.grid().blockZ(zMax), clipped);
			}
		}
		System.out.printf("EXTERIOR_SUM %s range=%d components=%d area_blocks2=%d clipped=%d interior_connected_area_blocks2=%d%n",
			name, range, count, total * FINE * FINE, clippedCount, (long) connected.count() * original.spacing() * original.spacing());
	}

	private static void draw(Path target, String title, Mask m, Flood reach, PreparationLattice frame,
		PreparationDomains.Domain domain, int bx, int bz, PreparedOwnership ownership, BridgeRoute route) throws IOException {
		var g = m.grid();
		int left = 18, top = 60;
		boolean remedy = target.getFileName().toString().endsWith("-cut.png") || target.getFileName().toString().endsWith("-grow.png");
		var raster = new BufferedImage(g.width(), g.height(), BufferedImage.TYPE_INT_RGB);
		var pixels = new int[g.width()];
		for (int j = 0; j < g.height(); j++) {
			int z = g.blockZ(j);
			for (int i = 0; i < g.width(); i++) {
				int n = j * g.width() + i;
				boolean land = m.land()[n] != 0;
				boolean owned = ownership != null && ownership.owns(g.blockX(i), z);
				pixels[i] = owned ? (land ? OWNED_LAND : OWNED_WATER)
					: land ? (reach.seen()[n] != 0 ? CONNECTED : LAND) : WATER;
			}
			raster.setRGB(0, j, g.width(), 1, pixels, 0, g.width());
		}
		var image = new BufferedImage(g.width() + 2 * left, g.height() + top + 66, BufferedImage.TYPE_INT_RGB);
		Graphics2D canvas = image.createGraphics();
		try {
			canvas.setColor(new Color(0x101B24));
			canvas.fillRect(0, 0, image.getWidth(), image.getHeight());
			canvas.setColor(Color.WHITE);
			canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
			canvas.setFont(new Font(Font.DIALOG, Font.BOLD, 20));
			canvas.drawString(title, left, 25);
			canvas.setFont(new Font(Font.DIALOG, Font.PLAIN, 13));
			canvas.drawString("North up (-Z)   |   x " + g.originX() + " to " + g.maxX() + ", z " + g.originZ() + " to " + g.maxZ()
				+ "   |   1 px = " + g.spacing() + " blocks", left, 46);
			canvas.drawImage(raster, left, top, null);
			Graphics2D map = (Graphics2D) canvas.create(left, top, g.width(), g.height());
			try {
				map.setColor(ORANGE);
				map.setStroke(new BasicStroke(1.0F, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 4, new float[] {6, 4}, 0));
				map.drawRect(Math.floorDiv(frame.originX() - g.originX(), g.spacing()), Math.floorDiv(frame.originZ() - g.originZ(), g.spacing()),
					(frame.maxX() - frame.originX()) / g.spacing(), (frame.maxZ() - frame.originZ()) / g.spacing());
				map.setColor(new Color(0x202322));
				for (long key : domain.coarseLand()) {
					int x = HydrologyDomainDescriptor.unpackX(key) * domain.coarseSpacing();
					int z = HydrologyDomainDescriptor.unpackZ(key) * domain.coarseSpacing();
					int i = Math.round((x - g.originX()) / (float) g.spacing()), j = Math.round((z - g.originZ()) / (float) g.spacing());
					map.fillRect(i - 1, j - 1, 3, 3);
				}
				if (route != null) drawRoute(map, g, route);
			} finally {
				map.dispose();
			}
			marker(canvas, left + (bx - g.originX()) / g.spacing(), top + (bz - g.originZ()) / g.spacing());
			int y = top + g.height() + 22;
			int next = swatch(canvas, left, y, WATER, "Water");
			next = swatch(canvas, next, y, LAND, "Other land");
			next = swatch(canvas, next, y, CONNECTED, "Coarse-seeded connected land");
			if (remedy) {
				next = swatch(canvas, next, y, OWNED_LAND, "Owned land");
				next = swatch(canvas, next, y, OWNED_WATER, "Owned water");
			}
			canvas.setColor(ORANGE);
			canvas.setStroke(new BasicStroke(1.0F, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 4, new float[] {4, 2}, 0));
			canvas.drawLine(next, y - 4, next + 16, y - 4);
			canvas.setColor(Color.WHITE);
			canvas.drawString("Original border", next + 21, y);
			next += 37 + canvas.getFontMetrics().stringWidth("Original border");
			canvas.setColor(ORANGE);
			canvas.setStroke(new BasicStroke(1.0F));
			canvas.drawOval(next + 2, y - 9, 10, 10);
			canvas.drawLine(next, y - 4, next + 14, y - 4);
			canvas.setColor(Color.WHITE);
			canvas.drawString("First contact", next + 20, y);
			if (route != null) swatch(canvas, next + 36 + canvas.getFontMetrics().stringWidth("First contact"), y, 0xA355CF, "DRAFT lattice route");
			int scale = g.spacing() == FINE ? 256 : 768;
			int length = scale / g.spacing();
			int barY = y + 22;
			canvas.setColor(Color.WHITE);
			canvas.drawLine(left, barY, left + length, barY);
			canvas.drawLine(left, barY - 4, left, barY + 4);
			canvas.drawLine(left + length, barY - 4, left + length, barY + 4);
			canvas.drawString(scale + " blocks   |   dark dots: accepted coarse samples   |   contact (" + bx + ", " + bz + ")",
				left + length + 10, barY + 5);
		} finally {
			canvas.dispose();
		}
		if (!ImageIO.write(image, "PNG", target.toFile())) throw new IOException("No PNG encoder");
	}

	private static void marker(Graphics2D canvas, int x, int z) {
		canvas.setStroke(new BasicStroke(2));
		canvas.setColor(ORANGE);
		canvas.drawOval(x - 8, z - 8, 16, 16);
		canvas.drawLine(x - 11, z, x + 11, z);
		canvas.drawLine(x, z - 11, x, z + 11);
	}

	private static void drawRoute(Graphics2D map, PreparationLattice g, BridgeRoute route) {
		int[] coords = route.xz();
		map.setColor(new Color(0xA355CF));
		map.setStroke(new BasicStroke(2));
		int startX = (coords[0] - g.originX()) / g.spacing(), startZ = (coords[1] - g.originZ()) / g.spacing();
		int lastX = startX, lastZ = startZ;
		for (int n = 2; n < coords.length; n += 2) {
			int x = (coords[n] - g.originX()) / g.spacing(), z = (coords[n + 1] - g.originZ()) / g.spacing();
			map.drawLine(lastX, lastZ, x, z);
			lastX = x;
			lastZ = z;
		}
		map.fillOval(startX - 4, startZ - 4, 8, 8);
		map.setColor(Color.WHITE);
		map.drawString("Coarse seed (" + coords[0] + ", " + coords[1] + ")", startX + 12, startZ - 9);
	}

	private static int swatch(Graphics2D canvas, int x, int y, int rgb, String text) {
		canvas.setColor(new Color(rgb));
		canvas.fillRect(x, y - 10, 12, 12);
		canvas.setColor(Color.WHITE);
		canvas.drawString(text, x + 17, y);
		return x + 32 + canvas.getFontMetrics().stringWidth(text);
	}

	private static void checkSpace(Path path) throws IOException {
		if (Files.getFileStore(path).getUsableSpace() < 3_000_000_000L) throw new IOException("E: below 3 GB");
	}

	private record Mask(PreparationLattice grid, byte[] land) {
		boolean contains(int x, int z) {
			return x >= grid.originX() && x <= grid.maxX() && z >= grid.originZ() && z <= grid.maxZ()
				&& (x - grid.originX()) % grid.spacing() == 0 && (z - grid.originZ()) % grid.spacing() == 0;
		}

		int index(int x, int z) {
			return ((z - grid.originZ()) / grid.spacing()) * grid.width() + (x - grid.originX()) / grid.spacing();
		}
	}

	private record Flood(Mask mask, byte[] seen, int count, boolean[] border) {
		boolean has(int x, int z) {
			return mask.contains(x, z) && seen[mask.index(x, z)] != 0;
		}

		boolean touchesBorder() {
			return border[0] || border[1] || border[2] || border[3];
		}
	}
}
