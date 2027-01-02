package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.config.PerformanceConfig;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * Samples the land the preview draws. The flat and the 3D preview take the same samples, so the land one of them has shown is there for the
 * other one, as long as nothing it was made from has changed. Client thread.
 */
final class PreviewTerrain {
	/** Samples along one side of a frame. */
	static final int SIZE = PreviewScale.MAP_SAMPLE_RESOLUTION;

	/** What a frame of land is made from. {@code revision} counts the changes of the settings and of the seed. */
	record Key(long revision, RegistryAccess.Frozen registries,String overlay, int centerX, int centerZ, float sampleScale) {
	}

	/** @param biomes made with the tile for a view that shows them, which is {@code biomesView}; both null for any other view */
	record Land(Key key, Tile tile, @Nullable BiomeMap biomes, @Nullable RenderMode biomesView, boolean solid) {
		@Nullable
		BiomeMap biomes(RenderMode view) {
			return this.biomesView == view ? this.biomes : null;
		}

		private boolean serves(Key key, RenderMode view, boolean solid) {
			return this.key.equals(key) && (!view.showsBiomes() || this.biomesView == view && (view != RenderMode.ATLAS || this.solid == solid));
		}
	}

	private record Edit(long revision, RegistryAccess.Frozen registries) {
	}

	/**
	 * What every frame between two edits is made from. {@code preset} is a copy that no setting writes to, {@code searchCentre} the block
	 * where the search for the spawn begins, for a preset that searches it.
	 */
	private record Basis(Edit edit, Preset preset, HolderGetter<Noise> noises, long seed, int batchCount, PreviewPan.Centre searchCentre) {
	}

	private final PresetConfigScreen screen;
	private final Supplier<BiomeModMap.Source> mods;
	// Making the noises of a preset takes longer than a frame of the game may.
	private final LatestInBackground<Edit, Basis> basis = new LatestInBackground<>(ThreadPools.BACKGROUND, task -> Minecraft.getInstance().execute(task));
	private long revision;
	@Nullable
	private Land flat, solid;

	/** @param mods what the map of the biome mods is drawn from; gives null while there is none */
	PreviewTerrain(PresetConfigScreen screen, Supplier<BiomeModMap.Source> mods) {
		this.screen = screen;
		this.mods = mods;
	}

	/** The settings, the seed or the whole preset are others now. */
	void changed() {
		this.revision++;
	}

	private Edit edit() {
		return new Edit(this.revision, this.screen.getSettings().worldgenLoadContext());
	}

	/** Whether {@link #request} answers for the settings as they are now. */
	boolean prepared() {
		return this.basis.isFrom(this.edit());
	}

	/** Whether this land is that of the settings as they are now. The land on display is that of earlier ones until theirs is there, and stays so where theirs has failed. */
	boolean isCurrent(Land land) {
		return new Edit(land.key().revision(), land.key().registries()).equals(this.edit());
	}

	/**
	 * Before {@link #request}. Settings that change again meanwhile do not hold {@code ready} back: the land is then that of the settings
	 * at the time of this call.
	 *
	 * @param ready called at once where nothing has changed; called again before it has been, only the last one counts
	 */
	void prepare(Runnable ready, Consumer<Throwable> failed) {
		Edit edit = this.edit();
		if (this.basis.isFrom(edit)) {
			this.basis.ask(edit, () -> null, ready, failed);
			return;
		}
		Preset preset = this.screen.editedPreset().copy();
		long seed = this.screen.seed();
		PreviewPan.Centre before = this.basis.get() == null ? new PreviewPan.Centre(0, 0) : this.basis.get().searchCentre();
		this.basis.ask(edit, () -> makeBasis(edit, preset, seed, before), ready, failed);
	}

