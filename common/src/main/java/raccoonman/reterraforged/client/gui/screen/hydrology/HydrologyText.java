package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleAdmission;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleReason;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeStatusV2;

/** The words and numbers the hydrology screen shows for the backend's values. */
final class HydrologyText {
	private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);

	private HydrologyText() {
	}

	static Component state(HydrologySnapshot.State state) {
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_STATE_PREFIX + state.name());
	}

	static Component queueState(HydrologySnapshot.QueueState state) {
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_STATE_PREFIX + state.name());
	}

	static Component priority(HydrologySnapshot.Priority priority) {
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_PRIORITY_PREFIX + priority.name());
	}

	static Component stage(HydrologySnapshot.Stage stage) {
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_STAGE_PREFIX + stage.name());
	}

	static Component reason(HydrologySnapshot.Reason reason) {
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_REASON_PREFIX + reason.name());
	}

	static Component requestState(HydrologySnapshot.RequestState state) {
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_REQUEST_STATE_PREFIX + state.name());
	}

	static Component quality(HydrologySnapshot.Quality quality) {
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY_PREFIX + quality.name());
	}

	/** The selected quality mode, naming what a preset resolves to. */
	static Component qualityMode(HydrologySnapshot.Quality mode, HydrologySnapshot.Quality effective) {
		if (mode == HydrologySnapshot.Quality.PRESET) {
			return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY_PRESET_OF, quality(effective));
		}
		return quality(mode);
	}

	static Component neighborState(HydrologySnapshot.NeighborState state) {
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_NEIGHBOR_STATE_PREFIX + state.name());
	}

	static Component neighborReason(HydrologySnapshot.NeighborReason reason) {
		if (reason == HydrologySnapshot.NeighborReason.ADAPTIVE_SUPPORT_UNCERTIFIED) {
			return reason(HydrologySnapshot.Reason.ADAPTIVE_SUPPORT_UNCERTIFIED);
		}
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_NEIGHBOR_REASON_PREFIX + reason.name());
	}

	/** The name of a way to compute, {@code STANDARD} or {@code FAST}. */
	static Component mode(HydrologySnapshot.FastMode mode) {
		return Component.translatable(switch (mode) {
			case STANDARD -> RTFTranslationKeys.GUI_FLUVIAL_MODE_FULL;
			case FAST -> RTFTranslationKeys.GUI_FLUVIAL_MODE_QUICK;
			case PRESET -> throw new IllegalArgumentException("The preset is no way to compute");
		});
	}

	/** The first eight digits of a landmass id: enough to tell rows apart, short enough for the list. */
	static String shortId(String id) {
		return id.substring(0, 8);
	}

	static Component landmass(String id) {
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_LANDMASS, shortId(id));
	}

	/** A duration as m:ss, or h:mm:ss from an hour; unknown (negative) shows as a dash. */
	static String duration(long millis) {
		if (millis < 0) {
			return "–";
		}
		long seconds = millis / 1000;
		long hours = seconds / 3600;
		return hours > 0 ? "%d:%02d:%02d".formatted(hours, seconds / 60 % 60, seconds % 60) : "%d:%02d".formatted(seconds / 60, seconds % 60);
	}

	/** A running landmass still has work left even in the last fraction of a second. */
	@Nullable
	static Component remaining(long millis) {
		return millis < 0 ? null : Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_REMAINING_SHORT,
			duration(Math.max(1_000L, millis)));
	}

	static Component compactRemaining(long millis) {
		long minutes = millis / 60_000L;
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_REMAINING_SHORT,
			Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_ESTIMATE_HOURS_MINUTES, minutes / 60, minutes % 60));
	}

	/** A wall-clock time of the session in the player's zone, or a dash when unknown. */
	static String clock(long epochMillis, ZoneId zone) {
		return epochMillis < 0 ? "–" : CLOCK.format(Instant.ofEpochMilli(epochMillis).atZone(zone));
	}

	/** Progress in whole percent, or null when the backend cannot measure it. */
	static String percent(int permille) {
		return permille < 0 ? null : permille / 10 + "%";
	}

	/** A node budget in the editor's millions (2^20 nodes), whole when it is whole. */
	static String millions(int nodes) {
		return nodes % (1 << 20) == 0 ? Integer.toString(nodes >> 20) : String.format(Locale.ROOT, "%.1f", nodes / (double) (1 << 20));
	}

	static Component workers(int count) {
		return count == 0 ? Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_WORKERS_AUTO) : Component.literal(Integer.toString(count));
	}

	/** A value the server did not send. */
	static final String UNKNOWN = "–";

	/**
	 * Idle generation now, from the server's detailed status: running on how many threads, or why it waits, and the server tick's
	 * 95th percentile when measured. Without a status, that this server does not report one.
	 */
	static Component idleState(@Nullable RuntimeStatusV2 status) {
		if (status == null) {
			return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_STATE, idleReason(IdleReason.UNKNOWN));
		}
		IdleAdmission admission = status.admission();
		boolean running = (admission.reason() == IdleReason.ELIGIBLE || admission.reason() == IdleReason.FIT) && admission.admittedWorkers() > 0;
		Component now = running ? Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_RUNNING, admission.admittedWorkers())
			: idleReason(admission.reason());
		var line = Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_STATE, now).copy();
		if (admission.p95TickNanos() != HydrologyTelemetryPayloads.UNKNOWN) {
			line.append(" · ").append(Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_TICK, millis(admission.p95TickNanos())));
		}
		return line;
	}

	static Component idleReason(IdleReason reason) {
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_IDLE_REASON_PREFIX + reason.name());
	}

	/** Nanoseconds as milliseconds with one decimal. */
	static String millis(long nanos) {
		return String.format(Locale.ROOT, "%.1f", nanos / 1_000_000.0D);
	}

	/** A pending request as its point, or its centre and radius. */
	static Component request(HydrologyControlRequest.RequestKey key) {
		if (key.radius() == 0) {
			return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_POINT, key.x(), key.z());
		}
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_CIRCLE, key.x(), key.z(), key.radius());
	}

	/** A pending request with the way to compute it was asked for with, if it was asked for with one. */
	static Component request(HydrologySnapshot.Pending pending) {
		HydrologyControlRequest.RequestKey key = pending.key();
		if (pending.mode() == HydrologySnapshot.FastMode.PRESET) {
			return request(key);
		}
		if (key.radius() == 0) {
			return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_POINT_MODE, key.x(), key.z(), mode(pending.mode()));
		}
		return Component.translatable(RTFTranslationKeys.GUI_HYDROLOGY_QUEUE_CIRCLE_MODE, key.x(), key.z(), key.radius(), mode(pending.mode()));
	}
}
