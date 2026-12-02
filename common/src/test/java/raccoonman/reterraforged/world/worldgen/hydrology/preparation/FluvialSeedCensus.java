package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.EnumMap;
import java.util.List;
import java.util.function.BooleanSupplier;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Border;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.GuardBand;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * Manual legacy-reference seed census; never attached to a Gradle check or a saved world.
 * Bounds, spacing and counts describe the spawn island, except for explicitly aggregated columns
 * (the largest selected lattice drives preflight; prepared LAND/excluded counts sum ready islands).
 * Pass {@code --fast} after the four paths for the Stage G census of seeds 0..49 at FAST alone.
 */
public final class FluvialSeedCensus {
	private static final long MIB = 1L << 20;
	private static final long MINIMUM_FREE = 3L << 30;
	private static final int SEEDS = 200;
	private static final int DRAFT_SOLVES = 50;
	private static final int FAST_SOLVES = 50;
	private static final BooleanSupplier NOT_CANCELLED = () -> false;
	private static final String PLAN_HEADER = "seed,quality,plan_outcome,search_center_x,search_center_z,anchor_x,anchor_z,"
		+ "guard_failure_x,guard_failure_z,guard_failure_spacing,coarse_land_nodes,land_min_x,land_min_z,land_max_x,land_max_z,"
		+ "lattice_min_x,lattice_min_z,lattice_max_x,lattice_max_z,lattice_spacing,lattice_nodes,planned_islands,"
		+ "largest_lattice_nodes,heap_required_bytes,heap_required_mib,plan_detail";
	private static final String DRAFT_HEADER = "draft_outcome,draft_ready_islands,draft_land_nodes,draft_excluded_nodes,draft_streams,draft_lakes,"
		+ "draft_available_mib,draft_recommended_quality,draft_detail";
	private static final String FAST_HEADER = "fast_outcome,fast_ready_islands,fast_land_nodes,fast_excluded_nodes,fast_available_mib,"
		+ "fast_recommended_quality,fast_detail,border_x,border_z";

	private FluvialSeedCensus() {
	}

	public static void main(String[] args) throws IOException {
		boolean fast = args.length >= 5 && "--fast".equals(args[4]);
		if (fast ? args.length != 5 && args.length != 7 : args.length != 4 && args.length != 6 && args.length != 8) throw new IllegalArgumentException(
			"Usage: FluvialSeedCensus <owner-preset.json> <output-directory> <scratch-directory> <quiet-lock>"
				+ " [[seed-count draft-count [default-start owner-start]] | --fast [default-start owner-start]]");
		int seedCount = fast ? FAST_SOLVES : args.length >= 6 ? Integer.parseInt(args[4]) : SEEDS;
		int draftCount = !fast && args.length >= 6 ? Integer.parseInt(args[5]) : DRAFT_SOLVES;
		if (seedCount < 1 || seedCount > SEEDS || draftCount < 0 || draftCount > Math.min(seedCount, DRAFT_SOLVES)) {
			throw new IllegalArgumentException("Expected 1..200 seeds and 0..min(seed-count,50) DRAFT solves per preset");
		}
		boolean startSpecified = args.length == (fast ? 7 : 8);
		int defaultStart = startSpecified ? Integer.parseInt(args[args.length - 2]) : 0;
		int ownerStart = startSpecified ? Integer.parseInt(args[args.length - 1]) : 0;
		if (defaultStart < 0 || defaultStart > seedCount || ownerStart < 0 || ownerStart > seedCount) {
			throw new IllegalArgumentException("Expected start seeds in 0..seed-count; use seed-count to skip a completed preset");
		}
		Path lock = Path.of(args[3]);
		boolean quietBefore = quietReleased(lock);
		Path ownerFile = Path.of(args[0]);
		TestContexts.bootstrapMinecraft();
		Preset owner;
		try (var reader = Files.newBufferedReader(ownerFile)) {
			owner = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
		}

		Path output = outputDirectory(Path.of(args[1]));
		Path scratch = outputDirectory(Path.of(args[2]));
		if (output.startsWith(scratch) || scratch.startsWith(output)) throw new IOException("Census output and scratch directories must be separate");
		Path defaults = output.resolve(fast ? "default-fast.csv" : "default.csv");
		Path owners = output.resolve(fast ? "owner-fast.csv" : "owner.csv");
		if ((defaultStart < seedCount && Files.exists(defaults, LinkOption.NOFOLLOW_LINKS))
			|| (ownerStart < seedCount && Files.exists(owners, LinkOption.NOFOLLOW_LINKS))) {
			throw new IOException("Census will not overwrite existing CSVs in " + output);
		}
		int workers = Math.clamp(Runtime.getRuntime().availableProcessors() - 2, 1, 16);
		try {
			if (defaultStart < seedCount) census(defaults, Presets.makeRTFDefault(), scratch, defaultStart, seedCount, draftCount, workers, fast);
			if (ownerStart < seedCount) census(owners, owner, scratch, ownerStart, seedCount, draftCount, workers, fast);
		} finally {
			boolean quietAfter = quietReleased(lock);
			System.out.printf("QUIET before=%s after=%s; no timings collected.%n", quietBefore, quietAfter);
		}
	}

