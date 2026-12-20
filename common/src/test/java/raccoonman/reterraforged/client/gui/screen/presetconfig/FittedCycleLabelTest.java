package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Tooltips;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * E3: at 400 GUI pixels wide the preview columns are 71 wide, and 预览模式：分层设色高程 ran past its button. The button shows the
 * view's name alone there, or cut with an ellipsis, and its tooltip carries the full label above the help; a wide button is as before.
 */
class FittedCycleLabelTest {
	private static final int NARROW = 71;
	private final Language previous = Language.getInstance();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@AfterEach
	void restoreLanguage() {
		Language.inject(this.previous);
	}

	@Test
	void theLabelFallsBackToTheValueThenAnEllipsis() {
		var width = GameFontWidth.INSTANCE;
		var chinese = FittedCycleLabel.fit("预览模式：分层设色高程", "分层设色高程", NARROW, width);
		assertEquals(new FittedCycleLabel.Fit("分层设色高程", true), chinese);
		assertEquals(new FittedCycleLabel.Fit("预览模式：分层设色高程", false), FittedCycleLabel.fit("预览模式：分层设色高程", "分层设色高程", 200, width));
		var english = FittedCycleLabel.fit("Preview: Topographic Contours", "Topographic Contours", NARROW, width);
		assertTrue(english.shortened());
		assertTrue(english.shown().endsWith(FluvialText.ELLIPSIS) && "Topographic Contours".startsWith(english.shown().replace(FluvialText.ELLIPSIS, "")), english.shown());
		assertTrue(width.applyAsInt(english.shown()) <= NARROW - 2 * FittedCycleLabel.MARGIN, english.shown());
	}

	@Test
	void theRenderModeButtonFitsAndKeepsItsFullLabelOnHover() throws Exception {
		for (String code : List.of("zh_cn", "en_us")) {
			FluvialCalcPanelTest.use(code);
			Component name = Component.translatable(RTFTranslationKeys.GUI_BUTTON_RENDER_MODE);
			Component help = Component.translatable(Tooltips.translationKey(RTFTranslationKeys.GUI_BUTTON_RENDER_MODE));
			CycleButton<RenderMode> button = PresetWidgets.createEnumCycle(List.of(RenderMode.values()), RenderMode.HYPSOMETRIC,
				RTFTranslationKeys.GUI_BUTTON_RENDER_MODE, (cycle, value) -> FittedCycleLabel.apply(cycle, name, FittedCycleLabelTest::valueName, help,
					GameFontWidth.INSTANCE));
			button.setWidth(NARROW);
			FittedCycleLabel.apply(button, name, FittedCycleLabelTest::valueName, help, GameFontWidth.INSTANCE);
			String full = Component.translatable("options.generic_value", name, valueName(RenderMode.HYPSOMETRIC)).getString();
			String shown = button.getMessage().getString();
			assertTrue(GameFontWidth.INSTANCE.applyAsInt(shown) <= NARROW - 4, code + " fits: " + shown);
			assertFalse(shown.equals(full), code + " is shortened");
			String tooltip = RealisticControlsTest.message(button.getTooltip()).getString();
			assertTrue(tooltip.startsWith(full + "\n") && tooltip.endsWith(help.getString()), code + " tooltip: " + tooltip);

			// A click relabels the button before the callback, which fits the next view again.
			button.mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
			assertTrue(GameFontWidth.INSTANCE.applyAsInt(button.getMessage().getString()) <= NARROW - 4, code + " after a click: " + button.getMessage().getString());

			button.setWidth(300);
			FittedCycleLabel.apply(button, name, FittedCycleLabelTest::valueName, help, GameFontWidth.INSTANCE);
			assertEquals(Component.translatable("options.generic_value", name, valueName(button.getValue())).getString(), button.getMessage().getString(), code);
			assertEquals(help.getString(), RealisticControlsTest.message(button.getTooltip()).getString(), code + " a wide button keeps its help alone");
		}
	}

	private static Component valueName(RenderMode mode) {
		return Component.translatable(RTFTranslationKeys.enumValue(mode));
	}
}
