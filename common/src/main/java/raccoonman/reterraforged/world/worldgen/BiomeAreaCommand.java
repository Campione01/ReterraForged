package raccoonman.reterraforged.world.worldgen;

import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ResourceOrTagKeyArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.world.worldgen.LocateSearches.Asker;
import raccoonman.reterraforged.world.worldgen.LocateSearches.Presence;

/** An explicit square of one biome, independent of the hydrology switch and vanilla's single-point locate. */
public final class BiomeAreaCommand {
	private static final String KEY = "reterraforged.command.locate.area.";
	private static final DynamicCommandExceptionType UNKNOWN = new DynamicCommandExceptionType(name ->
		Component.translatableWithFallback(KEY + "unknown", "Unknown biome or empty biome tag %s", name));

	private BiomeAreaCommand() {}

	/** Server command registration, below /rtf. The optional side is in blocks. */
	public static LiteralArgumentBuilder<CommandSourceStack> locate() {
		return Commands.literal("locate").requires(source -> source.hasPermission(2))
			.then(Commands.literal("cancel").executes(context -> cancel(context.getSource())))
			.then(Commands.literal("biome")
				.then(Commands.argument("biome", ResourceOrTagKeyArgument.resourceOrTagKey(Registries.BIOME))
					.executes(context -> start(context, BiomeAreaLocate.DEFAULT_SIDE_BLOCKS))
					.then(Commands.argument("side", IntegerArgumentType.integer(1, BiomeAreaLocate.MAX_SIDE_BLOCKS))
						.executes(context -> start(context, IntegerArgumentType.getInteger(context, "side"))))));
	}

	private static int start(CommandContext<CommandSourceStack> context, int side) throws CommandSyntaxException {
		var source = context.getSource();
		var level = source.getLevel();
		Asker asker = Asker.of(source, level);
		if (asker == null) return unsupported(source);
		var target = ResourceOrTagKeyArgument.getResourceOrTagKey(context, "biome", Registries.BIOME, UNKNOWN);
		var wanted = wanted(level.registryAccess().registryOrThrow(Registries.BIOME), target);
		if (wanted.isEmpty()) throw UNKNOWN.create(target.asPrintable());
		var server = source.getServer();
		var commands = server.getCommands();
		var chunks = level.getChunkSource();
		var state = chunks.randomState();
		var biomes = chunks.getGenerator().getBiomeSource();
		// A reload replaces the command dispatcher even if the level, registry and biome holders survive.
		var current = new Asker(asker.identity(), source, during(asker.presence(), () ->
			server.getCommands() == commands && server.getLevel(level.dimension()) == level && chunks.randomState() == state
				&& chunks.getGenerator().getBiomeSource() == biomes));
		var question = new BiomeAreaLocate.Question(level, BlockPos.containing(source.getPosition()), wanted, side);
		var answer = LocateSearches.of(server).ask(current, question, new BiomeAreaLocate(question, biomes, state),
			late -> tell(source, late));
		if (answer != null) return tell(source, answer);
		source.sendSuccess(() -> Component.translatableWithFallback(KEY + "searching",
			"Searching for a biome area. Use /rtf locate cancel to stop."), false);
		return 1;
	}

	static Supplier<Presence> during(Supplier<Presence> asker, BooleanSupplier sameWorld) {
		return () -> {
			Presence presence = asker.get();
			return presence == Presence.HERE && !sameWorld.getAsBoolean() ? Presence.WORLD_REPLACED : presence;
		};
	}

	static Set<ResourceKey<Biome>> wanted(Registry<Biome> registry, ResourceOrTagKeyArgument.Result<Biome> target) {
		return target.unwrap().map(id -> registry.containsKey(id) ? Set.of(id) : Set.of(),
			tag -> registry.getTag(tag).stream().flatMap(HolderSet::stream).map(Holder::unwrapKey)
				.flatMap(Optional::stream).collect(Collectors.toUnmodifiableSet()));
	}

	private static int cancel(CommandSourceStack source) {
		Asker asker = Asker.of(source, source.getLevel());
		if (asker == null) return unsupported(source);
		if (!LocateSearches.of(source.getServer()).cancelAreas(asker)) {
			source.sendFailure(Component.translatableWithFallback(KEY + "none", "You have no biome area search in progress."));
			return 0;
		}
		source.sendSuccess(BiomeAreaCommand::cancelled, false);
		return 1;
	}

	static Component cancelled() {
		return Component.translatableWithFallback(KEY + "cancelled", "Biome area search cancelled.");
	}

	private static int unsupported(CommandSourceStack source) {
		source.sendFailure(Component.translatableWithFallback(KEY + "source", "Run this command as a player or from the server console."));
		return 0;
	}

	private static int tell(CommandSourceStack source, BiomeAreaLocate.Answer answer) {
		if (answer.timedOut()) {
			source.sendFailure(Component.translatableWithFallback(KEY + "timeout", "Biome area search timed out after %s seconds.",
				BiomeAreaLocate.TIMEOUT_SECONDS));
			return 0;
		}
		var hit = answer.hit();
		if (hit == null) {
			source.sendFailure(answer.unsettled() ? Component.translatableWithFallback(KEY + "incomplete",
				"No matching area found. Some terrain is not loaded yet.")
				: Component.translatableWithFallback(KEY + "missed", "No matching area found at the sampled locations."));
			return 0;
		}
		var point = hit.position();
		source.sendSuccess(() -> Component.translatableWithFallback(KEY + "found", "Found %s at [%s, %s, %s].",
			hit.id().location().toString(), point.getX(), point.getY(), point.getZ()), false);
		if (answer.unsettled()) {
			source.sendSuccess(() -> Component.translatableWithFallback(KEY + "provisional",
				"That terrain is not loaded yet; the biome there may differ."), false);
		}
		return 1;
	}
}
