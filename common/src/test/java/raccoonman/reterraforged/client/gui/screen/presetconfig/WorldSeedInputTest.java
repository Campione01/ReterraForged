package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalLong;

import org.junit.jupiter.api.Test;

class WorldSeedInputTest {
	@Test
	void parsesTheFullSignedLongRange() {
		assertEquals(OptionalLong.of(Long.MIN_VALUE), WorldSeedInput.parse(Long.toString(Long.MIN_VALUE)));
		assertEquals(OptionalLong.of(Long.MAX_VALUE), WorldSeedInput.parse(Long.toString(Long.MAX_VALUE)));
		assertEquals(OptionalLong.of(-4_294_967_297L), WorldSeedInput.parse("-4294967297"));
	}

	@Test
	void rejectsIncompleteAndOutOfRangeValues() {
		assertTrue(WorldSeedInput.parse("").isEmpty());
		assertTrue(WorldSeedInput.parse("-").isEmpty());
		assertTrue(WorldSeedInput.parse("9223372036854775808").isEmpty());
		assertTrue(WorldSeedInput.parse("-9223372036854775809").isEmpty());
		assertTrue(WorldSeedInput.parse("-92233720368547758080").isEmpty());
		assertTrue(WorldSeedInput.parse("000000000000000000001").isEmpty());
		assertTrue(WorldSeedInput.parse("+1").isEmpty());
		assertTrue(WorldSeedInput.parse(" 42").isEmpty());
		assertTrue(WorldSeedInput.parse("42 ").isEmpty());
	}
}
