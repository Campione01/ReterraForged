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
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.FastMode;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.world.worldgen.TestContexts;

// The way new landmasses are computed on the settings tab: the button shows the one in force and each press asks for the other.
class HydrologyFastModeTest {
	private final AtomicLong clock = new AtomicLong(1_750_000_100_000L);

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	private HydrologyScreen open(RecordingHook hook) {
		HydrologyScreen screen = new HydrologyScreen(null, hook, HydrologyLimits.TILE_BLOCKS / 2.0D, HydrologyLimits.TILE_BLOCKS / 2.0D, this.clock::get);
		screen.width = 640;
		screen.height = 400;
		screen.font = HydrologyScreenTest.font();
		screen.init();
		return screen;
	}

	private static UnaryOperator<HydrologyUpdate.Body> page(HydrologySnapshot.Settings settings) {
		return body -> body instanceof HydrologySnapshot page
			? new HydrologySnapshot(page.activity(), settings, page.entries(), page.nextAfter(), page.indexComplete(), page.pending(), page.tileStates())
			: body;
	}

	private static HydrologySnapshot.Settings settings(FastMode mode, FastMode effective, FastMode pending) {
		return new HydrologySnapshot.Settings(2048, 4, 8, 4, 6, 4, 2, HydrologySnapshot.Quality.PRESET, HydrologySnapshot.Quality.BALANCED, 12 << 20,
			mode, effective, pending);
	}

	@Test
	void theButtonShowsTheModeInForceAndAPressAsksForTheOtherOne() {
		assertEquals(FastMode.FAST, HydrologyScreen.SettingsTab.otherMode(FastMode.STANDARD));
		assertEquals(FastMode.STANDARD, HydrologyScreen.SettingsTab.otherMode(FastMode.FAST));

		var unknown = (TranslatableContents) HydrologyScreen.SettingsTab.fastModeMessage(null).getContents();
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE, unknown.getKey());
		assertEquals(HydrologyText.UNKNOWN, unknown.getArgs()[0]);
		Component preset = HydrologyScreen.SettingsTab.fastModeMessage(settings(FastMode.PRESET, FastMode.FAST, null));
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE, RTFTranslationKeys.GUI_FLUVIAL_MODE_QUICK), keys(preset),
			"a world that follows its preset shows the preset's mode");
		Component full = HydrologyScreen.SettingsTab.fastModeMessage(settings(FastMode.STANDARD, FastMode.STANDARD, FastMode.STANDARD));
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE, RTFTranslationKeys.GUI_FLUVIAL_MODE_FULL, RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE_PENDING),
			keys(full), "earlier work keeps the setting it started with");

		assertPressAsksFor(FastMode.FAST, settings(FastMode.STANDARD, FastMode.STANDARD, null));
		assertPressAsksFor(FastMode.STANDARD, settings(FastMode.FAST, FastMode.FAST, null));
		assertPressAsksFor(FastMode.FAST, settings(FastMode.PRESET, FastMode.STANDARD, null));
		assertPressAsksFor(FastMode.STANDARD, settings(FastMode.PRESET, FastMode.FAST, null));
	}

	private void assertPressAsksFor(FastMode asked, HydrologySnapshot.Settings settings) {
		List<Runnable> gameThread = new ArrayList<>();
		RecordingHook hook = new RecordingHook(gameThread::add, page(settings));
		HydrologyScreen screen = this.open(hook);
		List.copyOf(gameThread).forEach(Runnable::run);
		gameThread.clear();
		screen.selectTab(screen.settingsTab());
		screen.tick();
		var fast = screen.settingsTab().fastMode;
		assertTrue(fast.visible, "the row fits at 640x400");
		assertTrue(fast.active);
		assertEquals(keys(HydrologyScreen.SettingsTab.fastModeMessage(settings)), keys(fast.getMessage()));
		fast.onPress();
		assertEquals(new HydrologyControlRequest.SetFastMode(asked), hook.controls.getLast().control());
		screen.tick();
		assertFalse(fast.active, "one change in flight at a time");
		gameThread.forEach(Runnable::run);
		screen.tick();
		assertTrue(fast.active);
	}

	@Test
	void withoutSettingsTheFastSelectorSendsNothing() {
		RecordingHook hook = RecordingHook.guest();
		HydrologyScreen screen = this.open(hook);
		assertFalse(screen.settingsTab().fastMode.visible, "guests have no settings tab");
		int sent = hook.controls.size();
		screen.settingsTab().fastMode.onPress();
		assertEquals(sent, hook.controls.size());
	}

	@Test
	void theSelectorTextsExistInBothLanguages() throws Exception {
		for (String code : List.of("en_us", "zh_cn")) {
			JsonObject lang = TranslationCoverageTestAccess.lang(code);
			for (String key : List.of(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE, RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE_TOOLTIP,
				RTFTranslationKeys.GUI_FLUVIAL_MODE_FULL, RTFTranslationKeys.GUI_FLUVIAL_MODE_QUICK, RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE_PENDING)) {
				assertNotNull(lang.get(key), code + " " + key);
				assertFalse(lang.get(key).getAsString().isBlank(), code + " " + key);
			}
		}
	}

	// Every translation key in a component, its arguments and its siblings, in reading order.
	private static List<String> keys(Component component) {
		List<String> keys = new ArrayList<>();
		collect(component, keys);
		return keys;
	}

	private static void collect(Component component, List<String> keys) {
		if (component.getContents() instanceof TranslatableContents translatable) {
			keys.add(translatable.getKey());
			for (Object arg : translatable.getArgs()) {
				if (arg instanceof Component inner) collect(inner, keys);
			}
		}
		for (Component sibling : component.getSiblings()) collect(sibling, keys);
	}
}
