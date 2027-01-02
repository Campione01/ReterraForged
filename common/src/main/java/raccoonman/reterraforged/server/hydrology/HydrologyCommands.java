package raccoonman.reterraforged.server.hydrology;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import java.util.Set;
import java.util.HashSet;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.Control;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Quality;
import raccoonman.reterraforged.server.ExplorationHooks;
import raccoonman.reterraforged.world.worldgen.BiomeAreaCommand;

/** The registration path is independent of the optional REALISTIC server service. */
public final class HydrologyCommands {
	private HydrologyCommands() {
	}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		var status = Commands.literal("status")
			.executes(context -> status(context.getSource(), null))
			.then(Commands.literal("after").requires(ExplorationHooks::hydrologyCanControl)
				.then(Commands.argument("landmass", StringArgumentType.word())
					.executes(context -> status(context.getSource(), StringArgumentType.getString(context, "landmass")))));
		var quality = writable("quality");
		for (Quality value : Quality.values()) {
			quality.then(Commands.literal(value.name().toLowerCase(java.util.Locale.ROOT))
				.executes(context -> control(context.getSource(), new HydrologyControlRequest.SetQuality(value))));
		}
		int limit = HydrologyLimits.WORLD_LIMIT;
		var pregenerate = writable("pregenerate")
			.then(Commands.literal("landmass").then(Commands.argument("landmass", StringArgumentType.word())
				.executes(context -> {
					String id = StringArgumentType.getString(context, "landmass");
					return HydrologyLimits.isLandmassId(id)
						? control(context.getSource(), new HydrologyControlRequest.PregenerateLandmass(id)) : invalid(context.getSource());
				})))
			.then(Commands.literal("at").then(Commands.argument("x", IntegerArgumentType.integer(-limit, limit))
				.then(Commands.argument("z", IntegerArgumentType.integer(-limit, limit))
					.executes(context -> control(context.getSource(), new HydrologyControlRequest.Pregenerate(key(context, 0)))))))
			.then(Commands.literal("radius").then(Commands.argument("x", IntegerArgumentType.integer(-limit, limit))
				.then(Commands.argument("z", IntegerArgumentType.integer(-limit, limit))
					.then(Commands.argument("blocks", IntegerArgumentType.integer(1, HydrologyLimits.MAX_RADIUS))
						.executes(context -> control(context.getSource(),
							new HydrologyControlRequest.Pregenerate(key(context, IntegerArgumentType.getInteger(context, "blocks")))))))))
			.then(Commands.literal("cancel").then(Commands.argument("x", IntegerArgumentType.integer(-limit, limit))
				.then(Commands.argument("z", IntegerArgumentType.integer(-limit, limit))
					.then(Commands.argument("blocks", IntegerArgumentType.integer(0))
						.executes(context -> control(context.getSource(),
							new HydrologyControlRequest.Cancel(key(context, IntegerArgumentType.getInteger(context, "blocks")))))))));
		var export = writable("export")
			.executes(context -> ExplorationHooks.hydrologyCommandExport(context.getSource(), true, Set.of()))
			.then(Commands.literal("selected").then(Commands.argument("landmasses", StringArgumentType.greedyString())
				.executes(context -> exportSelected(context.getSource(), StringArgumentType.getString(context, "landmasses")))));
		var workers = writable("workers").then(Commands.argument("busy", IntegerArgumentType.integer(0))
			.then(Commands.argument("idle", IntegerArgumentType.integer(0))
				.executes(context -> control(context.getSource(), new HydrologyControlRequest.SetWorkers(
					IntegerArgumentType.getInteger(context, "busy"), IntegerArgumentType.getInteger(context, "idle"))))));
		var startAhead = writable("startahead").then(Commands.argument("blocks", IntegerArgumentType.integer(0, HydrologyLimits.MAX_START_AHEAD))
			.executes(context -> control(context.getSource(), new HydrologyControlRequest.SetStartAhead(IntegerArgumentType.getInteger(context, "blocks")))));
		var travel = Commands.literal("travel")
			.then(Commands.literal("cancel").executes(context -> ExplorationHooks.cancelTravel(context.getSource().getPlayerOrException())))
			.then(Commands.argument("dimension", DimensionArgument.dimension()).requires(ExplorationHooks::hydrologyCanControl)
				.then(Commands.argument("position", Vec3Argument.vec3()).executes(HydrologyCommands::travel)));
		dispatcher.register(Commands.literal("rtf").then(BiomeAreaCommand.locate()).then(Commands.literal("hydrology")
			.then(status).then(pregenerate).then(workers).then(startAhead).then(quality).then(travel).then(export)
			.then(writable("pause").executes(context -> control(context.getSource(), new HydrologyControlRequest.SetPaused(true))))
			.then(writable("resume").executes(context -> control(context.getSource(), new HydrologyControlRequest.SetPaused(false))))));
	}

	private static int exportSelected(CommandSourceStack source, String argument) {
		var ids = new HashSet<String>();
		for (String id : argument.strip().split("\\s+")) {
			if (!HydrologyLimits.isLandmassId(id) || !ids.add(id)) return invalid(source);
		}
		return ExplorationHooks.hydrologyCommandExport(source, false, Set.copyOf(ids));
	}

	private static int travel(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		var player = context.getSource().getPlayerOrException();
		var level = DimensionArgument.getDimension(context, "dimension");
		var point = Vec3Argument.getVec3(context, "position");
		if (!WorldArrivals.validPosition(level, point)) return invalid(context.getSource());
		int admitted = ExplorationHooks.queueTravel(player, level, point);
		if (admitted >= 0) return admitted;
		return player.teleportTo(level, point.x(), point.y(), point.z(), Set.of(), player.getYRot(), player.getXRot()) ? 1 : 0;
	}

	private static LiteralArgumentBuilder<CommandSourceStack> writable(String name) {
		return Commands.literal(name).requires(ExplorationHooks::hydrologyCanControl);
	}

	private static RequestKey key(CommandContext<CommandSourceStack> context, int radius) {
		return new RequestKey(IntegerArgumentType.getInteger(context, "x"), IntegerArgumentType.getInteger(context, "z"), radius);
	}

	private static int status(CommandSourceStack source, String after) {
		if (after != null && !HydrologyLimits.isLandmassId(after)) {
			return invalid(source);
		}
		return ExplorationHooks.hydrologyCommandStatus(source, after);
	}

	private static int control(CommandSourceStack source, Control control) {
		return ExplorationHooks.hydrologyCommandControl(source, control);
	}

	private static int invalid(CommandSourceStack source) {
		source.sendFailure(Component.literal("Hydrology INVALID"));
		return 0;
	}
}
