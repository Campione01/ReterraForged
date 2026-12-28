package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class LandHeightsTest {
	@Test
	void aBoundHasNoHeightAndOnlyFinishedPagesWithMatchingKeysAreHandedOff() {
		var bits = new GeodesicLandRegions().landBits();
		bits.keepHeights();
		var cache = bits.heights();
		bits.store(-1, 2, true);
		var page = cache.page();
		page.put(-32, 32, 0.3125f, 7, -2);
		page.put(-48, 32, 0.5f, 8, -2);
		cache.publish(-1, 0, page);
		var late = cache.page();
		late.put(16, 0, 0.25f, 7, -2);
		var reader = cache.reader();
		cache.publish(0, 0, late);
		assertEquals(0, reader.height(16, 0));
		assertEquals(0, reader.height(-16, 32));
		assertEquals(0, reader.height(-48, 32));
		assertEquals(0, reader.height(-31, 32));
		assertEquals(0.3125f, reader.height(-32, 32));
		assertEquals(HydrologyDomainDescriptor.pack(7, -2), reader.riverMap());
		bits.releaseHeights();
		assertNull(bits.heights());
		assertEquals(1, bits.peek(-1, 2));
	}

	@Test
	void aWidePageKeepsOnlyTheEvenGridWithoutAliasingTheOthers() {
		var cache = new LandHeights();
		var page = new LandHeights.Page(1);
		page.put(480, -32, 0.875f, 3, 1);
		page.put(496, -32, 0.25f, 3, 1);
		cache.publish(0, -1, page);
		var reader = cache.reader();
		assertEquals(0.875f, reader.height(480, -32));
		assertEquals(0, reader.height(496, -32));
		assertEquals(0, reader.height(480, -16));
	}
}
