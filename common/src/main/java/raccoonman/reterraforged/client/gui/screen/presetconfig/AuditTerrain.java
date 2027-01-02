package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.config.PerformanceConfig;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.biome.territory.ManagedClimate;
import raccoonman.reterraforged.world.worldgen.biome.territory.SurfaceBiomes;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler.Field;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/** One editor worker. Coordinates are quarts, except for the block height returned by {@link #surfaceY}. */
final class AuditTerrain implements AutoCloseable {
	private final BooleanSupplier cancelled;
	private final PerformanceConfig config;
	private final GeneratorContext terrain;
	private final @Nullable PreviewBiomes.Audit biomes;
	private final long caveSeed;
	private final Cell surface = new Cell.WaterSample();
	private @Nullable Tile current;
	private @Nullable Tile.Chunk chunk;
	private Climate.Sampler sampler;
	private boolean closed;

	/** Before the first solve the editor has no authoritative water, even if a live world's lazy reader is present. */
	static boolean published(@Nullable FluvialOverlay overlay) {
		return overlay != null && !(overlay instanceof FluvialOverlay.Lazy) && !(overlay.searchOwner() instanceof FluvialOverlay.Lazy);
	}

	/** The caller holds the published overlay for the whole pass. A live world's lazy reader must never be asked to prepare terrain here. */
	static AuditTerrain open(Preset preset, HolderGetter<Noise> noises, RegistryAccess registries, long seed, @Nullable PreviewBiomes biomes,
			@Nullable FluvialOverlay overlay, BooleanSupplier cancelled) {
		if (cancelled.getAsBoolean()) throw new CancellationException();
		if (preset.rivers().hydrologyMode != HydrologyMode.REALISTIC || !published(overlay)) overlay = null;
		var config = PerformanceConfig.read(PerformanceConfig.DEFAULT_FILE_PATH).resultOrPartial(RTFCommon.LOGGER::error).orElseGet(PerformanceConfig::makeDefault);
		return new AuditTerrain(preset, noises, seed, biomes == null ? null : biomes.audit(preset, registries, seed), overlay, cancelled, config);
	}

	private AuditTerrain(Preset preset, HolderGetter<Noise> noises, long seed, @Nullable PreviewBiomes.Audit biomes,
			@Nullable FluvialOverlay overlay, BooleanSupplier cancelled, PerformanceConfig config) {
		this.cancelled = cancelled;
		this.biomes = biomes;
		this.caveSeed = ManagedClimate.caveSeed(seed);
		this.config = config;
		this.check();
		this.terrain = GeneratorContext.makeCached(preset, noises, seed, config.tileSize(), config.batchCount(), false, overlay);
		this.terrain.generator.setExecutor(batch -> {
			this.check();
			batch.run();
		});
	}

	AuditTerrain fork() {
		return new AuditTerrain(this.terrain.preset, this.terrain.noiseLookup, this.terrain.worldSeed(), this.biomes,
			this.terrain.fluvialOverlay(), this.cancelled, this.config);
	}

	/** The editor wraps the published overlay to supply lake temperatures. The owner knows all the islands. */
	List<HydrologyBounds> islands() {
		var overlay = this.terrain.fluvialOverlay();
		if (overlay == null || !(overlay.searchOwner() instanceof RealisticFluvialOverlay land)) return List.of();
		return land.islands().stream().map(i -> new HydrologyBounds(i.minX(), i.minZ(), i.maxX(), i.maxZ())).toList();
	}

	int tileSide() {
		return 4 << this.config.tileSize();
	}

	BlockPos origin() {
		return this.terrain.preset.world().properties.spawnType.getSearchCenter(this.terrain);
	}

	int surfaceY(int quartX, int quartZ) {
		var tile = this.tile(quartX, quartZ);
		if (tile == null) throw new IllegalStateException("No settled terrain in this tile");
		tile.read(QuartPos.toBlock(quartX), QuartPos.toBlock(quartZ), this.surface);
		var levels = this.terrain.levels;
		return levels.scale(Math.max(this.surface.height, Math.max(levels.water, this.surface.fluvialWaterLevel)));
	}

