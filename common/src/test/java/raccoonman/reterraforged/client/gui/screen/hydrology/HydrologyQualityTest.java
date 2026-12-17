package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.TranslationCoverageTestAccess;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Quality;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.world.worldgen.TestContexts;

// The world's quality selector on the settings tab: an operator sees the server's quality and each press asks for the next one.
class HydrologyQualityTest {
	private final AtomicLong clock = new AtomicLong(1_750_000_200_000L);

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	private HydrologyScreen open(RecordingHook hook, int width, int height) {
		HydrologyScreen screen = new HydrologyScreen(null, hook, HydrologyLimits.TILE_BLOCKS / 2.0D, HydrologyLimits.TILE_BLOCKS / 2.0D, this.clock::get);
		screen.width = width;
		screen.height = height;
		screen.font = HydrologyScreenTest.font();
		screen.init();
		return screen;
	}

	private static UnaryOperator<HydrologyUpdate.Body> page(HydrologySnapshot.Settings settings) {
		return body -> body instanceof HydrologySnapshot page
			? new HydrologySnapshot(page.activity(), settings, page.entries(), page.nextAfter(), page.indexComplete(), page.pending(), page.tileStates())
			: body;
	}

	private static HydrologySnapshot.Settings settings(Quality mode, Quality effective) {
		return new HydrologySnapshot.Settings(2048, 4, 8, 4, 6, 4, 2, mode, effective, 12 << 20);
	}

	private static TranslatableContents contents(Component component) {
		return (TranslatableContents) component.getContents();
	}