	private static void census(Path csv, Preset base, Path scratch, int startSeed, int seedCount, int draftCount, int workers,
		boolean fast) throws IOException {
		List<FluvialQuality> qualities = fast ? List.of(FluvialQuality.FAST) : List.of(FluvialQuality.values());
		var presets = new EnumMap<FluvialQuality, Preset>(FluvialQuality.class);
		var noises = new EnumMap<FluvialQuality, HolderGetter<Noise>>(FluvialQuality.class);
		for (FluvialQuality quality : qualities) {
			Preset preset = base.copy();
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			preset.fluvialErosion().quality = quality;
			presets.put(quality, preset);
			noises.put(quality, TestContexts.noise(preset));
		}
		requireFree(csv.getParent());
		try (var out = Files.newBufferedWriter(csv, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			out.write(PLAN_HEADER + ',' + (fast ? FAST_HEADER : DRAFT_HEADER));
			out.newLine();
			for (int seed = startSeed; seed < seedCount; seed++) {
				requireFree(csv.getParent());
				requireFree(scratch);
				Discovery previous = null;
				for (FluvialQuality quality : qualities) {
					try {
						Preset preset = presets.get(quality);
						HolderGetter<Noise> noise = noises.get(quality);
						var config = IslandDomainResolver.Config.production(quality.nodeBudget());
						int maximum = preset.fluvialErosion().effectiveMaximumComputedIslands(preset.world().continent.continentType);
						if (previous == null || !previous.canReuse(config, maximum)) {
							previous = discover(preset, noise, seed, quality.nodeBudget(), config, maximum);
						}
						Plan plan = previous.plan(quality.nodeBudget());
						Attempt attempt = fast || (quality == FluvialQuality.DRAFT && seed < draftCount)
							? prepare(scratch, preset, noise, seed, workers, plan) : Attempt.NOT_RUN;
						requireFree(scratch);
						writeRow(out, seed, quality, plan, attempt, fast);
						out.flush();
					} catch (IOException | RuntimeException failure) {
						throw new IOException("Census stopped at " + csv.getFileName() + " seed " + seed + " " + quality, failure);
					}
				}
				if ((seed + 1) % 10 == 0 || seed + 1 == seedCount) {
					System.out.printf("%s: seeds %d..%d written (limit %d)%n", csv.getFileName(), startSeed, seed, seedCount);
				}
			}
		}
	}

	private static Discovery discover(Preset preset, HolderGetter<Noise> noises, int seed, int budget, IslandDomainResolver.Config config,
		int maximum) {
		var context = GeneratorContext.makeUncached(preset, noises, seed, TestContexts.TILE_SIZE, 0, TestContexts.BATCH_COUNT, null);
		try {
			var heightmap = context.generator.getHeightmap();
			var sampler = TerrainSurfaceSampler.heightmap(heightmap);
			BlockPos center = preset.world().properties.spawnType.getSearchCenter(context);
			BlockPos anchor = PreparationDomains.anchor(center, sampler, config.coarseSpacing(), 64, NOT_CANCELLED);
			if (anchor == null) return new Discovery(config, maximum, center, null, List.of(),
				FluvialPreparationRefusedException.Kind.NO_LAND_NEAR_SPAWN, null, "No land near the spawn within 64 coarse rings");
			try {
				var domains = PreparationDomains.discover(heightmap, sampler, anchor, seed, IslandDomainFingerprint.from(preset),
					config, budget, maximum, NOT_CANCELLED);
				return new Discovery(config, maximum, center, anchor, domains, null, null, null);
			} catch (FluvialPreparationRefusedException refusal) {
				return new Discovery(config, maximum, center, anchor, List.of(), refusal.kind(), refusal.guardBand(), refusal.getMessage());
			}
		} finally {
			context.close();
		}
	}

	private static Attempt prepare(Path scratch, Preset preset, HolderGetter<Noise> noises, int seed, int workers, Plan plan) throws IOException {
		requireFree(scratch);
		try (var store = new ScratchStore(scratch, seed)) {
			var artifacts = new HydrologyArtifactStore(store.path(), ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
			var service = FluvialPreparationService.legacyReference(artifacts, workers);
			FluvialPreparationResult result;
			try {
				result = service.prepare(new FluvialPreparationRequest(preset, noises, seed), NOT_CANCELLED, ignored -> {});
			} catch (IOException failure) {
				var refusal = FluvialPreparationRefusedException.find(failure);
				if (refusal == null || failure.getSuppressed().length != 0 || refusal.getSuppressed().length != 0) throw failure;
				if (refusal.guardBand() != null && !refusal.guardBand().equals(plan.guard())) {
					throw new IOException("Preparation guard refusal differs from the discovery-only pass", failure);
				}
				var memory = refusal.memory();
				return new Attempt(refusal.kind().name(), null, null,
					refusal.kind() == FluvialPreparationRefusedException.Kind.LAND_EXCLUDED ? (long) refusal.excludedNodes() : null,
					memory == null ? null : memory.availableMiB(), memory == null ? null : memory.recommendedQuality(), failure.getMessage(), refusal.border());
			}
			if (!result.islands().getFirst().lattice().equals(plan.lattice())) {
				throw new IOException("Preparation spawn lattice differs from the discovery-only plan");
			}
			return new Attempt("READY", result.islands().size(), result.islands().stream().mapToLong(IslandReport::landNodes).sum(),
				result.islands().stream().mapToLong(IslandReport::excludedNodes).sum(), null, null, null, null);
		}
	}

	private static HydrologyBounds coarseLandBounds(PreparationDomains.Domain domain) {
		if (domain.coarseLand().length == 0) return null; // Resolver hit its extent limit; the whole island was not measured.
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (long key : domain.coarseLand()) {
			int x = Math.multiplyExact(HydrologyDomainDescriptor.unpackX(key), domain.coarseSpacing());
			int z = Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(key), domain.coarseSpacing());
			minX = Math.min(minX, x);
			minZ = Math.min(minZ, z);
			maxX = Math.max(maxX, x);
			maxZ = Math.max(maxZ, z);
		}
		return new HydrologyBounds(minX, minZ, maxX, maxZ);
	}

	private static void writeRow(BufferedWriter out, int seed, FluvialQuality quality, Plan plan, Attempt attempt, boolean fast) throws IOException {
		var center = plan.center();
		var anchor = plan.anchor();
		var guard = plan.guard();
		var land = plan.land();
		var lattice = plan.lattice();
		Long required = plan.largest() == null ? null : FluvialPreparationService.requiredHeap(plan.largest());
		fields(out, seed, quality, plan.outcome(), center.getX(), center.getZ(),
			anchor == null ? null : anchor.getX(), anchor == null ? null : anchor.getZ(),
			guard == null ? null : guard.x(), guard == null ? null : guard.z(), guard == null ? null : guard.spacing(), plan.coarseLandNodes(),
			land == null ? null : land.minX(), land == null ? null : land.minZ(), land == null ? null : land.maxX(), land == null ? null : land.maxZ(),
			lattice == null ? null : lattice.originX(), lattice == null ? null : lattice.originZ(),
			lattice == null ? null : lattice.maxX(), lattice == null ? null : lattice.maxZ(),
			lattice == null ? null : lattice.spacing(), lattice == null ? null : lattice.nodes(), plan.plannedIslands(),
			plan.largest(), required, required == null ? null : Math.ceilDiv(required, MIB), plan.detail());
		out.write(',');
		if (fast) {
			var border = attempt.border();
			fields(out, attempt.outcome(), attempt.readyIslands(), attempt.landNodes(), attempt.excludedNodes(),
				attempt.availableMiB(), attempt.recommended(), attempt.detail(), border == null ? null : border.x(), border == null ? null : border.z());
		} else {
			// Preserve the Stage F schema; IslandReport does not expose stream or lake counts.
			fields(out, attempt.outcome(), attempt.readyIslands(), attempt.landNodes(), attempt.excludedNodes(), null, null,
				attempt.availableMiB(), attempt.recommended(), attempt.detail());
		}
		out.newLine();
	}

	private static void fields(BufferedWriter out, Object... values) throws IOException {
		for (int i = 0; i < values.length; i++) {
			if (i != 0) out.write(',');
			if (values[i] == null) continue;
			String value = values[i].toString();
			if (value.indexOf(',') >= 0 || value.indexOf('"') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
				out.write('"');
				out.write(value.replace("\"", "\"\""));
				out.write('"');
			} else {
				out.write(value);
			}
		}
	}

	private static Path outputDirectory(Path requested) throws IOException {
		Path path = requested.toAbsolutePath().normalize();
		if (path.getParent() == null) throw new IOException("Do not use a drive root for census files: " + path);
		Path existing = path;
		while (!Files.exists(existing)) existing = existing.getParent();
		requireFree(existing);
		return Files.createDirectories(path).toRealPath();
	}

	private static void requireFree(Path path) throws IOException {
		long usable = Files.getFileStore(path).getUsableSpace();
		if (usable <= MINIMUM_FREE) throw new IOException("Census needs more than 3 GiB free at " + path + "; available bytes: " + usable);
	}

	private static boolean quietReleased(Path path) {
		try (var reader = Files.newBufferedReader(path)) {
			return "RELEASED".equals(reader.readLine());
		} catch (IOException unreadable) {
			return false;
		}
	}

	private record Discovery(IslandDomainResolver.Config config, int maximum, BlockPos center, BlockPos anchor,
		List<PreparationDomains.Domain> domains, FluvialPreparationRefusedException.Kind refusal, GuardBand guard, String detail) {
		private boolean canReuse(IslandDomainResolver.Config next, int nextMaximum) {
			// Only the extent cap varies across production qualities. Neighbour selection and an aborted flood are not reusable.
			if (this.maximum != 1 || nextMaximum != 1 || next.maxExtentBlocks() < this.config.maxExtentBlocks()
				|| !this.config.equals(new IslandDomainResolver.Config(next.coarseSpacing(), next.refinementSpacing(), next.oceanGuardCells(),
					next.maxClassifiedNodes(), next.maxGuardPasses(), this.config.maxExtentBlocks(), next.coarseOnly(), next.joinAmbiguous()))) return false;
			return this.refusal == FluvialPreparationRefusedException.Kind.NO_LAND_NEAR_SPAWN
				|| this.refusal == FluvialPreparationRefusedException.Kind.OCEAN_GUARD_BAND_UNPROVED
				|| (this.refusal == null && this.domains.size() == 1 && this.domains.getFirst().bounds() != null);
		}

		private Plan plan(int budget) {
			if (this.refusal != null) {
				return new Plan(this.refusal.name(), this.center, this.anchor, this.guard, null, null, null, null, null, this.detail);
			}
			var lattices = this.domains.stream().map(domain -> domain.plan(budget)).toList();
			var spawn = this.domains.getFirst();
			var lattice = lattices.getFirst();
			int largest = lattices.stream().mapToInt(PreparationLattice::nodes).max().orElseThrow();
			HydrologyBounds land = coarseLandBounds(spawn);
			return new Plan(lattice.enclosed() ? "ENCLOSED" : "CUT", this.center, this.anchor, null,
				land == null ? null : spawn.coarseLand().length, land, lattice, this.domains.size(), largest, null);
		}
	}

	private record Plan(String outcome, BlockPos center, BlockPos anchor, GuardBand guard, Integer coarseLandNodes, HydrologyBounds land,
		PreparationLattice lattice, Integer plannedIslands, Integer largest, String detail) {
	}

	private record Attempt(String outcome, Integer readyIslands, Long landNodes, Long excludedNodes, Long availableMiB,
		FluvialQuality recommended, String detail, Border border) {
		private static final Attempt NOT_RUN = new Attempt("NOT_RUN", null, null, null, null, null, null, null);
	}

	private record ScratchStore(Path parent, Path path) implements AutoCloseable {
		private ScratchStore(Path parent, int seed) throws IOException {
			this(parent, Files.createTempDirectory(parent, "fluvial-census-" + seed + "-"));
		}

		@Override
		public void close() throws IOException {
			if (!parent.equals(path.getParent()) || !path.equals(path.toRealPath()) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
				throw new IOException("Not the census scratch child: " + path);
			}
			Files.walkFileTree(path, new SimpleFileVisitor<Path>() {
				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
					Files.delete(file);
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
					if (failure != null) throw failure;
					Files.delete(dir);
					return FileVisitResult.CONTINUE;
				}
			});
		}
	}
}
