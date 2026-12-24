package raccoonman.reterraforged.server.hydrology;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay;

/**
 * Tells a player why the landmass they are on keeps RTF's own rivers for good, when the reason is the memory of the game: one chat line
 * per player, landmass and session. Server thread only.
 */
public final class MemoryRefusalNotice {
	static final String KEY = "reterraforged.server.hydrology.rivers.memory";
	/** For a client without RTF; the English language file has the same text. */
	static final String ENGLISH = "Not enough allocated memory to compute this landmass, so it will keep RTF rivers.";
	private final Map<UUID, Set<String>> told = new HashMap<>();

	/** @param overlay the overlay the player's level generates with */
	public void tell(ServerPlayer player, LazyFluvialOverlay overlay) {
		if (this.due(player.getUUID(), overlay.residentStatusAt(player.getBlockX(), player.getBlockZ()))) {
			player.sendSystemMessage(Component.translatableWithFallback(KEY, ENGLISH));
		}
	}

	/** Whether the player has to be told about the landmass now. It then counts as told. */
	public boolean due(UUID player, @Nullable HydrologySnapshot.Landmass landmass) {
		return landmass != null && landmass.state() == HydrologySnapshot.State.REFUSED
			&& landmass.reason() == HydrologySnapshot.Reason.NOT_ENOUGH_MEMORY
			&& this.told.computeIfAbsent(player, ignored -> new HashSet<>()).add(landmass.id());
	}
}
