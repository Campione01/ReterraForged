package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

/** NeoForge's trunk placers cast what they read to a level. This one has the blocks of whoever extends it and everything else of a real one. */
abstract class DetachedLevel implements LevelReader {
	/** Null only where nobody asks for more than blocks. */
	@Nullable
	private final LevelReader level;

	DetachedLevel(@Nullable LevelReader level) {
		this.level = level;
	}

	@Override
	public ChunkAccess getChunk(int chunkX, int chunkZ, ChunkStatus status, boolean required) {
		return this.level.getChunk(chunkX, chunkZ, status, required);
	}

	@Override
	@Deprecated
	public boolean hasChunk(int chunkX, int chunkZ) {
		return this.level.hasChunk(chunkX, chunkZ);
	}

	@Override
	public int getHeight(Heightmap.Types type, int x, int z) {
		return this.level.getHeight(type, x, z);
	}

	@Override
	public int getSkyDarken() {
		return this.level.getSkyDarken();
	}

	@Override
	public BiomeManager getBiomeManager() {
		return this.level.getBiomeManager();
	}

	@Override
	public Holder<Biome> getUncachedNoiseBiome(int quartX, int quartY, int quartZ) {
		return this.level.getUncachedNoiseBiome(quartX, quartY, quartZ);
	}

	@Override
	public boolean isClientSide() {
		return false;
	}

	@Override
	@Deprecated
	public int getSeaLevel() {
		return this.level.getSeaLevel();
	}

	@Override
	public DimensionType dimensionType() {
		return this.level.dimensionType();
	}

	@Override
	public RegistryAccess registryAccess() {
		return this.level.registryAccess();
	}

	@Override
	public FeatureFlagSet enabledFeatures() {
		return this.level.enabledFeatures();
	}

	@Override
	public WorldBorder getWorldBorder() {
		return this.level.getWorldBorder();
	}

	@Override
	public List<VoxelShape> getEntityCollisions(@Nullable Entity entity, AABB box) {
		return List.of();
	}

	@Override
	public float getShade(Direction side, boolean shaded) {
		return this.level.getShade(side, shaded);
	}

	@Override
	public LevelLightEngine getLightEngine() {
		return this.level.getLightEngine();
	}

	/** A tree that is only being drawn has no block entities. */
	@Override
	@Nullable
	public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(BlockPos pos) {
		return null;
	}
}