	boolean sourceKnown() {
		return this.biomes != null && this.biomes.known();
	}

	boolean waterKnown(int quartX, int quartZ) {
		return this.tile(quartX, quartZ) != null;
	}

	boolean authoritative(int quartX, int quartZ) {
		return this.sourceKnown() && this.waterKnown(quartX, quartZ);
	}

	@Nullable
	ResourceKey<Biome> biome(int quartX, int quartY, int quartZ) {
		if (this.biomes == null) return null;
		var tile = this.tile(quartX, quartZ);
		if (tile == null) return null;
		Tile.Chunk reader = tile.getChunkReader(quartX >> 2, quartZ >> 2);
		if (this.chunk != reader) {
			this.sampler = this.sampler(this.terrain, reader, this.biomes.land());
			this.chunk = reader;
		}
		return SurfaceBiomes.resolve(quartX, quartY, quartZ, this.sampler, this.biomes.chain()).unwrapKey().orElse(null);
	}

	/** The chunk reader has the filtered centre, its padded site vote and the same neighbouring ground as generation. */
	private Climate.Sampler sampler(GeneratorContext context, Tile.Chunk reader, @Nullable SurfaceBiomes land) {
		var cache = new CellSampler.Cache2d();
		Function<Field, DensityFunction> field = key -> new CellSampler(() -> context.lookup, key).new CacheChunk(reader, cache, reader.getChunkX(), reader.getChunkZ());
		var climate = PreviewBiomes.climate(context.preset, field);
		if (!context.preset.managesBiomes()) return climate;
		var place = new ManagedClimate.Place(field.apply(Field.TERRITORY), field.apply(Field.BIOME_REGION), field.apply(Field.LAND),
			field.apply(Field.FORMATION), field.apply(Field.WARMTH), field.apply(Field.HEIGHT));
		return ManagedClimate.inChunk(climate, land, place, this.caveSeed);
	}

	/** A worker finishes every column before releasing its one native tile. Never generate an unsettled tile. */
	private @Nullable Tile tile(int quartX, int quartZ) {
		int tx = Math.floorDiv(quartX, this.tileSide()), tz = Math.floorDiv(quartZ, this.tileSide());
		if (this.current != null && this.current.getX() == tx && this.current.getZ() == tz) return this.current;
		this.check();
		if (this.current != null) {
			this.terrain.cache.drop(this.current.getX(), this.current.getZ());
			this.chunk = null;
			this.sampler = null;
			this.current = null;
		}
		FluvialOverlay overlay = this.terrain.fluvialOverlay();
		if (overlay == null) {
			if (this.terrain.preset.rivers().hydrologyMode == HydrologyMode.REALISTIC) return null;
			return this.current = this.terrain.cache.provide(tx, tz);
		}
		var bounds = this.terrain.generator.hydrologyFootprint(tx, tz);
		try (var lease = overlay.retainRange(bounds.minX(), bounds.minZ(), bounds.maxX(), bounds.maxZ())) {
			var status = overlay.classifyRange(bounds.minX(), bounds.minZ(), bounds.maxX(), bounds.maxZ());
			if (status == FluvialOverlay.RangeStatus.NEEDS_PREPARATION || !this.covered(overlay, bounds)) return null;
			return this.current = this.terrain.cache.provide(tx, tz);
		}
	}

	/** An island set can be complete for the preview while exploration can still add water in the filter margin. */
	private boolean covered(FluvialOverlay overlay, HydrologyBounds bounds) {
		for (int z = bounds.minZ(); z <= bounds.maxZ(); z++) {
			this.check();
			for (int x = bounds.minX(); x <= bounds.maxX(); x++) {
				if (!overlay.owns(x, z)) return false;
			}
		}
		return true;
	}

	private void check() {
		if (this.closed || this.cancelled.getAsBoolean()) throw new CancellationException();
	}

	@Override
	public void close() {
		if (this.closed) return;
		this.closed = true;
		this.current = null;
		this.chunk = null;
		this.sampler = null;
		GeneratorContext.closeQuietly(this.terrain);
	}
}
