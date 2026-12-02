package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreparationStage;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBundleVerifier;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationService;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.WaterFootprint;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * The preparation service behind the editor: one preview store, one service and one executor for the screen. A run prepares the
 * frozen preset, opens the published files through FluvialRepository (the same reader the world uses) and hands over a result whose
 * files stay pinned in the store until it is released.
 */
final class RealisticPreparation implements AutoCloseable {
	static final int CACHE_TILES = 96;

	private final Path storeRoot;
	@Nullable
	private HydrologyArtifactStore store;
	@Nullable
	private FluvialPreparationService service;
	@Nullable
	private PreviewHydrologyExecutor executor;
	private final Set<ServiceResult> pinned = new HashSet<>();
	private boolean closed;

	/** The editor's preview store under the game directory: the one HydrologyPreviewCache.open(gameDirectory) clears. */
	static Path previewRoot(Path gameDirectory) {
		return gameDirectory.resolve("cache").resolve("reterraforged").resolve("hydrology-preview");
	}

	RealisticPreparation(Path storeRoot) {
		this.storeRoot = storeRoot.toAbsolutePath().normalize();
	}

	// For tests: a store and service built elsewhere (the service's heap budget can only be injected inside its package).
	RealisticPreparation(HydrologyArtifactStore store, FluvialPreparationService service) {
		this.storeRoot = store.directory().getParent();
		this.store = store;
		this.service = service;
	}

	/** The current request identity, including an exact spawn point only when the player selected it. */
	@Nullable
	static FluvialDraft draft(Preset preset, long seed) {
		if (preset.rivers().hydrologyMode != HydrologyMode.REALISTIC) {
			return null;
		}
		var spawn = preset.world().properties;
		boolean selected = spawn.spawnType == SpawnType.USER_SELECTED;
		return new FluvialDraft(seed, FluvialInputFingerprint.from(preset).value(), FluvialInputFingerprint.settings(preset.fluvialErosion()).value(),
			selected ? spawn.spawnX : 0, selected ? spawn.spawnZ : 0, selected, islands(preset), preset.fluvialErosion().worldPolicy);
	}

	/** The number of islands the service computes for this preset. */
	static int islands(Preset preset) {
		return preset.fluvialErosion().effectiveMaximumComputedIslands(preset.world().continent.continentType);
	}

	/** A computation for one Start: the preset and its noise lookup are frozen now. */
	synchronized FluvialComputation computation(Preset preset, HolderGetter<Noise> noises) {
		if (this.closed) {
			throw new IllegalStateException("The REALISTIC preparation of this editor is closed");
		}
		Preset frozen = preset.copy();
		return new ExecutorFluvialComputation(this.executor(), (draft, cancelled, progress) -> this.run(frozen, noises, draft, cancelled, progress));
	}

	private FluvialResult run(Preset preset, HolderGetter<Noise> noises, FluvialDraft draft, BooleanSupplier cancelled, Consumer<FluvialProgressSnapshot> progress) throws IOException {
		FluvialPreparationService service = this.service();
		FluvialPreparationRequest request = new FluvialPreparationRequest(preset, noises, draft.seed());
		if (!request.inputFingerprint().value().equals(draft.inputFingerprint()) || !FluvialInputFingerprint.settings(preset.fluvialErosion()).value().equals(draft.settingsFingerprint())
			|| islands(request.preset()) != draft.islands() || request.preset().fluvialErosion().worldPolicy != draft.policy()) {
			throw new IllegalStateException("The frozen preset does not match the draft it was started for");
		}
		FluvialPreparationResult prepared = service.prepare(request, cancelled, (value) -> progress.accept(snapshot(value)));
		FluvialRepository.Opened opened;
		try {
			opened = FluvialRepository.open(prepared.storeRoot(), prepared.manifestKey(), FluvialRepository.Identity.of(request.preset(), draft.seed()), CACHE_TILES);
		} catch (Exception unavailable) {
			throw new IOException(unavailable.getMessage(), unavailable);
		}
		return new ServiceResult(service, prepared, opened, request.preset(), noises);
	}

	static FluvialProgressSnapshot snapshot(FluvialPreparationProgress value) {
		return new FluvialProgressSnapshot(value.islandIndex(), value.islandCount(), FluvialPreparationStage.valueOf(value.stage().name()),
			value.stageProgress(), value.totalProgress(), value.elapsedMillis(), value.estimatedRemainingMillis());
	}

