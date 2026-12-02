package raccoonman.reterraforged.server.hydrology;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Consumer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.WorldRecord;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;

/** Reports a saved landscape that the dedicated server's active Overworld generator will leave unused. */
public final class DedicatedHydrologyWarning {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	// The log line, and the chat line's fallback for clients without RTF's language files.
	static final String MESSAGE = "This world has saved REALISTIC hydrology, but the server's current preset is not REALISTIC, so newly "
		+ "generated terrain will not use it. To use it again, switch the world back to the REALISTIC preset it was created with, then "
		+ "restart the server.";
	static final String KEY = "reterraforged.server.hydrology.inactiveStore";
	private static final Map<MinecraftServer, DedicatedHydrologyWarning> SESSIONS = Collections.synchronizedMap(new WeakHashMap<>());

	private final Set<UUID> notified = new HashSet<>();

	private DedicatedHydrologyWarning() {
	}

	public static void serverStarted(MinecraftServer server) {
		if (!server.isDedicatedServer()) {
			return;
		}
		Object randomState = server.overworld().getChunkSource().randomState();
		// An unmarked router leaves the RTF random state without an active preset.
		var preset = randomState instanceof RTFRandomState state ? state.preset() : null;
		SESSIONS.computeIfAbsent(server, key -> start(key.getWorldPath(LevelResource.ROOT), preset == null ? null : preset.rivers().hydrologyMode));
	}

	public static void playerJoined(ServerPlayer player) {
		MinecraftServer server = player.serverLevel().getServer();
		DedicatedHydrologyWarning warning = SESSIONS.get(server);
		if (warning != null) {
			boolean operator = server.getPlayerList().getOps().get(player.getGameProfile()) != null;
			warning.joined(player.getUUID(), operator, player::sendSystemMessage);
		}
	}

	static @Nullable DedicatedHydrologyWarning start(Path worldRoot, @Nullable HydrologyMode activeMode) {
		if (activeMode == HydrologyMode.REALISTIC) {
			return null;
		}
		Path root = WorldFluvialRepositoryLoader.storeRoot(worldRoot, WorldFluvialBinding.DIMENSION_ID);
		Path record = LandmassStore.directory(root).resolve(WorldRecord.FILE_NAME);
		if (!Files.isRegularFile(record, LinkOption.NOFOLLOW_LINKS)) {
			return null;
		}
		LOGGER.warn(MESSAGE);
		return new DedicatedHydrologyWarning();
	}

	void joined(UUID playerId, boolean operator, Consumer<Component> send) {
		if (operator && this.notified.add(playerId)) {
			send.accept(chatLine());
		}
	}

	/** The operator's chat line, in the client's language where RTF is installed and in English elsewhere. */
	static Component chatLine() {
		return Component.translatableWithFallback(KEY, MESSAGE);
	}
}
