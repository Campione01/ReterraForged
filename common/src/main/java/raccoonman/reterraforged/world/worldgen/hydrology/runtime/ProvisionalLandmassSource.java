package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationService;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.IslandReport;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationWork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * Landmasses from today's preparation, until the preparation can resolve a landmass from any point with an identity of its own
 * and compute it in memory. Everything provisional about "point to landmass" is in this class and in
 * {@link ProvisionalStartRule}.
 * <p>
 * Today's resolver floods from an anchor and its result depends on the anchor and on the path of the flood. So a landmass is
 * never resolved from the node that was touched but from a canonical start, found without the resolver:
 * <ol>
 * <li>The cluster of a coarse land node is the set of coarse land nodes reachable from it in steps of at most
 * {@link ProvisionalStartRule#CLUSTER_REACH} nodes on either axis. It is a function of the coarse land bitmap alone, and no
 * resolve that starts in a cluster can leave it: the resolver joins a node only to land at most one node away, or through a
 * local window that reaches three nodes.</li>
 * <li>The cluster is resolved in ascending node order: the smallest node not yet covered is the next start, and the resolver
 * gives its coarse land. Where the resolver refuses, the start's 4-connected rest of the cluster stands for its land.</li>
 * <li>Resolved lands that share a node are one landmass (today's flood reaches a different coarse land from another start of
 * the same land): its coarse land is their union, its start the smallest of their starts, and it is refused when that start
 * was.</li>
 * </ol>
 * The whole cluster is resolved whenever one of its nodes is first touched, so every node of it names the same landmasses by
 * the same starts whoever asks first.
 * <p>
 * A landmass is computed by {@link FluvialPreparationService} from its start, with one island, no selected spawn and the quality
 * of the node budget it is given, into a scratch store of its own under the work root; the stored form is read back from there
 * into memory, for a {@link LandmassKeeper} to keep, and the scratch store is removed. The preparation resolves again from that start, so its lattice follows the
 * start's own coarse land, which can be smaller than the union: coarse land of the union that the lattice's land flood does not
 * reach stays unowned. A landmass that today's preparation would cut around the anchor with that budget is refused instead: a
 * cut depends on where it is centred.
 */
public final class ProvisionalLandmassSource implements LandmassSource {
	private static final AtomicInteger STORE_IDS = new AtomicInteger();

	private final Preset preset;
	private final HolderGetter<Noise> noises;
	private final long seed;
	private final Path workRoot;
	private final GeneratorContext probe;
	private final ProvisionalStartRule rule;

	/**
	 * A landmass whose coarse land is the union of what several starts resolved: how many starts, the coarse land of the
	 * landmass's own start, and of the union.
	 */
	public record Variants(long start, int starts, int ownNodes, int unionNodes) {
	}

	/**
	 * @param preset the world's REALISTIC preset
	 * @param workRoot a folder that holds one scratch store per running computation; each is removed when its computation ends
	 */
	public ProvisionalLandmassSource(Preset preset, HolderGetter<Noise> noises, long seed, Path workRoot) {
		if (preset.rivers().hydrologyMode != HydrologyMode.REALISTIC) {
			throw new IllegalArgumentException("REALISTIC hydrology is turned off in this preset");
		}
		// Of the world's own preset, so a landmass has the id the editor's preparation gives it.
		IslandDomainFingerprint fingerprint = IslandDomainFingerprint.from(preset);
		this.preset = preset.copy();
		this.preset.fluvialErosion().maximumComputedIslands = 1;
		// The preparation refuses an island that does not hold a selected spawn; here every landmass is asked for on its own.
		if (this.preset.world().properties.spawnType == SpawnType.USER_SELECTED) {
			this.preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
		}
		this.noises = noises;
		this.seed = seed;
		this.workRoot = workRoot.toAbsolutePath().normalize();
		this.probe = GeneratorContext.makeUncached(this.preset, noises, (int) seed, 3, 0, 2, null);
		this.rule = new ProvisionalStartRule(TerrainSurfaceSampler.heightmap(this.probe.generator.getHeightmap()), seed, fingerprint);
	}

	/**
	 * A lazy overlay over this preset's world with today's preparation behind it, its landmasses kept in memory: the exploration
	 * quality is the preset's, and every computation gets {@code workers} threads.
	 */
	public static LazyFluvialOverlay overlay(Preset preset, HolderGetter<Noise> noises, long seed, Path workRoot, LocalSeaRules rules, int concurrency,
		int workers) {
		return overlay(preset, noises, seed, workRoot, rules,
			Exploration.inMemory(concurrency).withPresetQuality(preset.fluvialErosion().quality).withWorkers(workers, workers, workers));
	}

	/**
	 * A lazy overlay over this preset's world with today's preparation behind it and the world's store under it: the store keeps
	 * the landmasses and the player's settings, and the exploration quality follows the preset's unless those settings name one.
	 *
	 * @param cacheTiles decoded raster tiles each opened landmass may hold
	 */
	public static LazyFluvialOverlay overlay(Preset preset, HolderGetter<Noise> noises, long seed, Path workRoot, LocalSeaRules rules, LandmassStore store,
		int cacheTiles) {
		return overlay(preset, noises, seed, workRoot, rules, Exploration.stored(store, preset.fluvialErosion().quality, cacheTiles));
	}

	public static LazyFluvialOverlay overlay(Preset preset, HolderGetter<Noise> noises, long seed, Path workRoot, LocalSeaRules rules, Exploration exploration) {
		ProvisionalLandmassSource source = new ProvisionalLandmassSource(preset, noises, seed, workRoot);
		Levels levels = new Levels(preset.world().properties.terrainScaler(), preset.world().properties.seaLevel);
		return new LazyFluvialOverlay(source.bitmap(), source, rules, levels.worldHeight, exploration);
	}

	/** The world's coarse land, tested as the resolver and the lattice test land. */
	public CoarseLandBitmap bitmap() {
		return this.rule.bitmap();
	}

	/** Resolver runs so far, and their summed time. */
	public long resolves() {
		return this.rule.resolves.sum();
	}

	public long resolveNanos() {
		return this.rule.resolveNanos.sum();
	}

	/** Coarse land nodes the resolver gave to a later start although an earlier start of the cluster holds them. */
	public long overlapNodes() {
		return this.rule.overlapNodes.sum();
	}

	/** The landmasses located so far that more than one start resolved. */
	public List<Variants> variants() {
		return List.copyOf(this.rule.variants);
	}

	/** Coarse land nodes the resolver joined from outside the start's cluster; the cluster rule says there are none. */
	public long escapedNodes() {
		return this.rule.escapedNodes.sum();
	}

	@Override
	public List<Plan> locate(int gridX, int gridZ) {
		return this.rule.locate(gridX, gridZ);
	}

	@Override
	public boolean supportsInPlaceSuspension() {
		return true;
	}

	@Override
	public boolean presetFastMode() {
		return this.preset.fluvialErosion().fastMode;
	}

	@Override
	public Outcome compute(Plan plan, Work work) {
		if (work.profile().isFast()) {
			throw new LandmassUnavailableException("FAST hydrology requires canonical landmass preparation");
		}
		int budget = work.nodeBudget();
		FluvialQuality quality = ExplorationStatus.quality(budget);
		if (quality == null) {
			throw new IllegalArgumentException("Today's preparation computes at the node budget of a quality, not at " + budget);
		}
		String tooLarge = this.rule.tooLargeFor(plan.start(), budget);
		if (tooLarge != null) {
			return new Refused("TOO_LARGE_FOR_BUDGET", tooLarge);
		}
		Preset preset = this.preset.copy();
		preset.fluvialErosion().quality = quality;
		Path root = this.workRoot.resolve(String.format(Locale.ROOT, "landmass-%d_%d-%d", plan.startBlockX(), plan.startBlockZ(), STORE_IDS.incrementAndGet()));
		try {
			HydrologyArtifactStore scratch;
			FluvialPreparationResult result;
			try {
				scratch = new HydrologyArtifactStore(root, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
				FluvialPreparationService service = FluvialPreparationService.legacyReference(scratch, Math.max(1, work.workers()));
				result = service.prepare(FluvialPreparationRequest.legacyReference(preset, this.noises, this.seed,
					new BlockPos(plan.startBlockX(), 0, plan.startBlockZ()), ErosionForcing.PRODUCTION),
					new PreparationWork() {
						@Override
						public int checkpoint(boolean await) {
							return work.checkpoint(await);
						}

						@Override
						public int threadPriority() {
							return work.threadPriority();
						}

						@Override
						public boolean cancelled() {
							return work.cancelled();
						}
					}, progress -> work.progress(progress.stage().name(), progress.totalProgress()));
			} catch (CancellationException stopped) {
				throw stopped;
			} catch (IOException | RuntimeException failure) {
				FluvialPreparationRefusedException refusal = FluvialPreparationRefusedException.find(failure);
				if (refusal != null && refusal.scope() == FluvialPreparationRefusedException.Scope.WORLD && ofTheWorld(refusal.kind())) {
					return new Refused(refusal.kind().name(), String.valueOf(refusal.getMessage()));
				}
				throw new LandmassUnavailableException(String.valueOf(failure.getMessage()), failure);
			}
			IslandReport report = result.islands().getFirst();
			if (!report.lattice().enclosed()) {
				return new Refused("TOO_LARGE_FOR_BUDGET", "the preparation cut the landmass around its start");
			}
			WorldFluvialManifest.IslandEntryV3 entry = result.manifest().island(0);
			StoredForm stored;
			try {
				stored = StoredFormFiles.read(scratch, ArtifactLimits.PREVIEW, entry.rasterKey(), entry.vectorsKey());
			} catch (IOException | RuntimeException unreadable) {
				throw new LandmassUnavailableException("The computed landmass cannot be read back: " + unreadable.getMessage(), unreadable);
			}
			return new Computed(stored, report.storedFormHash(), report.inputContentHash(), true, entry.riverContinents(),
				new Timing(result.elapsedMillis(), report.sampleMillis(), report.solveMillis(), report.writeMillis(), report.verifyMillis()));
		} finally {
			discard(root);
		}
	}

	// The scratch store of one computation is read back into memory before anything keeps the landmass, so nothing needs it
	// afterwards; only files under its own folder are removed, and one that cannot be is left behind.
	static void discard(Path root) {
		if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
			return;
		}
		try (Stream<Path> paths = Files.walk(root)) {
			for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
				if (path.startsWith(root)) {
					Files.deleteIfExists(path);
				}
			}
		} catch (IOException | RuntimeException left) {
			// Left for the player to remove; the world never reads it.
		}
	}

	// Whether a refusal of this kind follows from the world and the settings alone. Heap and the session's terrain table do not;
	// the kinds about the spawn cannot occur here, and if one does it is a fault of this adapter, not a property of the landmass.
	static boolean ofTheWorld(FluvialPreparationRefusedException.Kind kind) {
		return switch (kind) {
			case NO_COASTAL_BASIN, LAND_EXCLUDED, TOO_MANY_RIVER_MAPS, OCEAN_GUARD_BAND_UNPROVED, ISLAND_NOT_ENCLOSED -> true;
			case NOT_ENOUGH_MEMORY, UNSUPPORTED_TERRAIN_TYPES, FULL_MODE_TOO_LARGE, ADAPTIVE_SUPPORT_UNCERTIFIED,
				MODE_OFF, NO_LAND_NEAR_SPAWN, SPAWN_NOT_ON_LAND, SPAWN_NOT_ON_ISLAND -> false;
		};
	}

	@Override
	public void close() {
		this.probe.close();
	}
}
