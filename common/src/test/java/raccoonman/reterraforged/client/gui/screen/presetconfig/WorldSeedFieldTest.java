package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The seed field of the editor takes every seed of 64 bits and reports a finished number only. */
class WorldSeedFieldTest {
	private final List<Long> entered = new ArrayList<>();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void readsTheFullSignedRangeAndNothingElse() {
		assertEquals(OptionalLong.of(Long.MIN_VALUE), WorldSeedField.parse(Long.toString(Long.MIN_VALUE)));
		assertEquals(OptionalLong.of(Long.MAX_VALUE), WorldSeedField.parse(Long.toString(Long.MAX_VALUE)));
		assertEquals(OptionalLong.of(-4_294_967_297L), WorldSeedField.parse("-4294967297"));
		for (String text : List.of("", "-", "9223372036854775808", "-9223372036854775809", "-92233720368547758080", "000000000000000000001", "+1", " 42", "42 ")) {
			assertTrue(WorldSeedField.parse(text).isEmpty(), "'" + text + "'");
		}
	}

	@Test
	void openingAndShowingASeedReportsNothing() {
		var field = this.field(3_000_000_000L);
		assertEquals("3000000000", field.getValue());
		field.show(-7L);
		assertEquals("-7", field.getValue());
		assertEquals(List.of(), this.entered);
	}

	@Test
	void typingReportsEveryFinishedNumberOnce() {
		var field = this.field(5L);
		field.setValue("");
		field.insertText("-");
		assertEquals(List.of(), this.entered);
		field.insertText("9");
		field.insertText("x");
		field.insertText("223372036854775808");
		assertEquals(List.of(-9L, Long.MIN_VALUE), this.entered);
		field.setValue("-9223372036854775808");
		assertEquals(2, this.entered.size(), "the same number again is no change");
	}

	@Test
	void aPasteThatIsTooLongIsNotCutToAnotherSeed() {
		var field = this.field(5L);
		field.setValue("");
		field.insertText("123456789012345678901234567890");
		assertEquals(List.of(), this.entered);
	}

	@Test
	void anUnfinishedNumberGivesWayToTheSeedInForceWhenTheFieldIsLeft() {
		var field = this.field(5L);
		field.setFocused(true);
		field.setValue("42");
		field.setValue("-");
		assertEquals("-", field.getValue());
		field.setFocused(false);
		assertEquals("42", field.getValue());
		assertEquals(List.of(42L), this.entered);
	}

	@Test
	void theRandomButtonReportsTheSeedItShows() {
		var field = this.field(5L);
		field.roll();
		assertEquals(1, this.entered.size());
		assertEquals(Long.toString(this.entered.getFirst()), field.getValue());
	}

	@Test
	void aSeedTheFieldIsTooNarrowForStandsAboveItsHelp() throws Exception {
		var field = this.field(Long.MIN_VALUE);
		field.setWidth(EditorLayout.of(480, 270).seedRow()[0].width());
		field.update(GameFontWidth.INSTANCE);
		assertTrue(RealisticControlsTest.message(field.getTooltip()).getString().startsWith("-9223372036854775808\n"));
		field.setWidth(EditorLayout.of(640, 400).seedRow()[0].width());
		field.update(GameFontWidth.INSTANCE);
		assertFalse(RealisticControlsTest.message(field.getTooltip()).getString().contains("9223372036854775808"));
	}

	@Test
	void aLockedFieldTakesNoText() {
		var field = this.field(5L);
		field.setLocked(true);
		field.setFocused(true);
		assertFalse(field.charTyped('1', 0));
		field.setLocked(false);
		assertTrue(field.charTyped('1', 0));
	}

	private WorldSeedField field(long seed) {
		return new WorldSeedField(null, seed, this.entered::add);
	}
}
