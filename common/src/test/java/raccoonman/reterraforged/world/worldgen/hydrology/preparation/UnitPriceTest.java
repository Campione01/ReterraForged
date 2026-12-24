package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

import static org.junit.jupiter.api.Assertions.*;

class UnitPriceTest {
	@Test void onlyNamedPricesEnableRecording() {
		assertFalse(UnitPriceTrace.enabled(null));
		assertFalse(UnitPriceTrace.enabled("true"));
		assertTrue(UnitPriceTrace.enabled("original"));
		assertTrue(UnitPriceTrace.enabled("fast"));
	}

	@Test void simultaneousViewsDistinguishHitsReplaysAndChangedApronMarks(@TempDir Path folder) throws IOException {
		TestContexts.bootstrapMinecraft();
		var context = CanonicalWorldFixture.context(TestContexts.preset(), 0, (x, z) -> true, new AtomicInteger());
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		var account = new IslandParts((name, capacity, live) -> assertTrue(capacity >= live));
		try (var trace = new UnitPriceTrace(account, "0\tisland\tpreset\t1", layout, 1, "fast", folder);
			 var first = new NativeAdaptivePlacementBase(context, marks(false), layout, SolveControl.NONE,
				b -> true, trace.view("Q4_TRIAL"))) {
			double height = first.height(2, 3);
			assertEquals(height, first.height(2, 3));
			try (var same = new NativeAdaptivePlacementBase(context, marks(false), layout, SolveControl.NONE,
					b -> true, trace.view("Q4_TRIAL"))) {
				assertEquals(height, same.height(2, 3));
			}
			try (var changed = new NativeAdaptivePlacementBase(context, marks(true), layout, SolveControl.NONE,
					b -> true, trace.view("Q4_FINAL"))) {
				changed.height(2, 3);
			}
		} finally {
			context.close();
		}
		assertEquals(0, account.live());
		var rows = Files.readAllLines(folder.resolve("unitprice-tiles.tsv"));
		assertEquals(4, rows.size());
		var header = Arrays.asList(rows.getFirst().split("\t"));
		assertEquals("SAME_KEY", rows.get(1).split("\t")[header.indexOf("visit")]);
		assertEquals("MARK_CHANGED", rows.get(2).split("\t")[header.indexOf("visit")]);
		assertEquals("1", rows.get(2).split("\t")[header.indexOf("oldVersionsHeld")]);
		assertEquals("2", rows.get(3).split("\t")[header.indexOf("reads")]);
		assertEquals(3, Files.readAllLines(folder.resolve("unitprice-union.tsv")).size());
	}

	private static FluvialOverlay marks(boolean apron) {
		return new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return true; }
			@Override public void mark(Cell cell, float x, float z) { cell.erosionMask = apron && x < 0; }
			@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError(); }
		};
	}
}