	private static Basis makeBasis(Edit edit, Preset preset, long seed, PreviewPan.Centre searchCentreBefore) {
		HolderLookup.Provider provider = preset.buildPatch(edit.registries());
		HolderGetter<Noise> noises = provider.lookupOrThrow(RTFRegistries.NOISE);
		int batchCount = PerformanceConfig.read(PerformanceConfig.DEFAULT_FILE_PATH)
			.resultOrPartial(RTFCommon.LOGGER::error)
			.orElseGet(PerformanceConfig::makeDefault).batchCount();
		SpawnType type = preset.world().properties.spawnType;
		PreviewPan.Centre searchCentre = searchCentreBefore;
		if (type != SpawnType.USER_SELECTED) {
			GeneratorContext context = makeContext(preset, noises, seed, batchCount, ThreadPools.BACKGROUND, null);
			try {
				BlockPos center = type.getSearchCenter(context);
				searchCentre = new PreviewPan.Centre(center.getX(), center.getZ());
			} finally {
				GeneratorContext.closeQuietly(context);
			}
		}
		return new Basis(edit, preset, noises, seed, batchCount, searchCentre);
	}

	void close() {
		this.basis.forget();
	}

	/** This land is on display. */
	void shown(boolean isometric, Land land) {
		if (isometric) this.solid = land;
		else this.flat = land;
	}

	/** Where the spawn is, or where the search for it begins, as of the last {@link #prepare}. */
	PreviewPan.Centre spawn() {
		WorldSettings.Properties properties = this.screen.editedPreset().world().properties;
		if (properties.spawnType == SpawnType.USER_SELECTED) return new PreviewPan.Centre(properties.spawnX, properties.spawnZ);
		Basis basis = this.basis.get();
		return basis == null ? new PreviewPan.Centre(0, 0) : basis.searchCentre();
	}

	/** A frame of land in this view, after {@link #prepare}. */
	Request request(RenderMode view, boolean solid) {
		return new Request(view, solid);
	}

	final class Request {
		private final RenderMode view;
		private final boolean solid;
		private final Basis basis = Objects.requireNonNull(PreviewTerrain.this.basis.get(), "asked for land before it was prepared");
		private final String overlay = PreviewTerrain.this.screen.fluvialCoordinator().drawnIdentity();
		@Nullable
		private final FluvialResult result = PreviewTerrain.this.screen.fluvialCoordinator().drawnResult();

		private Request(RenderMode view, boolean solid) {
			this.view = view;
			this.solid = solid;
		}

		RenderMode view() {
			return this.view;
		}

		RegistryAccess.Frozen registries() {
			return this.basis.edit().registries();
		}

		long revision() {
			return this.basis.edit().revision();
		}

		/** The settings this land is made from; read only. */
		Preset preset() {
			return this.basis.preset();
		}

		long seed() {
			return this.basis.seed();
		}

		/** The identity of the computed result this land is made with. */
		String overlay() {
			return this.overlay;
		}

		@Nullable
		FluvialResult result() {
			return this.result;
		}

		/** The land around a block, at once where a preview shows it already. The session's generation is this frame's. */
		CompletableFuture<Land> land(PreviewSession session, long generation, ReadyPreviewHold hold, int centerX, int centerZ, float sampleScale) {
			PreviewTerrain terrain = PreviewTerrain.this;
			var key = new Key(this.basis.edit().revision(), this.registries(), this.overlay, centerX, centerZ, sampleScale);
			for (Land known : new Land[] { terrain.flat, terrain.solid }) {
				if (known != null && known.serves(key, this.view, this.solid)) return CompletableFuture.completedFuture(known);
			}
			GeneratorContext context = makeContext(this.preset(), this.basis.noises(), this.seed(), this.basis.batchCount(), ThreadPools.BACKGROUND, this.fluvialOverlay());
			try {
				context.generator.setExecutor(hold.executor(session.executor(generation, ThreadPools.BACKGROUND)));
				CompletableFuture<Tile> tile = context.generator.generateZoomed(centerX, centerZ, sampleScale, false);
				CompletableFuture<BiomeMap> biomes = this.biomes(session, generation, tile, context, centerX, centerZ, sampleScale);
				// The context lives until the last work on it has ended or a newer frame has cancelled it.
				CompletableFuture<?> last = biomes == null ? tile : biomes;
				session.track(generation, last, () -> GeneratorContext.closeQuietly(context));
				if (biomes == null) return tile.thenApply(made -> new Land(key, made, null, null, this.solid));
				return tile.thenCombine(biomes, (made, map) -> new Land(key, made, map, this.view, this.solid));
			} catch (RuntimeException failure) {
				GeneratorContext.closeQuietly(context);
				throw failure;
			}
		}

