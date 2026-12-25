package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Implements;
import org.spongepowered.asm.mixin.Interface;
import org.spongepowered.asm.mixin.Mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.biome.RTFClimateSampler;

@Mixin(Climate.Sampler.class)
@Implements(@Interface(iface = RTFClimateSampler.class, prefix = "reterraforged$RTFClimateSampler$"))
class MixinClimateSampler {
	private volatile raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup reterraforged$lookup;

	public void reterraforged$RTFClimateSampler$bindSampleLookup(raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup lookup) {
		this.reterraforged$lookup = lookup;
	}

	public raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup reterraforged$RTFClimateSampler$sampleLookup() {
		return this.reterraforged$lookup;
	}

	@org.spongepowered.asm.mixin.Unique
	private volatile raccoonman.reterraforged.world.worldgen.biome.UndergroundBiomeBanding reterraforged$banding;

	public void reterraforged$RTFClimateSampler$bindUndergroundBiomes(raccoonman.reterraforged.world.worldgen.biome.UndergroundBiomeBanding banding) {
		this.reterraforged$banding = banding;
	}

	public raccoonman.reterraforged.world.worldgen.biome.UndergroundBiomeBanding reterraforged$RTFClimateSampler$undergroundBiomes() {
		return this.reterraforged$banding;
	}

	private BlockPos spawnSearchCenter = BlockPos.ZERO;
	private BlockPos spawnPenaltyOrigin = BlockPos.ZERO;
	private RTFClimateSampler.SpawnLand spawnLand;

	public void reterraforged$RTFClimateSampler$setSpawnSearchCenter(BlockPos spawnSearchCenter) {
		this.spawnSearchCenter = spawnSearchCenter;
	}

	public BlockPos reterraforged$RTFClimateSampler$getSpawnSearchCenter() {
		return this.spawnSearchCenter;
	}

	public void reterraforged$RTFClimateSampler$setSpawnPenaltyOrigin(BlockPos spawnPenaltyOrigin) {
		this.spawnPenaltyOrigin = spawnPenaltyOrigin;
	}

	public BlockPos reterraforged$RTFClimateSampler$getSpawnPenaltyOrigin() {
		return this.spawnPenaltyOrigin;
	}

	public void reterraforged$RTFClimateSampler$setSpawnLand(RTFClimateSampler.SpawnLand spawnLand) {
		this.spawnLand = spawnLand;
	}

	public RTFClimateSampler.SpawnLand reterraforged$RTFClimateSampler$getSpawnLand() {
		return this.spawnLand;
	}
}
