package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.WorkingSurfaceFixture;

class NativeProofBatchTest {
	@Test
	void sixteenPrivateFloodsRetainTheExactPerimeterRunoffAndOwnerReadOrder() {
		var fixture = new WorkingSurfaceFixture(10, 5);
		for (int i = 0; i < fixture.state.lattice.size; i++) {
			if (fixture.state.active(i)) fixture.state.z[i] += (i % 3 - 1) * 0.03125f;
		}
		var view = fixture.view(0.875);
		var frame = new Bounds(0, 0, 32, 32);
		var coverage = new NativeAdaptiveCoverage(frame, SolveControl.NONE,
			(x, z) -> (x & 7) == 1 && (z & 7) == 6 ? Kind.SEA : Kind.OWNED);
		var scalar = new NativeAdaptivePasses(8, coverage, SolveControl.NONE);
		var expected = new NativeAdaptivePasses.Proof[16];
		var actual = new NativeAdaptivePasses.Value[16];
		var commits = new ArrayList<Leaf>();
		var leaves = new Leaf[16];
		Thread coordinator = Thread.currentThread();
		var workers = new AtomicInteger();
		try (var rows = new RowParallel(16, task -> {
			workers.incrementAndGet();
			return new Thread(task);
		})) {
			var batch = new NativeProofBatch(view, rows, (leaf, sample) -> {
				assertSame(coordinator, Thread.currentThread());
				commits.add(leaf);
			});
			for (int i = 0; i < leaves.length; i++) {
				int x0 = (i % 4) * 8, z0 = (i / 4) * 8;
				var box = new Bounds(x0, z0, x0 + 8, z0 + 8);
				var area = coverage.coverage(box);
				var base = scalar.prove(box, area.owned(), (x, z) -> new Sample(raw(x, z), rain(x, z)), null);
				var site = new Site(base.x(), base.z(), base.sample(), Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
				leaves[i] = new Leaf(box, 8, area, site);
				expected[i] = scalar.prove(box, area.owned(), (x, z) -> view.sample(x, z, raw(x, z), rain(x, z)), site);
				int[] previous = {-1}, reads = {0};
				actual[i] = batch.stage(leaves[i], coverage, unused -> { throw new AssertionError("mixed support prefill"); }, (x, z) -> {
					assertSame(coordinator, Thread.currentThread());
					int at = (z - z0) * 8 + x - x0;
					assertTrue(at > previous[0]);
					previous[0] = at;
					reads[0]++;
					return raw(x, z);
				}, SolveControl.NONE);
				assertEquals(area.owned(), reads[0]);
				batch.remember(leaves[i], actual[i]);
			}
			batch.publish();
		}
		assertEquals(16, workers.get());
		assertEquals(Arrays.asList(leaves), commits);
		for (int i = 0; i < leaves.length; i++) {
			var a = actual[i].result();
			var b = expected[i];
			assertEquals(b.x(), a.x());
			assertEquals(b.z(), a.z());
			assertEquals(Float.floatToRawIntBits(b.sample().elevation()), Float.floatToRawIntBits(a.sample().elevation()));
			assertEquals(Double.doubleToRawLongBits(b.sample().runoff()), Double.doubleToRawLongBits(a.sample().runoff()));
			for (int j = 0; j < b.perimeter().length; j++) {
				assertEquals(Float.floatToRawIntBits(b.perimeter()[j]), Float.floatToRawIntBits(a.perimeter()[j]));
			}
		}
	}

	private static float raw(int x, int z) {
		int r = Math.max(Math.abs((x & 7) - 3), Math.abs((z & 7) - 4));
		return r == 1 ? 5f : r == 0 ? -2f : (x + z) % 5 == 0 ? -0f : 0f;
	}

	private static double rain(int x, int z) { return x % 7 == 0 ? 1.0e14 : 1.0 / (1 + z); }
}