		@Nullable
		private CompletableFuture<BiomeMap> biomes(PreviewSession session, long generation, CompletableFuture<Tile> frame, GeneratorContext context, int centerX, int centerZ,
			float sampleScale) {
			if (!this.view.showsBiomes()) return null;
			Preset preset = context.preset;
			var heightmap = context.lookup.getHeightmap();
			var levels = PreviewHeights.of(preset.world().properties).levels();
			BooleanSupplier current = () -> session.isCurrent(generation);
			if (this.view == RenderMode.BIOME_MOD) {
				BiomeModMap.Source mods = PreviewTerrain.this.mods.get();
				return mods == null ? null : session.then(generation, frame, ThreadPools.BACKGROUND,
					tile -> BiomeModMap.of(tile, tile.getBlockSize().size(), levels, mods.overview().placement(preset, heightmap), mods, current));
			}
			var samples = ReadyPreviewBase.Viewport.ofTile(centerX, centerZ, sampleScale, SIZE);
			if (this.view == RenderMode.ATLAS) {
				var colors = PreviewTerrain.this.screen.biomeOverview().atlas(this.registries(), this.preset());
				var known = this.knownBiomes();
				int depth = preset.oceanDepth();
				return session.then(generation, frame, CompletableFuture.allOf(colors, known), ThreadPools.BACKGROUND, (tile, ready) -> {
					var biomes = known.join();
					BiomeMap.Places places = biomes == null ? (cell, x, z) -> null : biomes.places(preset, heightmap, samples);
					return BiomeMap.atlas(tile, tile.getBlockSize().size(), levels, places, colors.join().get(), current, sampleScale, this.solid, depth);
				});
			}
			return session.then(generation, frame, this.knownBiomes(), ThreadPools.BACKGROUND, (tile, known) -> {
				if (known == null) return null;
				var places = known.places(preset, heightmap, samples);
				int size = tile.getBlockSize().size();
				return BiomeMap.of(tile, size, levels, places, known.colors(), current);
			});
		}

		private CompletableFuture<PreviewBiomes> knownBiomes() {
			return PreviewTerrain.this.screen.biomeOverview().biomes(this.registries());
		}

		@Nullable
		private FluvialOverlay fluvialOverlay() {
			var coordinator = PreviewTerrain.this.screen.fluvialCoordinator();
			if (!this.view.showsBiomes()) return coordinator.drawnOverlay();
			CompletableFuture<PreviewBiomes> known = this.knownBiomes();
			return coordinator.drawnOverlay(() -> {
				PreviewBiomes biomes = known.join();
				return biomes == null ? null : biomes.lakeLand(this.preset());
			});
		}
	}

	// Preview tiles run on the pool for contexts that only predict terrain, through the executor of their request. The overlay is
	// always passed explicitly: the overload without it would take the overlay of a running server level with an equal preset.
	static GeneratorContext makeContext(Preset preset, HolderGetter<Noise> noises, long seed, int batchCount, Executor executor, @Nullable FluvialOverlay overlay) {
		GeneratorContext context = GeneratorContext.makeUncached(preset, noises, seed, PreviewScale.MAP_TILE_FACTOR, 0, batchCount, overlay);
		context.generator.setExecutor(executor);
		return context;
	}
}
