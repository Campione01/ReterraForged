package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntPredicate;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.DeltaShore;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;

/**
 * Preview contexts get a result's overlay through a wrapper that only swallows release. A method of the overlay interface that
 * the wrapper leaves at its default would make the preview draw other terrain than the world generates.
 */
public class RetainedOverlayTest {

	@Test
	public void theWrapperOverridesEveryOverlayMethod() throws Exception {
		List<String> missing = new ArrayList<>();
		for (Method method : FluvialOverlay.class.getMethods()) {
			if (Modifier.isStatic(method.getModifiers())) {
				continue;
			}
			Method own = FluvialPreviewCoordinator.RetainedOverlay.class.getMethod(method.getName(), method.getParameterTypes());
			if (own.getDeclaringClass() != FluvialPreviewCoordinator.RetainedOverlay.class) {
				missing.add(method.toString());
			}
		}
		assertTrue(missing.isEmpty(), "RetainedOverlay must delegate these overlay methods: " + missing);
	}

	@Test
	public void everythingButReleaseReachesTheDelegate() {
		Recording delegate = new Recording();
		FluvialOverlay wrapper = new FluvialPreviewCoordinator.RetainedOverlay(delegate);
		Cell cell = new Cell();
		Object scratch = wrapper.newScratch();
		assertSame(delegate.scratch, scratch);
		assertSame(delegate.lease, wrapper.retain(0.0F, 0.0F, 1.0F, 1.0F), "a preview read holds the delegate's own lease");
		assertSame(delegate.lease, wrapper.retainRange(16_777_217, -4, 16_777_219, 12));
		assertSame(FluvialOverlay.RangeStatus.NO_EFFECT, wrapper.classifyRange(16_777_217, -4, 16_777_219, 12));
		assertSame(delegate, wrapper.searchOwner());
		wrapper.intersects(0.0F, 0.0F, 1.0F, 1.0F);
		wrapper.owns(1.0F, 2.0F);
		wrapper.suppressesLegacyRivers(cell, 1.0F, 2.0F);
		wrapper.mark(cell, 1.0F, 2.0F);
		wrapper.compose(cell, 1.0F, 2.0F);
		wrapper.mark(cell, 1.0F, 2.0F, scratch);
		wrapper.lock(cell, 1.0F, 2.0F, scratch);
		wrapper.compose(cell, 1.0F, 2.0F, scratch);
		assertSame(delegate.layers, wrapper.hardFaceLayers(1, 2, true));
		wrapper.keepsSurface(1, 2, scratch);
		assertEquals(delegate.flow, wrapper.riverFlow(1, 2, scratch));
		assertEquals(delegate.plannedFlow, wrapper.plannedRiverFlow(1, 2, 63, 4, scratch));
		assertSame(delegate.shore, wrapper.deltaShore(1.0F, 2.0F), "the new land of a delta reads the delegate's shore");
		LandTemperature land = target -> 0.5F;
		wrapper.bindLandTemperature(land);
		assertSame(land, wrapper.landTemperature(), "the lake climate rule reads the delegate's land");
		wrapper.release();
		assertEquals(List.of("newScratch", "retain", "retainRange", "classifyRange", "searchOwner", "intersects", "owns", "suppressesLegacyRivers", "mark", "compose", "markScratch", "lock",
			"composeScratch", "hardFaceLayers", "keepsSurface", "riverFlow", "plannedRiverFlow", "deltaShore", "bindLandTemperature",
			"landTemperature"), delegate.calls);
	}

	private static final class Recording implements FluvialOverlay {
		final List<String> calls = new ArrayList<>();
		final Object scratch = new Object();
		final IntPredicate layers = y -> y == 42;
		final DeltaShore shore = new DeltaShore(1, 2);
		final byte flow = 77;
		final byte plannedFlow = 31;
		final ReadLease lease = () -> { };
		LandTemperature land;

		@Override
		public ReadLease retain(float minX, float minZ, float maxX, float maxZ) {
			this.calls.add("retain");
			return this.lease;
		}

		@Override
		public ReadLease retainRange(int minX, int minZ, int maxX, int maxZ) {
			assertEquals(16_777_217, minX);
			assertEquals(-4, minZ);
			assertEquals(16_777_219, maxX);
			assertEquals(12, maxZ);
			this.calls.add("retainRange");
			return this.lease;
		}

		@Override
		public RangeStatus classifyRange(int minX, int minZ, int maxX, int maxZ) {
			assertEquals(16_777_217, minX);
			assertEquals(-4, minZ);
			assertEquals(16_777_219, maxX);
			assertEquals(12, maxZ);
			this.calls.add("classifyRange");
			return RangeStatus.NO_EFFECT;
		}

		@Override
		public FluvialOverlay searchOwner() {
			this.calls.add("searchOwner");
			return this;
		}

		@Override
		public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
			this.calls.add("intersects");
			return true;
		}

		@Override
		public boolean owns(float x, float z) {
			this.calls.add("owns");
			return true;
		}

		@Override
		public boolean suppressesLegacyRivers(Cell cell, float x, float z) {
			this.calls.add("suppressesLegacyRivers");
			return true;
		}

		@Override
		public void mark(Cell cell, float x, float z) {
			this.calls.add("mark");
		}

		@Override
		public boolean compose(Cell cell, float x, float z) {
			this.calls.add("compose");
			return true;
		}

		@Override
		public Object newScratch() {
			this.calls.add("newScratch");
			return this.scratch;
		}

		@Override
		public void mark(Cell cell, float x, float z, Object scratch) {
			assertSame(this.scratch, scratch);
			this.calls.add("markScratch");
		}

		@Override
		public void lock(Cell cell, float x, float z, Object scratch) {
			assertSame(this.scratch, scratch);
			this.calls.add("lock");
		}

		@Override
		public boolean compose(Cell cell, float x, float z, Object scratch) {
			assertSame(this.scratch, scratch);
			this.calls.add("composeScratch");
			return true;
		}

		@Override
		public IntPredicate hardFaceLayers(int x, int z, boolean gorge) {
			assertEquals(1, x);
			assertEquals(2, z);
			assertTrue(gorge);
			this.calls.add("hardFaceLayers");
			return this.layers;
		}

		@Override
		public boolean keepsSurface(int x, int z, Object scratch) {
			assertSame(this.scratch, scratch);
			this.calls.add("keepsSurface");
			return true;
		}

		@Override
		public byte riverFlow(int x, int z, Object scratch) {
			assertEquals(1, x);
			assertEquals(2, z);
			assertSame(this.scratch, scratch);
			this.calls.add("riverFlow");
			return this.flow;
		}

		@Override
		public byte plannedRiverFlow(int x, int z, int waterY, int place, Object scratch) {
			assertEquals(1, x);
			assertEquals(2, z);
			assertEquals(63, waterY);
			assertEquals(4, place);
			assertSame(this.scratch, scratch);
			this.calls.add("plannedRiverFlow");
			return this.plannedFlow;
		}

		@Override
		public DeltaShore deltaShore(float x, float z) {
			assertEquals(1.0F, x);
			assertEquals(2.0F, z);
			this.calls.add("deltaShore");
			return this.shore;
		}

		@Override
		public void bindLandTemperature(LandTemperature land) {
			this.calls.add("bindLandTemperature");
			this.land = land;
		}

		@Override
		public LandTemperature landTemperature() {
			this.calls.add("landTemperature");
			return this.land;
		}

		@Override
		public void release() {
			this.calls.add("release");
		}
	}
}
