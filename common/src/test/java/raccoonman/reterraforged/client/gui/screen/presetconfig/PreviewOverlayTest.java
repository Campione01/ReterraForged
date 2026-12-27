package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.CountingOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;

/** The editor's preview contexts take exactly the overlay the editor gives them, never one a running server level registered. */
class PreviewOverlayTest {
	private static final int SEED = 42;
	private static final String CONTEXT = "raccoonman/reterraforged/world/worldgen/GeneratorContext";

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void aRegisteredOverlayForTheSamePresetAndSeedIsNeverCalled() {
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		CountingOverlay counting = new CountingOverlay(new FluvialOverlay() {
			@Override
			public boolean owns(float x, float z) {
				return true;
			}

			@Override
			public void mark(Cell cell, float x, float z) {
			}

			@Override
			public boolean compose(Cell cell, float x, float z) {
				return false;
			}
		});
		FluvialOverlayRegistry.Registration registration = FluvialOverlayRegistry.global().register(counting, SEED, FluvialOverlayRegistry.OVERWORLD, preset, null);
		try {
			assertTrue(FluvialOverlayRegistry.global().lookup(preset, SEED) == counting, "the overlay is registered for this preset and seed");
			GeneratorContext context = PreviewTerrain.makeContext(preset, TestContexts.noise(preset), SEED, 2, Runnable::run, null);
			try {
				assertNull(context.fluvialOverlay());
				context.generator.generateZoomed(0, 0, 4, false).join();
			} finally {
				context.close();
			}
			// The overload without the parameter would have taken it: the probe is sharp.
			GeneratorContext implicit = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), SEED, PreviewScale.MAP_TILE_FACTOR, 0, 2);
			try {
				assertTrue(implicit.fluvialOverlay() == counting, "the registry answers the implicit overload");
			} finally {
				implicit.close();
			}
			counting.release.set(0);
			assertEquals(0, counting.intersects.get() + counting.owns.get() + counting.mark.get() + counting.compose.get() + counting.release.get(), "the registered overlay was consulted");
		} finally {
			FluvialOverlayRegistry.global().unregister(registration);
		}
	}

	@Test
	void theEditorBuildsContextsOnlyThroughTheOverloadsWithAnOverlay() throws Exception {
		int explicit = 0;
		List<String> implicit = new ArrayList<>();
		for (String name : List.of("PreviewTerrain", "PreviewTerrain$Request", "PreviewCanvas", "MapPreview", "IsometricPreview", "PreviewPanel", "EditorHydrology", "PresetConfigScreen")) {
			ClassNode node = new ClassNode();
			try (InputStream input = PreviewOverlayTest.class.getResourceAsStream("/raccoonman/reterraforged/client/gui/screen/presetconfig/" + name + ".class")) {
				assertNotNull(input, name);
				new ClassReader(input.readAllBytes()).accept(node, 0);
			}
			for (MethodNode method : node.methods) {
				for (AbstractInsnNode instruction : method.instructions.toArray()) {
					if (instruction instanceof MethodInsnNode call && call.owner.equals(CONTEXT)
						&& (call.name.startsWith("make") || call.name.equals("<init>"))) {
						if (call.desc.contains("FluvialOverlay;")) {
							explicit++;
						} else {
							implicit.add(name + "." + method.name + " -> " + call.name + call.desc);
						}
					}
				}
			}
		}
		assertTrue(implicit.isEmpty(), "contexts built through the registry: " + implicit);
		assertTrue(explicit >= 1, "the preview context factory uses the explicit overload");
	}
}
