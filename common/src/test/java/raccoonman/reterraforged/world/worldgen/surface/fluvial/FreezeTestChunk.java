package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.lang.reflect.Proxy;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/** Stand-in for the mixed-in field in the ordinary, untransformed JUnit fixture. */
public final class FreezeTestChunk extends ProtoChunk implements FluvialFreezeProtection.Slot {
	private FluvialFreezeProtection protection;

	public FreezeTestChunk(ChunkPos pos, Holder<Biome> plains) {
		super(pos, UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), registry(plains).freeze(), null);
	}

	private static MappedRegistry<Biome> registry(Holder<Biome> plains) {
		var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		registry.register(Biomes.PLAINS, plains.value(), RegistrationInfo.BUILT_IN);
		return registry;
	}

	@Override
	public FluvialFreezeProtection reterraforged$freezeProtection() {
		return this.protection;
	}

	@Override
	public void reterraforged$setFreezeProtection(FluvialFreezeProtection protection) {
		this.protection = protection;
	}

	@Override
	public BlockState setBlockState(BlockPos pos, BlockState state, boolean moving) {
		BlockState old = super.setBlockState(pos, state, moving);
		if (!state.is(Blocks.WATER)) {
			FluvialFreezeProtection.discard(this, pos);
		}
		return old;
	}

	public WorldGenLevel reader() {
		return (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(), new Class<?>[] { WorldGenLevel.class },
			(proxy, method, args) -> switch (method.getName()) {
				case "getChunk" -> {
					if (args.length != 4 || args[2] != ChunkStatus.EMPTY || (boolean) args[3]) {
						throw new AssertionError("weather must use an existing chunk");
					}
					yield (int) args[0] == this.getPos().x && (int) args[1] == this.getPos().z ? this : null;
				}
				case "getBlockState" -> this.getBlockState((BlockPos) args[0]);
				case "getFluidState" -> this.getFluidState((BlockPos) args[0]);
				case "isWaterAt" -> this.getFluidState((BlockPos) args[0]).is(FluidTags.WATER);
				case "getMinBuildHeight" -> this.getMinBuildHeight();
				case "getMaxBuildHeight" -> this.getMaxBuildHeight();
				case "getBrightness" -> 0;
				default -> throw new AssertionError(method);
			});
	}
}
