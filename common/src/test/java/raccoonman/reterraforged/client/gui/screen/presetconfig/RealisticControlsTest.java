package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.client.gui.widget.ValueButton;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingDescriptor;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingDescriptor.NumericKind;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * The REALISTIC page's controls against the descriptor list: one control per descriptor, a translated name and tooltip in both
 * languages, and the range a player can reach on screen equal to the descriptor's.
 */
class RealisticControlsTest {

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void everyDescriptorHasAControlWithItsNameTooltipAndRange() throws Exception {
		FluvialErosionSettings settings = FluvialErosionSettings.makeDefault();
		AtomicInteger changes = new AtomicInteger();
		List<RealisticControls.Control> controls = RealisticControls.build(settings, ContinentType.MULTI_IMPROVED, changes::incrementAndGet);
		List<String> ids = new ArrayList<>();
		controls.forEach((control) -> ids.add(control.descriptor().id()));
		assertEquals(FluvialSettingDescriptor.SETTINGS.stream().map(FluvialSettingDescriptor::id).toList(), ids, "one control per descriptor, in order");

		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		for (RealisticControls.Control control : controls) {
			FluvialSettingDescriptor descriptor = control.descriptor();
			AbstractWidget widget = control.widget();
			String name = descriptor.translationKey();
			String tooltip = name + ".tooltip";
			assertTrue(keys(widget.getMessage()).contains(name), descriptor.id() + " shows its translated name");
			assertNotNull(widget.getTooltip(), descriptor.id() + " has a tooltip");
			assertEquals(Set.of(tooltip), keys(message(widget.getTooltip())), descriptor.id() + " tooltip key");
			for (String key : List.of(name, tooltip)) {
				assertTrue(english.has(key) && !english.get(key).getAsString().isBlank(), "en_us " + key);
				assertTrue(chinese.has(key) && !chinese.get(key).getAsString().isBlank(), "zh_cn " + key);
			}
			assertNotEquals(english.get(tooltip).getAsString(), chinese.get(tooltip).getAsString(), "zh_cn " + tooltip + " is translated");
			assertTrue(widget.active, descriptor.id() + " is usable on a multi-island preset");

			int before = changes.get();
			if (descriptor.kind() == NumericKind.CHOICE) {
				CycleButton<?> cycle = (CycleButton<?>) widget;
				Set<Double> reached = new HashSet<>();
				int count = FluvialQuality.values().length;
				int start = (int) descriptor.get(settings);
				for (int i = 0; i < count; i++) {
					cycle.mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
					if (i == 0) {
						int first = (int) descriptor.get(settings);
						// Scrolling down is CycleButton.cycleValue(1), the same step as a click.
						assertEquals((start + 1) % count, first, "the first click moves one step on from the shown quality, not from the list's start");
					}
					reached.add(descriptor.get(settings));
					assertNotNull(cycle.getTooltip(), "the quality tooltip survives a click");
				}
				Set<Double> range = new HashSet<>();
				for (double value = descriptor.minimum(); value <= descriptor.maximum(); value++) {
					range.add(value);
				}
				assertEquals(range, reached, "the quality cycle reaches exactly the descriptor's choices");
				assertEquals(FluvialSettingDescriptor.SETTINGS.get(0).defaultValue(), descriptor.get(settings), "a full cycle returns to the start");
			} else if (widget instanceof Slider slider) {
				assertEquals(descriptor.minimum(), slider.getMin(), 1.0E-6D, descriptor.id() + " slider minimum");
				assertEquals(descriptor.maximum(), slider.getMax(), 1.0E-6D, descriptor.id() + " slider maximum");
				slider.setValue(0.0D);
				slider.applyValue();
				assertEquals(descriptor.minimum(), descriptor.get(settings), descriptor.id() + " at the left end");
				slider.setValue(1.0D);
				slider.applyValue();
				assertEquals(descriptor.maximum(), descriptor.get(settings), descriptor.id() + " at the right end");
				for (double position : new double[] { 0.13D, 0.5D, 0.65D, 0.99D }) {
					slider.setValue(position);
					slider.applyValue();
					assertEquals(slider.scaleValue(position), descriptor.get(settings), 1.0E-6D, descriptor.id() + " stores what it shows at " + position);
				}
				assertTrue(FluvialSettingDescriptor.validate(settings).isEmpty());
			} else {
				assertEquals("evolutionSeed", descriptor.id(), descriptor.id() + " is neither a cycle nor a slider");
				assertEquals(Integer.MIN_VALUE, descriptor.minimum(), "a random int is always inside the seed's range");
				assertEquals(Integer.MAX_VALUE, descriptor.maximum(), "a random int is always inside the seed's range");
				ValueButton<?> button = (ValueButton<?>) widget;
				button.onPress();
				assertEquals(((Integer) button.getValue()).doubleValue(), descriptor.get(settings), "the seed shown is the seed set");
			}
			assertTrue(changes.get() > before, descriptor.id() + " tells the page that the draft changed");
		}
	}

