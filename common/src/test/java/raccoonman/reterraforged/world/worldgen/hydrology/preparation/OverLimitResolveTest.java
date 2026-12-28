package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Scope;

/**
 * Review B M1, B1 and delta md3 on the editor side, on reviewer B's strips: whichever start the resolve takes and in whatever
 * order, the over-limit region has the one world refusal (only memory is per session), the failed flood is not repeated, and
 * ordinary islands nearby still resolve.
 */
class OverLimitResolveTest {
	private static final AtomicLong SAMPLES = new AtomicLong();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	static boolean strips(int x, int z) {
		SAMPLES.incrementAndGet();
		if (Math.abs(z) <= 7 && (x >= 0 && x <= 1040 || x >= 1264 && x <= 170_000)) return true;
		if ((Math.abs(x - 1040) <= 7 || Math.abs(x - 1264) <= 7) && z >= -1600 && z <= 0) return true;
		if (Math.abs(z + 1600) <= 7 && x >= 1040 && x <= 1264) return true;
		if (Math.abs(x - 5000) <= 120 && Math.abs(z - 600) <= 120) return true;
		return Math.abs(x + 20000) <= 160 && Math.abs(z) <= 160;
	}

	@Test
	void bothStripsAreWorldRefusalsAndTheFloodIsNotRepeated() {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		var preparation = CanonicalWorldFixture.preparation(preset, 42L, () -> 2L << 30, OverLimitResolveTest::strips, new AtomicInteger());
		long before = SAMPLES.get();
		var small = assertInstanceOf(LandmassPreparation.Refused.class, resolve(preparation, 0, 0));
		long flood = SAMPLES.get() - before;
		assertEquals(Scope.WORLD, small.scope(), "S: the region flood's extent at the fixed limit is a property of the world");
		assertEquals(CanonicalLandmassResolver.IncompleteReason.EXTENT, small.fineDiscovery().reason());
		assertOverLimit(small);
		assertOverLimit(assertInstanceOf(LandmassPreparation.Refused.class, resolve(preparation, 1280, 0)));
		before = SAMPLES.get();
		for (int[] start : new int[][] {{512, 0}, {1040, -800}, {100_000, 0}}) {
			assertOverLimit(assertInstanceOf(LandmassPreparation.Refused.class, resolve(preparation, start[0], start[1])));
		}
		long repeated = SAMPLES.get() - before;
		System.out.printf("B1/M1 editor: first resolve %d samples, three later over-limit resolves %d%n", flood, repeated);
		assertTrue(flood > 10_000, "the first resolve floods the strip: " + flood);
		assertTrue(repeated * 10 < flood, "the failed flood is remembered: " + repeated + " samples after " + flood);
		assertInstanceOf(LandmassPreparation.Resolved.class, resolve(preparation, 5000, 600), "N beside the strip");
		assertInstanceOf(LandmassPreparation.Resolved.class, resolve(preparation, -20000, 0), "the far island");
	}

	/** Review B delta md3: from the far end first, then the near one, the resolves meet other limits first; the refusal is the same. */
	@Test
	void theRefusalDoesNotDependOnTheQueryOrder() {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		var preparation = CanonicalWorldFixture.preparation(preset, 42L, () -> 2L << 30, OverLimitResolveTest::strips, new AtomicInteger());
		for (int[] start : new int[][] {{169_984, 0}, {100_000, 0}, {1280, 0}, {0, 0}, {512, 0}, {1040, -800}}) {
			assertOverLimit(assertInstanceOf(LandmassPreparation.Refused.class, resolve(preparation, start[0], start[1])));
		}
	}

	private static void assertOverLimit(LandmassPreparation.Refused refused) {
		assertEquals(LandmassPreparation.FailureKind.TOO_LARGE, refused.kind(), refused.toString());
		assertEquals(Scope.WORLD, refused.scope());
		var limits = CanonicalLandmassResolver.Limits.BEFORE_LARGE_LANDMASSES;
		assertEquals(LandmassPreparation.overLimitMessage(limits), refused.message());
		assertEquals(limits, refused.identityLimits());
	}

	private static LandmassPreparation.Resolution resolve(LandmassPreparation preparation, int x, int z) {
		return preparation.resolve(new BlockPos(x, 64, z), PreparationWork.fixed(2, Thread.NORM_PRIORITY - 1, () -> false));
	}
}
