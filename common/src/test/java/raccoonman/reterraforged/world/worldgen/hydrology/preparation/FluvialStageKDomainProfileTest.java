package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;

class FluvialStageKDomainProfileTest {
	@Test
	void explicitPresetArgumentsPreserveReferenceSeeds() {
		var owner = FluvialStageKDomainProfile.Options.parse(new String[] { "owner", "owner.json", "output", "11" });
		var defaults = FluvialStageKDomainProfile.Options.parse(new String[] { "default", "-", "output", "11" });
		assertEquals(42, owner.seed());
		assertEquals(0, defaults.seed());
		assertEquals(11, owner.iterations());
		assertThrows(IllegalArgumentException.class, () -> FluvialStageKDomainProfile.Options.parse(
			new String[] { "default", "owner.json", "output", "11" }));
		assertThrows(IllegalArgumentException.class, () -> FluvialStageKDomainProfile.Options.parse(
			new String[] { "owner", "-", "output", "11" }));
		assertThrows(IllegalArgumentException.class, () -> FluvialStageKDomainProfile.Options.parse(
			new String[] { "owner", "owner.json", "output", "1" }));
	}

	@Test
	void descriptorIdentityIsDeterministicAndPreservesMasks() throws Exception {
		long[] mask = { HydrologyDomainDescriptor.pack(1, 0), HydrologyDomainDescriptor.pack(0, 0) };
		long[] original = mask.clone();
		var first = FluvialStageKDomainProfile.identity(descriptor(mask, 0, false));
		var second = FluvialStageKDomainProfile.identity(descriptor(mask, 0, false));
		assertEquals(first, second);
		assertEquals(64, first.descriptorSha256().length());
		assertEquals(64, first.coarseLandMaskSha256().length());
		assertArrayEquals(original, mask);
	}

	@Test
	void fingerprintDistinguishesMaskChangesFromMetadataChanges() throws Exception {
		long[] mask = { 0, HydrologyDomainDescriptor.pack(1, 0) };
		var first = FluvialStageKDomainProfile.identity(descriptor(mask, 0, false));
		var movedAnchor = FluvialStageKDomainProfile.identity(descriptor(mask, 256, false));
		var changedMask = FluvialStageKDomainProfile.identity(descriptor(new long[] { 0 }, 0, false));
		assertEquals(first.coarseLandMaskSha256(), movedAnchor.coarseLandMaskSha256());
		assertNotEquals(first.descriptorSha256(), movedAnchor.descriptorSha256());
		assertNotEquals(first.coarseLandMaskSha256(), changedMask.coarseLandMaskSha256());
		assertNotEquals(first.contentHashHex(), changedMask.contentHashHex());
	}

	@Test
	void invalidContentAndUnavailableCountersFailInsteadOfReportingZero() {
		assertThrows(IllegalStateException.class, () -> FluvialStageKDomainProfile.identity(descriptor(new long[] { 0 }, 0, true)));
		assertThrows(IllegalStateException.class, () -> FluvialStageKDomainProfile.requiredDelta("allocated", -1, -1));
		assertThrows(IllegalStateException.class, () -> FluvialStageKDomainProfile.requiredDelta("CPU", 20, 19));
		assertEquals(0, FluvialStageKDomainProfile.requiredDelta("CPU", 20, 20));
		assertEquals(25, FluvialStageKDomainProfile.requiredDelta("allocated", 100, 125));
	}

	private static HydrologyDomainDescriptor descriptor(long[] input, int anchorX, boolean corrupt) {
		long[] mask = input.clone();
		Arrays.sort(mask);
		var fingerprint = new IslandDomainFingerprint("1".repeat(64));
		var land = new HydrologyBounds(0, 0, 256, 256);
		var sampling = land.expand(512);
		long[] empty = new long[0];
		long content = HydrologyDomainIntegrity.hash(42, fingerprint.value(), 2, anchorX, 0, land, sampling, 256, 16, 2,
			mask, empty, empty);
		return new HydrologyDomainDescriptor(new HydrologyDomainId("2".repeat(32)), 42, fingerprint, 2, anchorX, 0,
			land, sampling, 256, 16, 2, mask, empty, empty, corrupt ? content + 1 : content);
	}
}
