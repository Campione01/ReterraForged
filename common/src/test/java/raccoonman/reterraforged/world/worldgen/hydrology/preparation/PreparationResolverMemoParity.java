package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.DomainNotEnclosedException;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/** Count-only paired test of resolver memoization over the real Stage G census inputs. */
public final class PreparationResolverMemoParity {
	private static final int SEEDS = 200;
	private static final long MINIMUM_FREE = 3L << 30;
	private static final BooleanSupplier CANCELLED = () -> Thread.currentThread().isInterrupted();
	private static final String HEADER = "preset,seed,quality,outcome,center_x,center_z,anchor_x,anchor_z,anchor_calls,"
		+ "resolver_calls_uncached,resolver_calls_memo,suppressed_calls,resolver_unique_uncached,resolver_unique_memo,"
		+ "stage_g_uncached_calls,stage_g_distinct,descriptor_hash,domain_id,lattice_origin_x,lattice_origin_z,"
		+ "lattice_max_x,lattice_max_z,lattice_spacing,lattice_nodes,reason";

	private PreparationResolverMemoParity() {
	}

	public static void main(String[] args) throws IOException, InterruptedException, ExecutionException {
		if (args.length < 2 || args.length > 4) throw usage();
		String selection = args.length >= 3 ? args[2] : "both";
		if (!List.of("default", "owner", "both").contains(selection)) throw usage();
		int workers = args.length == 4 ? Integer.parseInt(args[3]) : 8;
		if (workers < 1 || workers > 16) throw usage();
		Path requested = Path.of(args[1]).toAbsolutePath().normalize();
		if (requested.getParent() == null) throw usage();
		Path directory = requested.getParent().toRealPath();
		Path csv = directory.resolve(requested.getFileName());
		requireSpace(directory);
		TestContexts.bootstrapMinecraft();
		Totals total = new Totals();
		try (var out = Files.newBufferedWriter(csv, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
			ExecutorService pool = Executors.newFixedThreadPool(workers)) {
			out.write(HEADER);
			out.newLine();
			if (!selection.equals("owner")) total.add(probe("default", Presets.makeRTFDefault(), out, directory, pool, workers));
			if (!selection.equals("default")) {
				Preset owner;
				try (var reader = Files.newBufferedReader(Path.of(args[0]))) {
					owner = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
				}
				total.add(probe("owner", owner, out, directory, pool, workers));
			}
		}
		int expected = (selection.equals("both") ? 2 : 1) * SEEDS * FluvialQuality.values().length;
		if (total.plans != expected) throw new IllegalStateException("Expected " + expected + " plans, observed " + total.plans);
		total.print(selection);
	}

	private static IllegalArgumentException usage() {
		return new IllegalArgumentException("Usage: PreparationResolverMemoParity <owner-preset.json> <fresh-report.csv> [default|owner|both [workers:1..16]]");
	}

	private static Totals probe(String name, Preset preset, BufferedWriter out, Path directory, ExecutorService pool, int workers)
		throws InterruptedException, ExecutionException, IOException {
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		if (preset.fluvialErosion().effectiveMaximumComputedIslands(preset.world().continent.continentType) != 1) {
			throw new IllegalArgumentException(name + " must select one island, as in the Stage G census");
		}
		HolderGetter<Noise> noises = TestContexts.noise(preset);
		IslandDomainFingerprint fingerprint = IslandDomainFingerprint.from(preset);
		Totals totals = new Totals();
		var pending = new ArrayDeque<Future<List<Row>>>();
		try {
			int nextSeed = 0;
			while (nextSeed < workers) submit(pending, pool, name, preset, noises, fingerprint, nextSeed++);
			for (int seed = 0; seed < SEEDS; seed++) {
				requireSpace(directory);
				for (Row row : pending.getFirst().get()) {
					row.write(out);
					totals.add(row);
					if (row.reference() != null) row.printReference();
				}
				pending.removeFirst();
				out.flush();
				if (nextSeed < SEEDS) submit(pending, pool, name, preset, noises, fingerprint, nextSeed++);
			}
		} finally {
			for (var future : pending) future.cancel(true);
		}
		totals.print(name);
		return totals;
	}

	private static void submit(ArrayDeque<Future<List<Row>>> pending, ExecutorService pool, String name, Preset preset,
		HolderGetter<Noise> noises, IslandDomainFingerprint fingerprint, int seed) {
		pending.addLast(pool.submit(() -> compareSeed(name, preset.copy(), noises, fingerprint, seed)));
	}

	private static List<Row> compareSeed(String name, Preset preset, HolderGetter<Noise> noises, IslandDomainFingerprint fingerprint, int seed) {
		// The terrain/noise context does not consume the fluvial quality; its production resolver cap and plan do.
		var context = GeneratorContext.makeUncached(preset, noises, seed, TestContexts.TILE_SIZE, 0, TestContexts.BATCH_COUNT, null);
		try {
			var terrain = TerrainSurfaceSampler.heightmap(context.generator.getHeightmap());
			var spawnType = preset.world().properties.spawnType;
			BlockPos center = spawnType.getSearchCenter(context);
			var rows = new ArrayList<Row>(FluvialQuality.values().length);
			for (FluvialQuality quality : FluvialQuality.values()) {
				var config = IslandDomainResolver.Config.production(quality.nodeBudget());
				String label = name + " seed " + seed + " " + quality;
				var anchorSamples = new CountedTerrain(terrain, false);
				String anchorRefusal = null;
				BlockPos anchor = null;
				if (spawnType == SpawnType.USER_SELECTED) {
					var sample = new TerrainSurfaceSampler.Sample();
					anchorSamples.sample(center.getX(), center.getZ(), sample);
					if (!sample.land()) anchorRefusal = FluvialPreparationRefusedException.Kind.SPAWN_NOT_ON_LAND.name();
				}
				if (anchorRefusal == null) {
					anchor = PreparationDomains.anchor(center, anchorSamples, config.coarseSpacing(), 64, CANCELLED);
					if (anchor == null) anchorRefusal = FluvialPreparationRefusedException.Kind.NO_LAND_NEAR_SPAWN.name();
				}
				Reference reference = reference(name, seed, quality);
				if (anchor == null) {
					if (reference != null) throw new AssertionError(label + " has no anchor: " + anchorRefusal);
					rows.add(new Row(name, seed, quality, anchorRefusal, center, null, anchorSamples.calls, null, null, null, null, null,
						null, null, null, null));
					continue;
				}
				Run plain = resolve(new IslandDomainResolver(config, 0), terrain, seed, anchor, fingerprint, reference != null);
				Run memo = resolve(new IslandDomainResolver(config), terrain, seed, anchor, fingerprint, reference != null);
				requireEqual(label, "progress", plain.progress(), memo.progress());
				requireEqual(label, "refusal", plain.refusal(), memo.refusal());
				if (memo.calls() > plain.calls() || (reference != null && memo.calls() == plain.calls())) {
					throw new AssertionError(label + ": unexpected memo calls " + memo.calls() + " vs " + plain.calls());
				}
				String outcome;
				String hash = null, domainId = null, reason = null;
				PreparationLattice plan = null;
				if (plain.refusal() == null) {
					assertDescriptor(label, plain.descriptor(), memo.descriptor());
					var before = PreparationDomains.Domain.forPreparation(plain.descriptor(), quality.nodeBudget());
					var after = PreparationDomains.Domain.forPreparation(memo.descriptor(), quality.nodeBudget());
					plan = before.plan(quality.nodeBudget());
					requireEqual(label, "lattice plan", plan, after.plan(quality.nodeBudget()));
					requireEqual(label, "preparation id", before.id(), after.id());
					outcome = plan.enclosed() ? "DESCRIPTOR_ENCLOSED" : "DESCRIPTOR_CUT";
					hash = Long.toUnsignedString(plain.descriptor().contentHash(), 16);
					domainId = before.id();
				} else {
					outcome = plain.refusal().kind();
					reason = plain.refusal().message();
					if (outcome.equals("DOMAIN_NOT_ENCLOSED_CUT")) {
						plan = PreparationLattice.plan(null, anchor.getX(), anchor.getZ(), quality.nodeBudget());
						domainId = HydrologyDomainId.create(seed, fingerprint, anchor.getX(), anchor.getZ(), IslandDomainResolver.ALGORITHM_VERSION).value();
					}
				}
				rows.add(new Row(name, seed, quality, outcome, center, anchor, anchorSamples.calls, plain.calls(), memo.calls(),
					plain.unique(), memo.unique(), reference, hash, domainId, plan, reason));
			}
			return rows;
		} finally {
			context.close();
		}
	}

	private static Run resolve(IslandDomainResolver resolver, TerrainSurfaceSampler terrain, int seed, BlockPos anchor,
		IslandDomainFingerprint fingerprint, boolean reference) {
		var counted = new CountedTerrain(terrain, reference);
		var progress = new ArrayList<IslandDomainResolver.Progress>();
		var request = new IslandDomainResolver.Request(seed, fingerprint, anchor.getX(), anchor.getZ(), counted, CANCELLED, progress::add);
		HydrologyDomainDescriptor descriptor = null;
		Refusal refusal = null;
		try {
			descriptor = resolver.resolve(request);
		} catch (DomainNotEnclosedException cut) {
			refusal = new Refusal("DOMAIN_NOT_ENCLOSED_CUT", cut.getMessage(), cut.anchorX(), cut.anchorZ(), cut.exploredCoarseLand(), cut.exploredBounds());
		} catch (IslandDomainResolver.OceanGuardBandException guard) {
			var detail = FluvialPreparationRefusedException.oceanGuardBandUnproved(guard);
			refusal = new Refusal(detail.kind().name(), detail.getMessage(), guard.x(), guard.z(), guard.spacing(), null);
		}
		return new Run(descriptor, refusal, progress, counted.calls, counted.points == null ? null : counted.points.size());
	}

	private static void assertDescriptor(String label, HydrologyDomainDescriptor a, HydrologyDomainDescriptor b) {
		requireEqual(label, "descriptor identity and provenance", metadata(a), metadata(b));
		if (!Arrays.equals(a.coarseLandMask(), b.coarseLandMask())) throw new AssertionError(label + ": coarse land mask differs");
		if (!Arrays.equals(a.coastline(), b.coastline())) throw new AssertionError(label + ": coastline differs");
		if (!Arrays.equals(a.outletBoundary(), b.outletBoundary())) throw new AssertionError(label + ": outlet boundary differs");
	}

	private static List<Object> metadata(HydrologyDomainDescriptor d) {
		return List.of(d.id(), d.seed(), d.presetFingerprint(), d.algorithmVersion(), d.canonicalAnchorX(), d.canonicalAnchorZ(),
			d.landBounds(), d.samplingBounds(), d.coarseSpacing(), d.refinementSpacing(), d.oceanGuardCells(), d.contentHash());
	}

	private static void requireEqual(String label, String field, Object a, Object b) {
		if (!Objects.equals(a, b)) throw new AssertionError(label + ": " + field + " differs: " + a + " vs " + b);
	}

	private static void requireSpace(Path directory) throws IOException {
		if (Files.getFileStore(directory).getUsableSpace() < MINIMUM_FREE) throw new IOException("Less than 3 GiB free at " + directory);
	}

	private static Reference reference(String name, int seed, FluvialQuality quality) {
		if (name.equals("owner") && seed == 42 && (quality == FluvialQuality.BALANCED || quality == FluvialQuality.DETAILED)) {
			return new Reference(1_809_549L, 192_923);
		}
		return name.equals("default") && seed == 0 && quality == FluvialQuality.DETAILED ? new Reference(67_023L, 21_075) : null;
	}

	private record Reference(long calls, int unique) {
	}

	private record Refusal(String kind, String message, int x, int z, int samplesOrSpacing, Object bounds) {
	}

	private record Run(HydrologyDomainDescriptor descriptor, Refusal refusal, List<IslandDomainResolver.Progress> progress,
		long calls, Integer unique) {
	}

	private static final class CountedTerrain implements TerrainSurfaceSampler {
		private final TerrainSurfaceSampler delegate;
		private final LongOpenHashSet points;
		private long calls;

		private CountedTerrain(TerrainSurfaceSampler delegate, boolean distinct) {
			this.delegate = delegate;
			this.points = distinct ? new LongOpenHashSet() : null;
		}

		@Override
		public void sample(int x, int z, Sample out) {
			this.calls++;
			if (this.points != null) this.points.add(HydrologyDomainDescriptor.pack(x, z));
			this.delegate.sample(x, z, out);
		}
	}

	private record Row(String preset, int seed, FluvialQuality quality, String outcome, BlockPos center, BlockPos anchor, long anchorCalls,
		Long uncached, Long memo, Integer uncachedUnique, Integer memoUnique, Reference reference, String hash, String domainId,
		PreparationLattice plan, String reason) {
		private void write(BufferedWriter out) throws IOException {
			Object[] cells = { this.preset, this.seed, this.quality, this.outcome, this.center.getX(), this.center.getZ(),
				this.anchor == null ? null : this.anchor.getX(), this.anchor == null ? null : this.anchor.getZ(), this.anchorCalls,
				this.uncached, this.memo, this.runResolver() ? this.uncached - this.memo : null, this.uncachedUnique, this.memoUnique,
				this.reference == null ? null : this.reference.calls(), this.reference == null ? null : this.reference.unique(), this.hash,
				this.domainId, this.plan == null ? null : this.plan.originX(), this.plan == null ? null : this.plan.originZ(),
				this.plan == null ? null : this.plan.maxX(), this.plan == null ? null : this.plan.maxZ(),
				this.plan == null ? null : this.plan.spacing(), this.plan == null ? null : this.plan.nodes(), this.reason };
			for (int i = 0; i < cells.length; i++) {
				if (i != 0) out.write(',');
				if (cells[i] != null) {
					out.write('"');
					out.write(cells[i].toString().replace("\"", "\"\""));
					out.write('"');
				}
			}
			out.newLine();
		}

		private boolean runResolver() {
			return this.uncached != null;
		}

		private void printReference() {
			System.out.printf("MEMO_REFERENCE preset=%s seed=%d quality=%s uncached=%d distinct=%d memo=%d distinct=%d stage_g=%d/%d%n",
				this.preset, this.seed, this.quality, this.uncached, this.uncachedUnique, this.memo, this.memoUnique,
				this.reference.calls(), this.reference.unique());
		}
	}

	private static final class Totals {
		private int plans, pairs;
		private long uncached, memo;

		private void add(Row row) {
			this.plans++;
			if (row.runResolver()) {
				this.pairs++;
				this.uncached += row.uncached();
				this.memo += row.memo();
			}
		}

		private void add(Totals other) {
			this.plans += other.plans;
			this.pairs += other.pairs;
			this.uncached += other.uncached;
			this.memo += other.memo;
		}

		private void print(String selection) {
			System.out.printf("MEMO_PARITY %s plans=%d resolver_pairs=%d uncached=%d memo=%d suppressed=%d%n",
				selection, this.plans, this.pairs, this.uncached, this.memo, this.uncached - this.memo);
		}
	}
}
