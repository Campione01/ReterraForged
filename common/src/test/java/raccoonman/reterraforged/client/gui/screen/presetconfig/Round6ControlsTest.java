package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Active;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Choice;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Key;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Page;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Pending;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Section;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class Round6ControlsTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	// The contract's map: Landscape Age is the one new shaping control of the main page, the four multipliers are advanced; the
	// world policy sits under World creation on the main page and the neighbour budget under Preparation on the advanced one.
	@Test
	void eachFieldIsInThePageSectionItsDescriptorNames() {
		var settings = FluvialErosionSettings.makeDefault();
		assertEquals(List.of(Key.LANDSCAPE_AGE), keys(Round6Controls.page(Page.MAIN, Section.NONE, settings, () -> {})));
		assertEquals(List.of(Key.WORLD_POLICY), keys(Round6Controls.page(Page.MAIN, Section.WORLD_CREATION, settings, () -> {})));
		assertEquals(List.of(Key.SEDIMENT, Key.MEANDER_ACTIVITY, Key.HISTORY, Key.DENSITY),
			keys(Round6Controls.page(Page.ADVANCED, Section.NONE, settings, () -> {})));
		assertEquals(List.of(Key.TIME_BUDGET_SECONDS), keys(Round6Controls.page(Page.ADVANCED, Section.PREPARATION, settings, () -> {})));
	}

	// The preparation entry points do not read these fields yet: every one is Pending and inactive, and its help says what happens to
	// the value meanwhile. The delta stays in the catalog and the logs; players never see a delta number. The world policy is read
	// by the editor's Start since the idle runtime, so it is the one F2 field that is not pending.
	@Test
	void aPendingFieldIsInactiveAndSaysWhatItsValueDoesMeanwhile() throws Exception {
		var settings = FluvialErosionSettings.makeDefault();
		List<Round6Controls.Round6Control> controls = all(settings, () -> {});
		assertEquals(7, controls.size());
		Map<Key, Integer> deltas = Map.of(Key.LANDSCAPE_AGE, 12, Key.SEDIMENT, 12, Key.MEANDER_ACTIVITY, 12, Key.HISTORY, 12,
			Key.DENSITY, 12, Key.TIME_BUDGET_SECONDS, 13);
		assertEquals(deltas.keySet(), controls.stream().filter(Round6Controls.Round6Control::pending).map(Round6Controls.Round6Control::key)
			.collect(java.util.stream.Collectors.toSet()), "every F2 field but the world policy is pending");
		for (var control : controls) {
			if (control.key() == Key.WORLD_POLICY) {
				continue;
			}
			var descriptor = FluvialSettingCatalog.descriptor(control.key()).control().orElseThrow();
			int delta = deltas.get(control.key());
			assertEquals(new Pending(delta), control.status(), control.key() + " status from the producer's resolver");
			assertTrue(control.pending(), control.key() + " is pending");
			assertFalse(control.widget().active, control.key() + " is inactive");
			var message = control.widget().getMessage();
			assertEquals(RTFTranslationKeys.GUI_FLUVIAL_PENDING, key(message), control.key() + " is marked as not active yet");
			assertEquals(1, ((TranslatableContents) message.getContents()).getArgs().length, control.key() + " names no delta on the control itself");
			assertTrue(RealisticControlsTest.keys(message).contains(descriptor.labelKey()), control.key() + " shows the catalog label");
			String note = control.key() == Key.TIME_BUDGET_SECONDS ? RTFTranslationKeys.GUI_FLUVIAL_PENDING_REQUEST_HELP : RTFTranslationKeys.GUI_FLUVIAL_PENDING_HELP;
			var help = RealisticControlsTest.message(control.widget().getTooltip());
			assertEquals(Set.of(descriptor.helpKey(), note), RealisticControlsTest.keys(help),
				control.key() + " help is the attribution line, then the pending note");
			assertEquals(Component.translatable(note), help.getSiblings().getLast(), control.key() + " help names no delta");
		}
	}

	@Test
	void anActiveFieldStoresWhatItShows() throws Exception {
		var settings = FluvialErosionSettings.makeDefault();
		AtomicInteger changes = new AtomicInteger();
		var active = FluvialSettingCatalog.ROUND6_FIELDS;
		var age = Round6Controls.page(Page.MAIN, Section.NONE, settings, changes::incrementAndGet, active).get(0);
		assertTrue(age.widget().active);
		assertFalse(age.pending());
		var cycle = (CycleButton<?>) age.widget();
		List<Integer> reached = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			cycle.mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
			reached.add(settings.landscapeAge);
			assertNotNull(cycle.getTooltip(), "the help survives a click");
			assertEquals(Set.of(FluvialSettingCatalog.descriptor(Key.LANDSCAPE_AGE).control().orElseThrow().helpKey()),
				RealisticControlsTest.keys(RealisticControlsTest.message(cycle.getTooltip())), "the help survives a click");
		}
		assertEquals(List.of(45, 60, 15, 30), reached, "the age steps through the catalog's choices from the shown value");
		assertEquals(4, changes.get());
		assertEquals(CommonComponents.optionNameValue(Component.translatable("reterraforged.gui.slider.fluvial.landscapeAge"), Component.literal("30")),
			cycle.getMessage());

		for (var control : Round6Controls.page(Page.ADVANCED, Section.NONE, settings, changes::incrementAndGet, active)) {
			var slider = (Round6Controls.FactorSlider) control.widget();
			var range = (FluvialSettingCatalog.IntegerRange) FluvialSettingCatalog.descriptor(control.key()).control().orElseThrow().parameter();
			slider.setX(0);
			slider.setWidth(208);
			slider.onClick(0.0D, 0.0D);
			assertEquals(range.minimum(), Round6Controls.get(control.key(), settings), control.key() + " at the left end");
			slider.onClick(208.0D, 0.0D);
			assertEquals(range.maximum(), Round6Controls.get(control.key(), settings), control.key() + " at the right end");
			assertEquals(CommonComponents.optionNameValue(Component.translatable(FluvialSettingCatalog.descriptor(control.key()).control().orElseThrow().labelKey()),
				Component.literal(Round6Controls.factor(range.maximum()))), slider.getMessage(), control.key() + " shows the stored ticks as a factor");
		}
	}

	// The policy shows the preset's own value under the catalog's option keys, whose tokens are the policies' serialized names.
	@Test
	void theWorldPolicyShowsThePresetsPolicy() {
		var settings = FluvialErosionSettings.makeDefault();
		settings.worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
		var control = FluvialSettingCatalog.descriptor(Key.WORLD_POLICY).control().orElseThrow();
		var choice = (Choice<?>) control.parameter();
		assertEquals(Arrays.stream(FluvialWorldPolicy.values()).map(FluvialWorldPolicy::getSerializedName).toList(), choice.values());
		var policy = Round6Controls.page(Page.MAIN, Section.WORLD_CREATION, settings, () -> {}).get(0);
		assertEquals(CommonComponents.optionNameValue(Component.translatable(control.labelKey()),
			Component.translatable("reterraforged.gui.fluvial.world_policy.precomputed_set_only")), policy.widget().getMessage());
		assertEquals(FluvialWorldPolicy.PRECOMPUTED_SET_ONLY, settings.worldPolicy, "showing the policy leaves it as saved");
	}

	// Start reads the policy (spawn-first for exploration worlds), so the control is live: it says no "not active yet", its help is
	// the attribution line alone, and a step stores the next policy in the preset and reports the change.
	@Test
	void theWorldPolicyIsActiveAndEditsThePreset() throws Exception {
		var settings = FluvialErosionSettings.makeDefault();
		AtomicInteger changes = new AtomicInteger();
		var policy = Round6Controls.page(Page.MAIN, Section.WORLD_CREATION, settings, changes::incrementAndGet).get(0);
		var control = FluvialSettingCatalog.descriptor(Key.WORLD_POLICY).control().orElseThrow();
		assertEquals(new Active(), policy.status());
		assertFalse(policy.pending());
		assertTrue(policy.widget().active, "the policy can be changed");
		assertEquals(CommonComponents.optionNameValue(Component.translatable(control.labelKey()),
			Component.translatable("reterraforged.gui.fluvial.world_policy.follows_exploration")), policy.widget().getMessage(),
			"the policy shows without the not-active-yet mark");
		assertEquals(Set.of(control.helpKey()), RealisticControlsTest.keys(RealisticControlsTest.message(policy.widget().getTooltip())),
			"the help is the attribution line without a pending note");
		FluvialWorldPolicy before = settings.worldPolicy;
		((CycleButton<?>) policy.widget()).mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
		assertNotEquals(before, settings.worldPolicy, "a step stores the next policy in the preset");
		assertEquals(1, changes.get(), "the edit is reported once");
	}

	@Test
	void theNeighbourBudgetShowsTheAuthorDefaultAsNoLimit() {
		var budget = Round6Controls.page(Page.ADVANCED, Section.PREPARATION, FluvialErosionSettings.makeDefault(), () -> {},
			Set.copyOf(FluvialSettingCatalog.ROUND6_FIELDS)).get(0);
		var shown = (TranslatableContents) budget.widget().getMessage().getContents();
		var label = FluvialSettingCatalog.descriptor(Key.TIME_BUDGET_SECONDS).control().orElseThrow().labelKey();
		assertEquals(CommonComponents.optionNameValue(Component.translatable(label), Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_TIME_BUDGET_UNLIMITED)),
			shown.getArgs()[0]);
		assertFalse(budget.widget().active, "the budget waits for its delta");
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_TIME_BUDGET_SECONDS, "90"), Round6Controls.seconds(90));
	}

	@Test
	void ticksShowAsFactorsWithStepOneHundredth() {
		assertEquals("0.50×", Round6Controls.factor(50));
		assertEquals("1.00×", Round6Controls.factor(100));
		assertEquals("1.37×", Round6Controls.factor(137));
		assertEquals("2.00×", Round6Controls.factor(200));
	}

	@Test
	void labelsAndHelpComeFromTheContractInBothLanguages() throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		Map<String, String[]> exact = Map.of(
			"reterraforged.gui.slider.fluvial.landscapeAge", new String[] { "Landscape Age", "地貌年龄" },
			"reterraforged.gui.fluvial.world_policy", new String[] { "World Hydrology Policy", "世界水文策略" },
			"reterraforged.gui.fluvial.world_policy.follows_exploration", new String[] { "Follow Exploration", "随探索计算" },
			"reterraforged.gui.fluvial.world_policy.precomputed_set_only", new String[] { "Precomputed Set Only", "仅使用预计算岛屿" },
			"reterraforged.gui.fluvial.prepare.time_budget", new String[] { "Neighbor Preparation Budget", "邻岛预计算时限" });
		for (var text : exact.entrySet()) {
			assertEquals(text.getValue()[0], english.get(text.getKey()).getAsString(), "en_us " + text.getKey());
			assertEquals(text.getValue()[1], chinese.get(text.getKey()).getAsString(), "zh_cn " + text.getKey() + " (D317 for the age)");
		}
		for (var control : all(FluvialErosionSettings.makeDefault(), () -> {})) {
			var descriptor = FluvialSettingCatalog.descriptor(control.key()).control().orElseThrow();
			for (String text : List.of(descriptor.labelKey(), descriptor.helpKey())) {
				assertTrue(english.has(text) && chinese.has(text), text);
				assertNotEquals(english.get(text).getAsString(), chinese.get(text).getAsString(), text);
			}
		}
	}

	@Test
	void thePendingNotesSayWhatHappensWithoutADeltaNumber() throws Exception {
		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		assertEquals("Not used yet: this setting arrives in a later build. Its value is saved with the preset.",
			english.get(RTFTranslationKeys.GUI_FLUVIAL_PENDING_HELP).getAsString());
		assertEquals("尚未生效：此设置将在后续版本中启用。数值会随预设保存。", chinese.get(RTFTranslationKeys.GUI_FLUVIAL_PENDING_HELP).getAsString());
		assertEquals("Not used yet: this setting arrives in a later build. Until then the computation has no time limit, and the value is not saved with the preset.",
			english.get(RTFTranslationKeys.GUI_FLUVIAL_PENDING_REQUEST_HELP).getAsString());
		assertEquals("尚未生效：此设置将在后续版本中启用；在此之前计算不设时限，数值也不随预设保存。", chinese.get(RTFTranslationKeys.GUI_FLUVIAL_PENDING_REQUEST_HELP).getAsString());
		for (JsonObject language : List.of(english, chinese)) {
			for (String key : language.keySet()) {
				if (key.startsWith("reterraforged.gui.fluvial.") || key.startsWith("reterraforged.gui.slider.fluvial.")) {
					assertFalse(language.get(key).getAsString().contains("Δ"), key + " shows a delta number to players");
				}
			}
		}
	}

	private static List<Round6Controls.Round6Control> all(FluvialErosionSettings settings, Runnable changed) {
		List<Round6Controls.Round6Control> controls = new ArrayList<>();
		for (Page page : List.of(Page.MAIN, Page.ADVANCED)) {
			for (Section section : Section.values()) {
				controls.addAll(Round6Controls.page(page, section, settings, changed));
			}
		}
		return controls;
	}

	private static List<Key> keys(List<Round6Controls.Round6Control> controls) {
		return controls.stream().map(Round6Controls.Round6Control::key).toList();
	}

	private static String key(Component component) {
		return ((TranslatableContents) component.getContents()).getKey();
	}
}
