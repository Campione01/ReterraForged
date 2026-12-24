package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;

import net.minecraft.world.level.ChunkPos;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;

/**
 * Use the pre-fix A8 overlay and treasure predicate as the HOT oracle. Only these classes and their nested classes
 * are isolated. Both sides share the same published island and the same strict candidate-base
 * reader API. The old compose calls sample, never the new sampleForPlacement entry point.
 */
final class A8HotReference implements AutoCloseable {
	private final URLClassLoader classes;
	private final Method shore;
	final GeneratorContext context;

	A8HotReference(A8ShoreFixture fixture, Path root) throws Exception {
		String overlayName = RealisticFluvialOverlay.class.getName();
		String structureName = "raccoonman.reterraforged.mixin.MixinStructure";
		var dependencies = new ClassLoader(getClass().getClassLoader()) {
			@Override
			protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
				if (name.equals(overlayName) || name.startsWith(overlayName + "$") || name.equals(structureName)) {
					throw new ClassNotFoundException(name);
				}
				return super.loadClass(name, resolve);
			}
		};
		classes = new URLClassLoader(new URL[]{root.toUri().toURL()}, dependencies);
		shore = classes.loadClass(structureName).getDeclaredMethod("reterraforged$isTreasureShore", GeneratorContext.class, ChunkPos.class);
		shore.setAccessible(true);
		var type = classes.loadClass(overlayName);
		var oldIsland = classes.loadClass(overlayName + "$Island");
		var island = fixture.overlay.islands().getFirst();
		var fields = RealisticFluvialOverlay.Island.class.getRecordComponents();
		Class<?>[] types = new Class<?>[fields.length];
		Object[] values = new Object[fields.length];
		for (int i = 0; i < fields.length; i++) {
			types[i] = fields[i].getType();
			values[i] = fields[i].getAccessor().invoke(island);
		}
		Object original = oldIsland.getConstructor(types).newInstance(values);
		var source = fixture.context;
		var overlay = (FluvialOverlay) type.getConstructor(List.class, int.class).newInstance(List.of(original), source.levels.worldHeight);
		overlay.bindLandTemperature(fixture.overlay.landTemperature());
		context = GeneratorContext.makeCached(source.preset, source.noiseLookup, 14, A8ShoreFixture.TILE_SIZE,
			A8ShoreFixture.BATCH_COUNT, false, overlay);
	}

	boolean treasureShore(ChunkPos pos) throws ReflectiveOperationException {
		return (boolean) shore.invoke(null, context, pos);
	}

	@Override
	public void close() throws java.io.IOException {
		context.close();
		classes.close();
	}
}