	/** The selected-point rule used by Start, against terrain without a fluvial overlay. */
	static boolean selectedSpawnLand(TerrainSurfaceSampler sampler, int x, int z) {
		var sample = new TerrainSurfaceSampler.Sample();
		sampler.sample(x, z, sample);
		return sample.land();
	}

	private synchronized PreviewHydrologyExecutor executor() {
		if (this.executor == null) {
			this.executor = new PreviewHydrologyExecutor();
		}
		return this.executor;
	}

	private synchronized FluvialPreparationService service() throws IOException {
		if (this.service == null) {
			this.store = new HydrologyArtifactStore(this.storeRoot, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
			this.service = new FluvialPreparationService(this.store, Math.clamp(Runtime.getRuntime().availableProcessors() - 2, 1, 16));
		}
		return this.service;
	}

	// The files of every live result stay pinned, so the store's quota never evicts what a preview is still reading.
	private synchronized void pin(ServiceResult result, boolean live) {
		if (live) {
			this.pinned.add(result);
		} else {
			this.pinned.remove(result);
		}
		if (this.store != null) {
			Set<ArtifactKey> keys = new HashSet<>();
			for (ServiceResult each : this.pinned) {
				keys.addAll(each.keys());
			}
			this.store.setPins(keys);
		}
	}

	@Override
	public synchronized void close() {
		this.closed = true;
		if (this.executor != null) {
			this.executor.close();
		}
	}

	final class ServiceResult implements FluvialResult {
		private final FluvialPreparationService service;
		private final FluvialPreparationResult prepared;
		private final FluvialRepository.Opened opened;
		private final FluvialResultIdentity identity;
		private final @Nullable Preset frozenPreset;
		private final @Nullable HolderGetter<Noise> frozenNoises;
		private @Nullable FluvialDraft lastSpawnCheck;
		private boolean lastSpawnAccepted;
		private boolean released;

		ServiceResult(FluvialPreparationService service, FluvialPreparationResult prepared, FluvialRepository.Opened opened) {
			this(service, prepared, opened, null, null);
		}

		ServiceResult(FluvialPreparationService service, FluvialPreparationResult prepared, FluvialRepository.Opened opened,
			@Nullable Preset preset, @Nullable HolderGetter<Noise> noises) {
			this.service = service;
			this.prepared = prepared;
			this.opened = opened;
			this.frozenPreset = preset;
			this.frozenNoises = noises;
			// Editor requests still include quality; the exported world's shaping fingerprint deliberately does not.
			this.identity = new FluvialResultIdentity(prepared.manifestKey().fileName(), Long.toHexString(prepared.manifest().contentHash()), prepared.worldSeed(),
				prepared.inputFingerprint().value(), preset == null ? prepared.settingsFingerprint().value() : FluvialInputFingerprint.settings(preset.fluvialErosion()).value(),
				preset == null ? 1 : islands(preset), preset == null ? FluvialWorldPolicy.FOLLOWS_EXPLORATION : preset.fluvialErosion().worldPolicy);
			RealisticPreparation.this.pin(this, true);
		}

		List<ArtifactKey> keys() {
			WorldFluvialManifest.V3 manifest = this.prepared.manifest();
			List<ArtifactKey> keys = new java.util.ArrayList<>();
			keys.add(manifest.key());
			for (int i = 0; i < manifest.islandCount(); i++) {
				keys.add(manifest.island(i).rasterKey());
				keys.add(manifest.island(i).vectorsKey());
			}
			for (var landmass : this.prepared.canonicalLandmasses().values()) keys.addAll(landmass.geometryKeys());
			return keys;
		}

		FluvialPreparationResult prepared() {
			return this.prepared;
		}

		@Override
		public FluvialResultIdentity identity() {
			return this.identity;
		}

		@Override
		public boolean ownsAnchor(int x, int z) {
			var island = this.opened.overlay().islands().getFirst();
			return overlaps(island, x, z, x, z) && isStoredLand(island, x, z);
		}

		@Override
		public synchronized boolean acceptsSpawn(FluvialDraft draft) {
			if (!draft.selectedSpawn()) return true;
			if (draft.equals(this.lastSpawnCheck)) return this.lastSpawnAccepted;
			boolean accepted = this.ownsAnchor(draft.anchorX(), draft.anchorZ()) && this.isExactSpawnLand(draft.anchorX(), draft.anchorZ());
			this.lastSpawnCheck = draft;
			this.lastSpawnAccepted = accepted;
			return accepted;
		}

		private boolean isExactSpawnLand(int x, int z) {
			if (this.frozenPreset == null || this.frozenNoises == null) return false;
			var context = GeneratorContext.makeUncached(this.frozenPreset, this.frozenNoises, (int) this.identity.seed(), 3, 0, 2, null);
			try {
				return selectedSpawnLand(TerrainSurfaceSampler.heightmap(context.generator.getHeightmap()), x, z);
			} finally {
				context.close();
			}
		}

		@Override
		public FluvialOverlay overlay() {
			return this.opened.overlay();
		}

		@Override
		public boolean waterInFootprint(int minX, int minZ, int maxX, int maxZ) {
			WaterFootprint footprint = new WaterFootprint();
			for (var island : this.opened.overlay().islands()) {
				if (!overlaps(island, minX, minZ, maxX, maxZ)) continue;
				island.reader().footprint(minX, minZ, maxX, maxZ, footprint);
				if (footprint.channel || footprint.lake) return true;
			}
			return false;
		}

		@Override
		public PreviewWater previewWater(Runnable checkCurrent, LongConsumer spend) {
			// Cache release leaves the readers usable. Each frame keeps its own scratch instead of waiting for another frame's lock.
			return new PreviewWaterQuery(this.opened.overlay().islands(), checkCurrent, spend);
		}

		@Override
		public int[] primaryIslandBox() {
			WorldFluvialManifest.IslandEntryV3 island = this.prepared.manifest().island(0);
			return new int[] { island.ownedMinX(), island.ownedMinZ(), island.ownedMaxX(), island.ownedMaxZ() };
		}

		@Override
		public int[] primarySamplingBox() {
			WorldFluvialManifest.IslandEntryV3 island = this.prepared.manifest().island(0);
			return samplingBox(island.originX(), island.originZ(), island.width(), island.height(), island.spacing());
		}

		@Override
		public FluvialBundle bundle() {
			return new FluvialBundle() {
				@Override
				public List<File> files() {
					return List.of();
				}

				@Override
				public void export(Path datapackRoot) throws IOException {
					ServiceResult.this.service.exportBundle(datapackRoot, ServiceResult.this.prepared);
				}

				@Override
				public void verify(Path zip) throws IOException {
					WorldFluvialBundleVerifier.requireZip(zip, ServiceResult.this.prepared.worldSeed(), WorldFluvialBinding.DIMENSION_ID,
						ServiceResult.this.prepared.inputFingerprint(), ServiceResult.this.prepared.settingsFingerprint());
				}
			};
		}

		@Override
		public synchronized void release() {
			if (this.released) {
				return;
			}
			this.released = true;
			this.opened.overlay().release();
			RealisticPreparation.this.pin(this, false);
		}
	}

	/** The blocks a lattice of width x height nodes at this origin and spacing samples, each node covering half a spacing around it. */
	static int[] samplingBox(int originX, int originZ, int width, int height, int spacing) {
		int half = spacing / 2;
		return new int[] { originX - half, originZ - half, (int) Math.min(Integer.MAX_VALUE, originX + (long) (width - 1) * spacing + half),
			(int) Math.min(Integer.MAX_VALUE, originZ + (long) (height - 1) * spacing + half) };
	}

	// The stored OWNED bit also covers the ocean ring; a selected land start must not use that allowance.
	static boolean isStoredLand(RealisticFluvialOverlay.Island island, int x, int z) {
		FluvialReader reader = island.reader();
		var cache = island.tiles();
		if (cache == null) return false;
		var h = reader.header();
		double u = (x - h.originX) / h.spacing, v = (z - h.originZ) / h.spacing;
		int i = (int) Math.floor(u + 0.5), j = (int) Math.floor(v + 0.5);
		if (i < 0 || i >= h.width || j < 0 || j >= h.height) return false;
		if (!reader.owned(x, z)) return false;
		var tile = cache.tile(i / StoredForm.TILE, j / StoredForm.TILE);
		if (tile == null) return false;
		int flag = tile.flags[(j % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + i % StoredForm.TILE + StoredForm.APRON_LO] & 0xFF;
		// Canonical frozen LAND is OWNED | OUTSIDE; OUTSIDE alone still has no owner.
		return (flag & StoredForm.OWNED) != 0 && (flag & StoredForm.OCEAN) == 0;
	}

	private static boolean overlaps(RealisticFluvialOverlay.Island island, int minX, int minZ, int maxX, int maxZ) {
		return maxX >= island.minX() && minX <= island.maxX() && maxZ >= island.minZ() && minZ <= island.maxZ();
	}

	private static final class PreviewWaterQuery implements FluvialResult.PreviewWater {
		private final List<RealisticFluvialOverlay.Island> islands;
		private final Runnable checkCurrent;
		private final LongConsumer spend;
		private final WaterFootprint footprint = new WaterFootprint();
		private final BlockSample sample = new BlockSample();

		private PreviewWaterQuery(List<RealisticFluvialOverlay.Island> islands, Runnable checkCurrent, LongConsumer spend) {
			this.islands = islands;
			this.checkCurrent = checkCurrent;
			this.spend = spend;
		}

		@Override
		public boolean water(float step, int minX, int minZ, int maxX, int maxZ) {
			for (int i = 0; i < this.islands.size(); i++) {
				this.checkCurrent.run();
				var island = this.islands.get(i);
				if (!overlaps(island, minX, minZ, maxX, maxZ)) continue;
				FluvialReader reader = island.reader();
				if (step <= reader.header().spacing) {
					if (this.exact(i, reader, Math.max(minX, island.minX()), Math.max(minZ, island.minZ()),
						Math.min(maxX, island.maxX()), Math.min(maxZ, island.maxZ()))) return true;
				} else {
					this.chargeFootprint(reader, minX, minZ, maxX, maxZ);
					this.checkCurrent.run();
					reader.footprint(minX, minZ, maxX, maxZ, this.footprint);
					if (this.footprint.channel || this.footprint.lake) return true;
				}
			}
			return false;
		}

		private boolean exact(int islandIndex, FluvialReader reader, int minX, int minZ, int maxX, int maxZ) {
			for (long z = minZ; z <= maxZ; z++) {
				for (long x = minX; x <= maxX; x++) {
					this.checkCurrent.run();
					int bx = (int) x, bz = (int) z;
					this.spend.accept(1L + indexedSegments(reader.vectors(), bx, bz));
					// Inland water is decided before the reader's base-dependent bank/sea classification.
					reader.sample(bx, bz, reader.header().seaLevel, this.sample);
					if (FluvialLandform.holdsWater(RealisticFluvialOverlay.landform(this.sample))
						&& !this.earlierOwner(islandIndex, bx, bz)) return true;
				}
			}
			return false;
		}

		private boolean earlierOwner(int islandIndex, int x, int z) {
			for (int i = 0; i < islandIndex; i++) {
				var earlier = this.islands.get(i);
				if (x >= earlier.minX() && x <= earlier.maxX() && z >= earlier.minZ() && z <= earlier.maxZ()) {
					this.checkCurrent.run();
					this.spend.accept(1);
					if (earlier.reader().owned(x, z)) return true;
				}
			}
			return false;
		}

		private void chargeFootprint(FluvialReader reader, int minX, int minZ, int maxX, int maxZ) {
			var h = reader.header();
			long columns = Math.min(h.width, (long) Math.ceil(((long) maxX - minX) / h.spacing) + 4);
			long rows = Math.min(h.height, (long) Math.ceil(((long) maxZ - minZ) / h.spacing) + 4);
			this.spend.accept(2 * columns * rows); // ownership lattice and the lake search including its halo
			ChannelVectors vectors = reader.vectors();
			int x0 = Math.max(0, indexCell(minX, vectors.indexOriginX));
			int z0 = Math.max(0, indexCell(minZ, vectors.indexOriginZ));
			int x1 = Math.min(vectors.cellsX - 1, indexCell(maxX, vectors.indexOriginX));
			int z1 = Math.min(vectors.cellsZ - 1, indexCell(maxZ, vectors.indexOriginZ));
			if (x0 > x1) return;
			for (int z = z0; z <= z1; z++) {
				this.checkCurrent.run();
				int row = z * vectors.cellsX;
				this.spend.accept((long) x1 - x0 + 1 + vectors.cellStart[row + x1 + 1] - vectors.cellStart[row + x0]);
			}
		}

		private static int indexedSegments(ChannelVectors vectors, int x, int z) {
			int i = indexCell(x, vectors.indexOriginX), j = indexCell(z, vectors.indexOriginZ);
			if (i < 0 || i >= vectors.cellsX || j < 0 || j >= vectors.cellsZ) return 0;
			int cell = j * vectors.cellsX + i;
			return vectors.cellStart[cell + 1] - vectors.cellStart[cell];
		}

		private static int indexCell(int block, double origin) {
			return (int) Math.floor((block - origin) / ChannelVectors.INDEX_CELL);
		}
	}
}
