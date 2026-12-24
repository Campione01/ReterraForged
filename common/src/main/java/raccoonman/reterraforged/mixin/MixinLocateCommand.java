package raccoonman.reterraforged.mixin;

import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Cancellable;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.mojang.datafixers.util.Pair;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.ResourceOrTagArgument;
import net.minecraft.commands.arguments.ResourceOrTagKeyArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.network.chat.Component;
import net.minecraft.server.commands.LocateCommand;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;
import raccoonman.reterraforged.world.worldgen.BiomeLocate;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.LocateSearches;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocate;
import raccoonman.reterraforged.world.worldgen.structure.locate.WantedStructures;

@Mixin(LocateCommand.class)
class MixinLocateCommand {
	@Shadow @Final private static DynamicCommandExceptionType ERROR_BIOME_NOT_FOUND;
	@Shadow @Final private static DynamicCommandExceptionType ERROR_STRUCTURE_NOT_FOUND;

	@Unique
	private static final SimpleCommandExceptionType reterraforged$SEARCH_INCOMPLETE = new SimpleCommandExceptionType(
		Component.translatable("reterraforged.command.locate.incomplete"));
	@Unique
	private static final SimpleCommandExceptionType reterraforged$OCEAN_TIMEOUT = new SimpleCommandExceptionType(
		Component.translatable("reterraforged.command.locate.ocean.timeout"));
	@Unique
	private static final SimpleCommandExceptionType reterraforged$BIOME_UNAVAILABLE = new SimpleCommandExceptionType(
		Component.translatable("reterraforged.command.locate.biome.unavailable"));

	@Unique
	private static SimpleCommandExceptionType reterraforged$biomeFailure(boolean ocean, boolean timedOut) {
		if (!ocean) return reterraforged$SEARCH_INCOMPLETE;
		return timedOut ? reterraforged$OCEAN_TIMEOUT : reterraforged$BIOME_UNAVAILABLE;
	}

	/** Tells the answer with the lines the command itself uses, and returns what the command returns for it. */
	@Unique
	private static int reterraforged$tell(CommandSourceStack source, ResourceOrTagArgument.Result<Biome> biome, BlockPos origin,
			BiomeLocate.Answer answer) {
		if (answer.found() == null) {
			CommandSyntaxException failure = answer.unsettled() ? reterraforged$BIOME_UNAVAILABLE.create()
				: ERROR_BIOME_NOT_FOUND.create(biome.asPrintable());
			source.handleError(failure, false, null);
			return 0;
		}
		int distance = LocateCommand.showLocateResult(source, biome, origin, answer.found(), "commands.locate.biome.success", true,
			answer.elapsed());
		if (answer.unsettled()) {
			source.sendSuccess(() -> Component.translatable("reterraforged.command.locate.biome.unsettled"), false);
		}
		return distance;
	}

	/** {@link #reterraforged$tell} for a structure. */
	@Unique
	private static int reterraforged$tellStructure(CommandSourceStack source, ResourceOrTagKeyArgument.Result<Structure> structure,
			BlockPos origin, StructureLocate.Answer answer) {
		if (answer.found() == null) {
			source.handleError(ERROR_STRUCTURE_NOT_FOUND.create(structure.asPrintable()), false, null);
			return 0;
		}
		int distance = LocateCommand.showLocateResult(source, structure, origin, answer.found(), "commands.locate.structure.success", false,
			answer.elapsed());
		if (answer.unsettled()) {
			source.sendSuccess(() -> Component.translatable("reterraforged.command.locate.structure.unsettled"), false);
		}
		return distance;
	}

	@WrapOperation(method = "locateBiome", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ServerLevel;findClosestBiome3d(Ljava/util/function/Predicate;Lnet/minecraft/core/BlockPos;III)Lcom/mojang/datafixers/util/Pair;"))
	private static Pair<BlockPos, Holder<Biome>> reterraforged$reportIncompleteBiomeSearch(ServerLevel level,
			Predicate<Holder<Biome>> predicate, BlockPos origin, int radius, int horizontalStep, int verticalStep,
			Operation<Pair<BlockPos, Holder<Biome>>> original, @Local(argsOnly = true) CommandSourceStack source,
			@Local(argsOnly = true) ResourceOrTagArgument.Result<Biome> biome,
			@Cancellable CallbackInfoReturnable<Integer> command) throws CommandSyntaxException {
		if (!HydrologySearch.enabled(level)) {
			return original.call(level, predicate, origin, radius, horizontalStep, verticalStep);
		}
		Set<Holder<Biome>> possible = level.getChunkSource().getGenerator().getBiomeSource().possibleBiomes();
		Set<Holder<Biome>> wanted = possible.stream().filter(predicate).collect(Collectors.toUnmodifiableSet());
		LocateSearches.Asker asker = wanted.isEmpty() ? null : LocateSearches.Asker.of(source, level);
		if (asker != null) {
			var question = new BiomeLocate.Question(level, origin, wanted, radius, horizontalStep, verticalStep);
			BiomeLocate.Answer answer = LocateSearches.of(source.getServer()).ask(asker, question, BiomeLocate.search(question),
				late -> reterraforged$tell(source, biome, origin, late));
			if (answer != null && !answer.unsettled()) return answer.found();
			if (answer == null) {
				source.sendSuccess(() -> Component.translatable("reterraforged.command.locate.searching"), false);
				command.setReturnValue(0);
			} else {
				command.setReturnValue(reterraforged$tell(source, biome, origin, answer));
			}
			return null;
		}
		boolean ocean = false;
		try (HydrologySearch.Scope scope = HydrologySearch.open(level, true)) {
			ocean = HydrologySearch.prepareOceanSearch(possible, predicate);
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
			Operation<Pair<BlockPos, Holder<Structure>>> original, @Local(argsOnly = true) CommandSourceStack source,
			@Local(argsOnly = true) ResourceOrTagKeyArgument.Result<Structure> structure,
			@Cancellable CallbackInfoReturnable<Integer> command) throws CommandSyntaxException {
		if (!HydrologySearch.enabled(level)) {
			return original.call(generator, level, structures, origin, radius, skipKnown);
		}
		LocateSearches.Asker asker = LocateSearches.Asker.of(source, level);
		WantedStructures wanted = asker == null ? null : new WantedStructures();
		Pair<BlockPos, Holder<Structure>> found = null;
		boolean incomplete;
		try (HydrologySearch.Scope scope = HydrologySearch.open(level, wanted)) {
			found = original.call(generator, level, structures, origin, radius, skipKnown);
			incomplete = HydrologySearch.incomplete();
		} catch (HydrologySearch.Limit | HydrologySearch.Unavailable ended) {
			incomplete = true;
		}
		if (found != null) return found;
		StructureLocate search = wanted == null ? null : wanted.search(level);
		if (search == null) {
			if (incomplete) throw reterraforged$SEARCH_INCOMPLETE.create();
			return null;
		}
		StructureLocate.Answer answer = LocateSearches.of(source.getServer()).ask(asker, search.question(), search,
			late -> reterraforged$tellStructure(source, structure, origin, late));
		if (answer != null && !answer.unsettled()) return answer.found();
		if (answer == null) {
			source.sendSuccess(() -> Component.translatable("reterraforged.command.locate.searching"), false);
			command.setReturnValue(0);
		} else {
			command.setReturnValue(reterraforged$tellStructure(source, structure, origin, answer));
		}
		return null;
	}
}