	// A single continent computes exactly one island, so the count is fixed there: the slider shows the one that is computed and
	// says why it cannot move, while the stored count stays for a later switch to several continents.
	@Test
	void aSingleContinentComputesOneIsland() throws Exception {
		var settings = FluvialErosionSettings.makeDefault();
		settings.maximumComputedIslands = 4;
		for (RealisticControls.Control control : RealisticControls.build(settings, ContinentType.SINGLE, () -> {})) {
			assertEquals(!control.descriptor().id().equals("maximumComputedIslands"), control.widget().active, control.descriptor().id());
		}
		AbstractWidget single = islands(RealisticControls.build(settings, ContinentType.SINGLE, () -> {}));
		Component shown = single.getMessage();
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_SINGLE_CONTINENT, ((TranslatableContents) shown.getContents()).getKey(),
			"the greyed count says why it is fixed");
		JsonObject english = TranslationCoverageTest.lang("en_us");
		JsonObject chinese = TranslationCoverageTest.lang("zh_cn");
		assertEquals("Islands: 1 (single continent)", render(shown, english, "%s: %s"), "a single continent shows the one island it computes");
		assertEquals("计算岛屿数：1（单一大陆）", render(shown, chinese, "%s：%s"), "a single continent shows the one island it computes");
		assertEquals(4, settings.maximumComputedIslands, "the stored count is kept");
		AbstractWidget several = islands(RealisticControls.build(settings, ContinentType.MULTI_IMPROVED, () -> {}));
		assertTrue(several.active, "several continents let the count move");
		assertEquals("Islands: 4", render(several.getMessage(), english, "%s: %s"), "several continents show the stored count");
	}

	private static AbstractWidget islands(List<RealisticControls.Control> controls) {
		return controls.stream().filter(control -> control.descriptor().id().equals("maximumComputedIslands")).findFirst().orElseThrow()
			.widget();
	}

	// The text a language file renders for a component: its own pattern with the arguments in place, then its siblings. Vanilla's
	// name-and-value pattern is not in our files, so the caller gives it: "%s: %s" in English, "%s：%s" in Chinese.
	private static String render(Component component, JsonObject language, String nameValue) {
		StringBuilder text = new StringBuilder();
		if (component.getContents() instanceof TranslatableContents translatable) {
			String key = translatable.getKey();
			String pattern = key.equals("options.generic_value") ? nameValue : language.has(key) ? language.get(key).getAsString() : key;
			Object[] args = translatable.getArgs();
			int next = 0;
			for (int i = 0; i < pattern.length(); i++) {
				if (pattern.startsWith("%s", i)) {
					Object arg = next < args.length ? args[next++] : "";
					text.append(arg instanceof Component inner ? render(inner, language, nameValue) : String.valueOf(arg));
					i++;
				} else {
					text.append(pattern.charAt(i));
				}
			}
		} else {
			component.getContents().visit(part -> {
				text.append(part);
				return java.util.Optional.empty();
			});
		}
		for (Component sibling : component.getSiblings()) {
			text.append(render(sibling, language, nameValue));
		}
		return text.toString();
	}

	static Component message(Tooltip tooltip) throws ReflectiveOperationException {
		Field field = Tooltip.class.getDeclaredField("message");
		field.setAccessible(true);
		return (Component) field.get(tooltip);
	}

	static Set<String> keys(Component component) {
		Set<String> keys = new HashSet<>();
		collect(component, keys);
		return keys;
	}

	private static void collect(Component component, Set<String> keys) {
		if (component.getContents() instanceof TranslatableContents translatable) {
			keys.add(translatable.getKey());
			for (Object argument : translatable.getArgs()) {
				if (argument instanceof Component nested) {
					collect(nested, keys);
				}
			}
		}
		component.getSiblings().forEach((sibling) -> collect(sibling, keys));
	}
}
