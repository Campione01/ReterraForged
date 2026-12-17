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

import net.minecraft.network.chat.CommonComponents;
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

// The world's FAST selector on the settings tab: it shows what the server holds and each press asks for the next value.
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
	void theFastSelectorShowsTheServersValueAndAPressAsksForTheNextOne() {
		assertEquals(FastMode.STANDARD, HydrologyScreen.SettingsTab.nextFastMode(FastMode.PRESET));
		assertEquals(FastMode.FAST, HydrologyScreen.SettingsTab.nextFastMode(FastMode.STANDARD));
		assertEquals(FastMode.PRESET, HydrologyScreen.SettingsTab.nextFastMode(FastMode.FAST));

		var unknown = (TranslatableContents) HydrologyScreen.SettingsTab.fastModeMessage(null).getContents();
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE, unknown.getKey());
		assertEquals(HydrologyText.UNKNOWN, unknown.getArgs()[0]);
		Component preset = HydrologyScreen.SettingsTab.fastModeMessage(settings(FastMode.PRESET, FastMode.FAST, null));
		var presetOf = (TranslatableContents) ((Component) ((TranslatableContents) preset.getContents()).getArgs()[0]).getContents();
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE_PRESET_OF, presetOf.getKey());
		assertEquals(CommonComponents.OPTION_ON, presetOf.getArgs()[0], "Preset names what the preset gives");
		assertFalse(keys(preset).contains(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE_PENDING));
		Component off = HydrologyScreen.SettingsTab.fastModeMessage(settings(FastMode.STANDARD, FastMode.STANDARD, FastMode.STANDARD));
		assertEquals(CommonComponents.OPTION_OFF, ((TranslatableContents) off.getContents()).getArgs()[0]);
		assertTrue(keys(off).contains(RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE_PENDING), "earlier work keeps the setting it started with");

		List<Runnable> gameThread = new ArrayList<>();
		RecordingHook hook = new RecordingHook(gameThread::add, page(settings(FastMode.STANDARD, FastMode.STANDARD, null)));
		HydrologyScreen screen = this.open(hook);
		List.copyOf(gameThread).forEach(Runnable::run);
		gameThread.clear();
		screen.selectTab(screen.settingsTab());
		screen.tick();
		var fast = screen.settingsTab().fastMode;
		assertTrue(fast.visible, "the FAST row fits at 640x400");
		assertTrue(fast.active);
		assertEquals(keys(HydrologyScreen.SettingsTab.fastModeMessage(settings(FastMode.STANDARD, FastMode.STANDARD, null))), keys(fast.getMessage()));
		fast.onPress();
		assertEquals(new HydrologyControlRequest.SetFastMode(FastMode.FAST), hook.controls.getLast().control());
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
				RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE_PRESET_OF, RTFTranslationKeys.GUI_HYDROLOGY_FAST_MODE_PENDING)) {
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
