package raccoonman.reterraforged.client.gui.screen.hydrology;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;

/**
 * The word of the status pill: the most active thing the service does now, computing before locating before queued before idle,
 * so the pill never says idle while a counter beside it shows work.
 */
enum HydrologyStatus {
	WAITING(RTFTranslationKeys.GUI_HYDROLOGY_STATUS_WAITING, HydrologyPalette.TEXT_DIM),
	PAUSED(RTFTranslationKeys.GUI_HYDROLOGY_STATUS_PAUSED, HydrologyPalette.TEXT_NOTE),
	COMPUTING(RTFTranslationKeys.GUI_HYDROLOGY_STATUS_COMPUTING, HydrologyPalette.TEXT_DONE),
	/** A pregeneration request's own scan locates the landmasses it covers. */
	LOCATING(RTFTranslationKeys.GUI_HYDROLOGY_STATUS_LOCATING, HydrologyPalette.TEXT_DONE),
	/**
	 * The overlay's locator works for the players themselves: the ring around them and the way ahead, an arrival, a far-view
	 * tile. A screen request never waits there (it is located by its own scan), so this locating is never a request.
	 */
	EXPLORING(RTFTranslationKeys.GUI_HYDROLOGY_STATUS_EXPLORING, HydrologyPalette.TEXT_DONE),
	QUEUED(RTFTranslationKeys.GUI_HYDROLOGY_STATUS_QUEUED, HydrologyPalette.state(HydrologySnapshot.State.QUEUED)),
	IDLE(RTFTranslationKeys.GUI_HYDROLOGY_STATUS_IDLE, HydrologyPalette.TEXT_DIM);

	private final String key;
	private final int color;

	HydrologyStatus(String key, int color) {
		this.key = key;
		this.color = color;
	}

	String key() {
		return this.key;
	}

	int color() {
		return this.color;
	}

	/**
	 * @param activity the server's counts, or null before its first page
	 * @param requests the pregeneration requests the screen lists: the server's and those it queued that the page does not list yet
	 */
	static HydrologyStatus of(@Nullable HydrologySnapshot.Activity activity, List<HydrologySnapshot.Pending> requests) {
		if (activity == null) {
			return WAITING;
		}
		if (activity.paused()) {
			return PAUSED;
		}
		if (activity.running() > 0) {
			return COMPUTING;
		}
		if (requests.stream().anyMatch(request -> request.state() == HydrologySnapshot.RequestState.DISCOVERING)) {
			return LOCATING;
		}
		if (activity.locating() > 0) {
			return EXPLORING;
		}
		if (activity.queued() > 0 || activity.manualPending() > 0 || !requests.isEmpty()) {
			return QUEUED;
		}
		return IDLE;
	}
}
