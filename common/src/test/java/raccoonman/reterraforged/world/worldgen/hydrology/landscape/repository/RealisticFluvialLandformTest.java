package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Modifier;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;

class RealisticFluvialLandformTest {
	@Test
	void mapsEveryReaderLandform() throws IllegalAccessException {
		for (var field : BlockSample.class.getFields()) {
			int modifiers = field.getModifiers();
			if (field.getType() == byte.class && Modifier.isStatic(modifiers) && Modifier.isFinal(modifiers)) {
				byte landform = field.getByte(null);
				assertDoesNotThrow(() -> { RealisticFluvialOverlay.landform(landform); }, field.getName());
			}
		}
		assertEquals(FluvialLandform.FLOODPLAIN, RealisticFluvialOverlay.landform(BlockSample.DEPOSIT));
	}
}
