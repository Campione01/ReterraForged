package raccoonman.reterraforged.server.hydrology;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.mojang.brigadier.CommandDispatcher;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.server.ExplorationHooks;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import sun.misc.Unsafe;

/** Run in a fresh guarded JVM with -Xlog:class+load=info:file=classload.txt. No server startup or player login. */
public final class HydrologyFlatClassLoadProbe {
	private HydrologyFlatClassLoadProbe() {
	}

	public static void main(String[] args) throws Exception {
		TestContexts.bootstrapMinecraft();
		var preset = VanillaRegistries.createLookup().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT).value();
		if (!(preset.overworld().orElseThrow().generator() instanceof FlatLevelSource flat)) {
			throw new AssertionError("The fixture did not use the vanilla FLAT preset");
		}
		int height = flat.getBaseHeight(0, 0, Heightmap.Types.WORLD_SURFACE_WG, LevelHeightAccessor.create(-64, 384), null);
		if (height <= -64) {
			throw new AssertionError("The FLAT column did not contain terrain");
		}
		checkCommands();
		checkViewUnavailable();
		// ExplorationHooks retains its listener after a REALISTIC world closes.
		ExplorationHooks.install(new ExplorationHooks.Listener() {
			@Override public void serverTick(MinecraftServer server) { }
			@Override public void paused(MinecraftServer server, boolean paused) { }
			@Override public void portal(Entity entity, Level level) { }
			@Override public void teleport(Entity entity, ServerLevel target, double x, double z) { }
		});
		checkCommands();
		checkViewUnavailable();

		String serverPackage = "raccoonman.reterraforged.server.hydrology.";
		String registration = serverPackage + "HydrologyCommands";
		String probe = HydrologyFlatClassLoadProbe.class.getName();
		List<String> loaded;
		try (var lines = Files.lines(Path.of("classload.txt"))) {
			loaded = lines.filter(line -> line.contains(serverPackage) && line.contains(" source: "))
				.map(line -> line.substring(line.indexOf(serverPackage), line.indexOf(" source: ")))
				.filter(name -> !name.equals(probe) && !name.startsWith(probe + "$")).distinct().toList();
		}
		if (!loaded.contains(registration) || loaded.stream().anyMatch(name ->
			!name.equals(registration) && !name.startsWith(registration + "$$Lambda"))) {
			throw new AssertionError("FLAT hydrology server classes " + loaded);
		}
		System.out.println("FLAT class load passed: registration only, baseHeight=" + height + ", unbound commands and view unavailable");
	}

	private static void checkViewUnavailable() {
		List<HydrologyUpdate> updates = new ArrayList<>();
		ExplorationHooks.hydrologyStatus(null, new HydrologyStatusRequest(1, HydrologyStatusRequest.Action.OPEN, null, List.of(), false), updates::add);
		if (updates.size() != 1 || !(updates.getFirst().body() instanceof HydrologyUpdate.Availability availability)
			|| availability.availability() != HydrologyAvailability.WORLD_UNAVAILABLE) {
			throw new AssertionError("An unbound FLAT world advertised a hydrology session");
		}
	}

	private static MinecraftServer unstartedDedicatedServer() throws Exception {
		// The command permission path needs a dedicated-server identity, not construction or a running server.
		var field = Unsafe.class.getDeclaredField("theUnsafe");
		field.setAccessible(true);
		return (MinecraftServer) ((Unsafe) field.get(null)).allocateInstance(DedicatedServer.class);
	}

	static void checkCommands() throws Exception {
		var dispatcher = new CommandDispatcher<CommandSourceStack>();
		HydrologyCommands.register(dispatcher);
		MinecraftServer server = unstartedDedicatedServer();
		var operatorOutput = new Feedback();
		var operator = source(server, operatorOutput, 2);
		var guestOutput = new Feedback();
		var guest = source(server, guestOutput, 0);
		var hydrology = dispatcher.getRoot().getChild("rtf").getChild("hydrology");
		// Minecraft uses each node's canUse predicate to send the command tree to clients.
		for (String command : List.of("pause", "resume", "quality", "workers", "startahead", "pregenerate", "export")) {
			var node = hydrology.getChild(command);
			if (!node.canUse(operator) || node.canUse(guest)) {
				throw new AssertionError("Wrong FLAT command visibility for " + command);
			}
		}
		var status = hydrology.getChild("status");
		if (!status.canUse(guest) || !status.getChild("after").canUse(operator) || status.getChild("after").canUse(guest)) {
			throw new AssertionError("Wrong FLAT status visibility");
		}
		String id = "0123456789abcdef0123456789abcdef";
		for (String command : List.of("pause", "resume", "status", "status after " + id, "quality balanced", "workers 1 1", "startahead 0",
			"pregenerate at 0 0", "pregenerate radius 0 0 1", "pregenerate cancel 0 0 0", "pregenerate landmass " + id, "export", "export selected " + id)) {
			checkUnavailable(dispatcher, operator, operatorOutput, command);
		}
		checkUnavailable(dispatcher, guest, guestOutput, "status");
	}

	private static CommandSourceStack source(MinecraftServer server, CommandSource feedback, int permissionLevel) {
		return new CommandSourceStack(feedback, Vec3.ZERO, Vec2.ZERO, null,
			permissionLevel, "fixture", Component.literal("fixture"), server, null);
	}

	private static void checkUnavailable(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source,
		Feedback feedback, String command) throws Exception {
		feedback.messages.clear();
		if (dispatcher.execute("rtf hydrology " + command, source) != 0
			|| !feedback.messages.equals(List.of("This world does not use REALISTIC hydrology."))) {
			throw new AssertionError("Unexpected FLAT response for " + command + ": " + feedback.messages);
		}
	}

	private static final class Feedback implements CommandSource {
		final List<String> messages = new ArrayList<>();

		@Override public void sendSystemMessage(Component message) { this.messages.add(message.getString()); }
		@Override public boolean acceptsSuccess() { return true; }
		@Override public boolean acceptsFailure() { return true; }
		@Override public boolean shouldInformAdmins() { return false; }
	}
}
