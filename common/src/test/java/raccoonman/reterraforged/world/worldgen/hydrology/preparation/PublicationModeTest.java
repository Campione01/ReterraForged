package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PublicationModeTest {
	@Test void hybridIsTheDefaultAndNativeCanBeSelected() {
		assertEquals(PublicationMode.HYBRID, PublicationMode.selected());
		assertEquals(PublicationMode.NATIVE, PublicationMode.parse(null));
		assertEquals(PublicationMode.NATIVE, PublicationMode.parse("native"));
		assertEquals(PublicationMode.HYBRID, PublicationMode.parse("hybrid"));
	}
}