	@Test
	void eachPressAsksForTheNextQualityAndTheLabelNamesWhatPresetGives() {
		assertEquals(Quality.DRAFT, HydrologyScreen.SettingsTab.nextQuality(Quality.PRESET));
		assertEquals(Quality.FAST, HydrologyScreen.SettingsTab.nextQuality(Quality.DRAFT));
		assertEquals(Quality.BALANCED, HydrologyScreen.SettingsTab.nextQuality(Quality.FAST));
		assertEquals(Quality.DETAILED, HydrologyScreen.SettingsTab.nextQuality(Quality.BALANCED));
		assertEquals(Quality.PRESET, HydrologyScreen.SettingsTab.nextQuality(Quality.DETAILED));

		var unknown = contents(HydrologyScreen.SettingsTab.qualityMessage(null));
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY, unknown.getKey());
		assertEquals(HydrologyText.UNKNOWN, unknown.getArgs()[0]);
		var preset = contents((Component) contents(HydrologyScreen.SettingsTab.qualityMessage(settings(Quality.PRESET, Quality.BALANCED))).getArgs()[0]);
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY_PRESET_OF, preset.getKey());
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY_PREFIX + "BALANCED", contents((Component) preset.getArgs()[0]).getKey());
		var detailed = contents((Component) contents(HydrologyScreen.SettingsTab.qualityMessage(settings(Quality.DETAILED, Quality.DETAILED))).getArgs()[0]);
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY_PREFIX + "DETAILED", detailed.getKey());
	}

	@Test
	void anOperatorChangesTheQualityOnceUntilTheServerAnswers() {
		List<Runnable> gameThread = new ArrayList<>();
		RecordingHook hook = new RecordingHook(gameThread::add, page(settings(Quality.PRESET, Quality.BALANCED)));
		HydrologyScreen screen = this.open(hook, 640, 400);
		List.copyOf(gameThread).forEach(Runnable::run);
		gameThread.clear();
		screen.selectTab(screen.settingsTab());
		screen.tick();
		var quality = screen.settingsTab().quality;
		assertTrue(quality.visible, "the quality selector fits at 640x400");
		assertTrue(quality.active);
		assertTrue(screen.children().contains(quality));
		assertEquals(HydrologyScreen.SettingsTab.qualityMessage(settings(Quality.PRESET, Quality.BALANCED)).getString(), quality.getMessage().getString());
		quality.onPress();
		assertEquals(new HydrologyControlRequest.SetQuality(Quality.DRAFT), hook.controls.getLast().control());
		screen.tick();
		assertFalse(quality.active, "one change in flight at a time");
		gameThread.forEach(Runnable::run);
		screen.tick();
		assertTrue(quality.active);
	}

	// The server refreshes its snapshot once a second: a second press before that must go on from the quality just applied.
	@Test
	void aSecondPressBeforeTheSnapshotCatchesUpContinuesFromTheAppliedQuality() {
		List<Runnable> gameThread = new ArrayList<>();
		RecordingHook hook = new RecordingHook(gameThread::add, page(settings(Quality.PRESET, Quality.BALANCED)));
		HydrologyScreen screen = this.open(hook, 640, 400);
		List.copyOf(gameThread).forEach(Runnable::run);
		gameThread.clear();
		screen.selectTab(screen.settingsTab());
		screen.tick();
		var quality = screen.settingsTab().quality;
		List<Quality> asked = new ArrayList<>();
		for (int press = 0; press < 5; press++) {
			quality.onPress();
			asked.add(((HydrologyControlRequest.SetQuality) hook.controls.getLast().control()).quality());
			List.copyOf(gameThread).forEach(Runnable::run);
			gameThread.clear();
			screen.tick();
			assertTrue(quality.active, "the answer unlocks the button");
		}
		assertEquals(List.of(Quality.DRAFT, Quality.FAST, Quality.BALANCED, Quality.DETAILED, Quality.PRESET), asked);
	}

	// Admin A applies DRAFT; before the next snapshot admin B sets FAST, so A's first new snapshot never shows DRAFT. A's next press must go on from FAST.
	@Test
	void anotherAdminsChangeAfterTheSnapshotCaughtUpIsReadAsItIs() {
		List<Runnable> gameThread = new ArrayList<>();
		var shown = new java.util.concurrent.atomic.AtomicReference<>(settings(Quality.PRESET, Quality.BALANCED));
		RecordingHook hook = new RecordingHook(gameThread::add, body -> page(shown.get()).apply(body));
		HydrologyScreen screen = this.open(hook, 640, 400);
		List.copyOf(gameThread).forEach(Runnable::run);
		gameThread.clear();
		screen.selectTab(screen.settingsTab());
		screen.tick();
		var quality = screen.settingsTab().quality;
		quality.onPress();
		assertEquals(new HydrologyControlRequest.SetQuality(Quality.DRAFT), hook.controls.getLast().control());
		List.copyOf(gameThread).forEach(Runnable::run);
		gameThread.clear();
		screen.tick();
		shown.set(settings(Quality.FAST, Quality.FAST));
		screen.session().refreshNow(java.util.Set.of());
		List.copyOf(gameThread).forEach(Runnable::run);
		gameThread.clear();
		screen.tick();
		assertTrue(quality.active);
		quality.onPress();
		assertEquals(new HydrologyControlRequest.SetQuality(Quality.BALANCED), hook.controls.getLast().control());
	}

	// A snapshot that was already on its way when the answer came shows the old quality; it must not end the hold.
	@Test
	void aSnapshotThatCameBeforeTheAnswerDoesNotEndTheHold() {
		List<Runnable> gameThread = new ArrayList<>();
		RecordingHook hook = new RecordingHook(gameThread::add, page(settings(Quality.PRESET, Quality.BALANCED)));
		HydrologyScreen screen = this.open(hook, 640, 400);
		List.copyOf(gameThread).forEach(Runnable::run);
		gameThread.clear();
		screen.selectTab(screen.settingsTab());
		screen.tick();
		var quality = screen.settingsTab().quality;
		quality.onPress();
		screen.session().refreshNow(java.util.Set.of());
		List<Runnable> queued = new ArrayList<>(gameThread);
		gameThread.clear();
		java.util.Collections.reverse(queued);
		queued.forEach(Runnable::run);
		screen.tick();
		assertTrue(quality.active);
		quality.onPress();
		assertEquals(new HydrologyControlRequest.SetQuality(Quality.FAST), hook.controls.getLast().control());
	}

	@Test
	void aGuestHasNoQualitySelectorAndSendsNothing() {
		RecordingHook hook = RecordingHook.guest();
		HydrologyScreen screen = this.open(hook, 640, 400);
		assertFalse(screen.settingsTab().quality.visible);
		int sent = hook.controls.size();
		screen.settingsTab().quality.onPress();
		assertEquals(sent, hook.controls.size());
	}

	@Test
	void theSelectorsShareARowOnlyWhenBothLongestLabelsFit() {
		assertTrue(HydrologyScreen.SettingsTab.selectorsFit(component -> 100, 104, 104));
		assertFalse(HydrologyScreen.SettingsTab.selectorsFit(component -> 100, 103, 104), "the FAST label would scroll");
		assertFalse(HydrologyScreen.SettingsTab.selectorsFit(component -> 100, 104, 103), "the quality label would scroll");

		HydrologyScreen wide = this.open(new RecordingHook(), 1920, 1080);
		wide.selectTab(wide.settingsTab());
		var fast = wide.settingsTab().fastMode;
		var quality = wide.settingsTab().quality;
		assertTrue(fast.visible && quality.visible);
		assertEquals(fast.getY(), quality.getY(), "a wide column puts both selectors on one row");
		assertTrue(fast.getRight() < quality.getX());

		HydrologyScreen narrow = this.open(new RecordingHook(), 640, 400);
		narrow.selectTab(narrow.settingsTab());
		fast = narrow.settingsTab().fastMode;
		quality = narrow.settingsTab().quality;
		assertTrue(quality.visible);
		assertEquals(fast.getX(), quality.getX(), "labels too wide to pair stack in the column");
		assertEquals(fast.getWidth(), quality.getWidth());
		assertTrue(quality.getY() >= fast.getBottom());
		assertTrue(narrow.settingsTab().idleEnabled.getY() > quality.getBottom(), "the idle block moves below the selector");
	}

	@Test
	void theTooltipExistsInBothLanguages() throws Exception {
		for (String code : List.of("en_us", "zh_cn")) {
			JsonObject lang = TranslationCoverageTestAccess.lang(code);
			assertNotNull(lang.get(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY_TOOLTIP), code);
			assertFalse(lang.get(RTFTranslationKeys.GUI_HYDROLOGY_QUALITY_TOOLTIP).getAsString().isBlank(), code);
		}
	}
}
