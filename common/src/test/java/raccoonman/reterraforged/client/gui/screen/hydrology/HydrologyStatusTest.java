package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.TranslationCoverageTest;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Activity;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Pending;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Reason;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.RequestState;

/** The status pill names the most active state: computing, then locating, then queued, then idle. */
class HydrologyStatusTest {
	private static final RequestKey AT = new RequestKey(-2548, -9719, 600);

	// running, queued, locating and the pregeneration requests the server counts; the other counts never change the pill.
	private static Activity activity(int running, int queued, int locating, int manualPending) {
		return new Activity(false, false, running, queued, 0, 0, locating, manualPending, 126, 110, 0, 0);
	}

	private static Pending request(RequestState state) {
		return new Pending(AT, state, Reason.NONE, 9, 0);
	}

	// Frames 1113 and 1115: nothing computing or queued, one locate, and the request either still queued or finished. The pill
	// said idle there; the locate is the players' own exploration, since a screen request is located by its own scan.
	@Test
	void aLocateWithNoRequestBehindItIsThePlayersExploration() {
		assertEquals(HydrologyStatus.EXPLORING, HydrologyStatus.of(activity(0, 0, 1, 0), List.of()), "1115: the request has finished");
		assertEquals(HydrologyStatus.EXPLORING, HydrologyStatus.of(activity(0, 0, 1, 1), List.of(request(RequestState.QUEUED))),
			"1113: locating goes before a queued request");
	}

	@Test
	void thePillShowsTheMostActiveState() {
		assertEquals(HydrologyStatus.COMPUTING, HydrologyStatus.of(activity(1, 3, 2, 1), List.of(request(RequestState.DISCOVERING))),
			"computing goes first");
		assertEquals(HydrologyStatus.LOCATING, HydrologyStatus.of(activity(0, 3, 2, 1), List.of(request(RequestState.DISCOVERING))),
			"a request that locates its landmasses goes before exploration and the queue");
		assertEquals(HydrologyStatus.EXPLORING, HydrologyStatus.of(activity(0, 3, 1, 0), List.of()), "locating goes before queued");
		assertEquals(HydrologyStatus.QUEUED, HydrologyStatus.of(activity(0, 3, 0, 0), List.of()), "queued landmasses");
		assertEquals(HydrologyStatus.QUEUED, HydrologyStatus.of(activity(0, 0, 0, 1), List.of()), "a request the server counts");
		assertEquals(HydrologyStatus.QUEUED, HydrologyStatus.of(activity(0, 0, 0, 0), List.of(request(RequestState.QUEUED))),
			"a request the screen queued that the page does not count yet");
		assertEquals(HydrologyStatus.QUEUED, HydrologyStatus.of(activity(0, 0, 0, 1), List.of(request(RequestState.RETRY_PENDING))),
			"a request waiting for its retry");
		assertEquals(HydrologyStatus.IDLE, HydrologyStatus.of(activity(0, 0, 0, 0), List.of()), "nothing to do");
		assertEquals(HydrologyStatus.PAUSED, HydrologyStatus.of(new Activity(true, false, 2, 3, 0, 0, 1, 1, 0, 0, 0, 0), List.of()),
			"a pause says so whatever is held");
		assertEquals(HydrologyStatus.WAITING, HydrologyStatus.of(null, List.of()), "before the first page");
	}

	@Test
	void eachStateHasItsWordInBothLanguages() throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		String[][] words = {
			{ RTFTranslationKeys.GUI_HYDROLOGY_STATUS_COMPUTING, "Computing", "计算中" },
			{ RTFTranslationKeys.GUI_HYDROLOGY_STATUS_LOCATING, "Locating", "定位中" },
			{ RTFTranslationKeys.GUI_HYDROLOGY_STATUS_EXPLORING, "Locating (player exploration)", "定位中（玩家探索）" },
			{ RTFTranslationKeys.GUI_HYDROLOGY_STATUS_QUEUED, "Queued", "排队中" },
			{ RTFTranslationKeys.GUI_HYDROLOGY_STATUS_IDLE, "Idle", "空闲" } };
		for (String[] word : words) {
			assertEquals(word[1], english.get(word[0]).getAsString(), word[0]);
			assertEquals(word[2], chinese.get(word[0]).getAsString(), word[0]);
		}
		for (HydrologyStatus status : HydrologyStatus.values()) {
			assertEquals(true, english.has(status.key()) && chinese.has(status.key()), status + " has its word");
		}
	}
}
