package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.util.Objects;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.ArrivalStatusV2;

/**
 * What the player sees while the server prepares a destination before moving them there (arrival_status_v2): a line above the
 * hotbar that says what the server is doing and how long the player has waited, renewed every second until the move happens or
 * stops, so it neither fades mid-wait nor covers the screen. Once the server has counted the landmasses the destination needs, the
 * line shows how many are ready, and its estimate of the time left when it has one. A move that happens or gives way to a newer
 * one leaves no line.
 */
final class ArrivalDisplay {
	/** The action bar fades after three seconds; a waiting line is renewed well before. */
	static final long REFRESH_MILLIS = 1_000L;

	private final Consumer<Component> show;
	@Nullable
	private Object connection;
	@Nullable
	private ArrivalStatusV2 status;
	private long receivedAt;
	private long shownAt;

	ArrivalDisplay(Consumer<Component> show) {
		this.show = Objects.requireNonNull(show, "show");
	}

	/** A status of the player's own move, on the connection it came on. An older event or an older step of one is dropped. */
	void accept(@Nullable Object from, ArrivalStatusV2 next, long nowMillis) {
		this.follow(from);
		ArrivalStatusV2 current = this.status;
		if (current != null && (next.eventId() < current.eventId() || next.eventId() == current.eventId() && next.sequence() <= current.sequence())) {
			return;
		}
		this.status = next;
		this.receivedAt = nowMillis;
		Component line = message(next, waited(next, nowMillis, nowMillis), left(next, nowMillis, nowMillis));
		if (line != null) {
			this.show.accept(line);
		}
		this.shownAt = nowMillis;
	}

	/** Renews a waiting line once a second; nothing while no move is under way. */
	void tick(@Nullable Object connection, long nowMillis) {
		this.follow(connection);
		ArrivalStatusV2 current = this.status;
		if (current == null || current.terminal() || nowMillis - this.shownAt < REFRESH_MILLIS) {
			return;
		}
		Component line = message(current, waited(current, this.receivedAt, nowMillis), left(current, this.receivedAt, nowMillis));
		if (line != null) {
			this.show.accept(line);
		}
		this.shownAt = nowMillis;
	}

	// A new connection forgets the old one's move.
	private void follow(@Nullable Object connection) {
		if (connection != this.connection) {
			this.connection = connection;
			this.status = null;
		}
	}

	// The server's own count since it accepted the move, carried on by the client's clock between its messages.
	private static long waited(ArrivalStatusV2 status, long receivedAt, long nowMillis) {
		return Math.max(0L, status.queuedMillis()) + Math.max(0L, nowMillis - receivedAt);
	}

	// The server's estimate counts down on the client's clock until its next message; negative when it has none.
	private static long left(ArrivalStatusV2 status, long receivedAt, long nowMillis) {
		long eta = status.etaMillis();
		return eta < 0 ? -1L : Math.max(0L, eta - Math.max(0L, nowMillis - receivedAt));
	}

	/** The line for a status after {@code waitedMillis}, with the server's own estimate, or null for one that needs none. */
	@Nullable
	static Component message(ArrivalStatusV2 status, long waitedMillis) {
		return message(status, waitedMillis, status.etaMillis());
	}

	/** The line for a status after {@code waitedMillis} with {@code leftMillis} estimated to go (negative: no estimate), or null. */
	@Nullable
	static Component message(ArrivalStatusV2 status, long waitedMillis, long leftMillis) {
		String waited = HydrologyText.duration(waitedMillis);
		return switch (status.state()) {
			case ACCEPTED, LOCATING -> waiting(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_PREPARING, RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_PREPARING_COUNTED,
				RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_PREPARING_COUNTED_ETA, status, waited, leftMillis);
			case QUEUED -> waiting(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_QUEUED, RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_QUEUED_COUNTED,
				RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_QUEUED_COUNTED_ETA, status, waited, leftMillis);
			case SOLVING -> waiting(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING, RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING_COUNTED,
				RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_SOLVING_COUNTED_ETA, status, waited, leftMillis);
			case GENERATING -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_GENERATING, waited);
			case READY -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_READY);
			case TRANSFERRED -> null;
			case CANCELLED -> switch (status.reason()) {
				case PLAYER_CANCELLED -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_CANCELLED);
				case TIMEOUT -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_TIMEOUT);
				case TRANSFER_REJECTED -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_REJECTED);
				// A newer move or the world closing says enough by itself.
				case SUPERSEDED, WORLD_CLOSED -> null;
				// Stepping out of a portal also ends here: the server stopped, nothing failed.
				default -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_STOPPED);
			};
			case FAILED -> switch (status.reason()) {
				case TRANSFER_REJECTED -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_REJECTED);
				case WORLD_CLOSED -> null;
				default -> Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_ARRIVAL_FAILED);
			};
		};
	}

	// Counts only once both are known and some landmass is still needed: a destination whose land is all usable shows no 0/0.
	private static Component waiting(String plain, String counted, String estimated, ArrivalStatusV2 status, String waited, long leftMillis) {
		int ready = status.landmassesReady(), needed = status.landmassesNeeded();
		if (ready < 0 || needed <= 0) {
			return Component.translatable(plain, waited);
		}
		if (leftMillis <= 0) {
			return Component.translatable(counted, ready, needed, waited);
		}
		// Rounded up, so the last second left reads 0:01 rather than 0:00.
		return Component.translatable(estimated, ready, needed, waited, HydrologyText.duration((leftMillis + 999L) / 1000L * 1000L));
	}
}
