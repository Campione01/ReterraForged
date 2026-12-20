package raccoonman.reterraforged.mixin;

import java.util.function.Predicate;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.mojang.datafixers.util.Pair;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.network.chat.Component;
import net.minecraft.server.commands.LocateCommand;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;

@Mixin(LocateCommand.class)
class MixinLocateCommand {
	@Unique
	private static final SimpleCommandExceptionType reterraforged$SEARCH_INCOMPLETE = new SimpleCommandExceptionType(
		Component.translatable("reterraforged.command.locate.incomplete"));
	@Unique
	private static final SimpleCommandExceptionType reterraforged$OCEAN_TIMEOUT = new SimpleCommandExceptionType(
		Component.translatable("reterraforged.command.locate.ocean.timeout"));
	@Unique
	private static final SimpleCommandExceptionType reterraforged$OCEAN_UNAVAILABLE = new SimpleCommandExceptionType(
		Component.translatable("reterraforged.command.locate.ocean.unavailable"));

	@Unique
	private static SimpleCommandExceptionType reterraforged$biomeFailure(boolean ocean, boolean timedOut) {
		if (!ocean) return reterraforged$SEARCH_INCOMPLETE;
		return timedOut ? reterraforged$OCEAN_TIMEOUT : reterraforged$OCEAN_UNAVAILABLE;
	}

	@WrapOperation(method = "locateBiome", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ServerLevel;findClosestBiome3d(Ljava/util/function/Predicate;Lnet/minecraft/core/BlockPos;III)Lcom/mojang/datafixers/util/Pair;"))
	private static Pair<BlockPos, Holder<Biome>> reterraforged$reportIncompleteBiomeSearch(ServerLevel level,
			Predicate<Holder<Biome>> predicate, BlockPos origin, int radius, int horizontalStep, int verticalStep,
			Operation<Pair<BlockPos, Holder<Biome>>> original) throws CommandSyntaxException {
		if (!HydrologySearch.enabled(level)) {
			return original.call(level, predicate, origin, radius, horizontalStep, verticalStep);
		}
		boolean ocean = false;
		try (HydrologySearch.Scope scope = HydrologySearch.open(level, true)) {
			ocean = HydrologySearch.prepareOceanSearch(level.getChunkSource().getGenerator().getBiomeSource().possibleBiomes(), predicate);
			Pair<BlockPos, Holder<Biome>> found = original.call(level, predicate, origin, radius, horizontalStep, verticalStep);
			if (found == null && HydrologySearch.incomplete()) {
				throw reterraforged$biomeFailure(ocean, HydrologySearch.timedOut()).create();
			}
			return found;
		} catch (HydrologySearch.Limit | HydrologySearch.Unavailable incomplete) {
			throw reterraforged$biomeFailure(ocean, incomplete instanceof HydrologySearch.Limit).create();
		}
	}

	@WrapOperation(method = "locateStructure", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/chunk/ChunkGenerator;findNearestMapStructure(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/HolderSet;Lnet/minecraft/core/BlockPos;IZ)Lcom/mojang/datafixers/util/Pair;"))
	private static Pair<BlockPos, Holder<Structure>> reterraforged$reportIncompleteStructureSearch(ChunkGenerator generator,
			ServerLevel level, HolderSet<Structure> structures, BlockPos origin, int radius, boolean skipKnown,
			Operation<Pair<BlockPos, Holder<Structure>>> original) throws CommandSyntaxException {
		if (!HydrologySearch.enabled(level)) {
			return original.call(generator, level, structures, origin, radius, skipKnown);
		}
		try (HydrologySearch.Scope scope = HydrologySearch.open(level, true)) {
			Pair<BlockPos, Holder<Structure>> found = original.call(generator, level, structures, origin, radius, skipKnown);
			if (found == null && HydrologySearch.incomplete()) {
				throw reterraforged$SEARCH_INCOMPLETE.create();
			}
			return found;
		} catch (HydrologySearch.Limit | HydrologySearch.Unavailable incomplete) {
			throw reterraforged$SEARCH_INCOMPLETE.create();
		}
	}
}
