package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodNode;

import raccoonman.reterraforged.compat.beard.ForestCode;
import raccoonman.reterraforged.test.WovenGame;

class BeardReachTest {
	private static final String ROAD = "net/shiroha233/roadweaver/", BEARD = "net/minecraft/world/level/levelgen/Beardifier";

	@Test
	void sixModsAndUnrelatedAccessorsKeepEveryBlock(@TempDir Path folder) throws Exception {
		String reason = run(folder, BeardReachProbe.class);
		assertTrue(reason.contains("unexpected density at the first excluded height"), reason);
		for (String mod : List.of("LITHOSTITCHED", "GOLEM_DUNGEONS", "IRONS_SPELLBOOKS", "MOOGS_STRUCTURES", "YUNGSAPI", "ROADWEAVER")) {
			assertTrue(reason.contains(mod), reason);
		}
	}

	@Test
	void seventhModRestoresTheFullScan(@TempDir Path folder) throws Exception {
		String reason = run(folder, BeardReachProbe.Unknown.class, "reterraforged-other-beard-test.mixins.json");
		assertTrue(reason.contains("MixinRoadInTheSky"), reason);
	}

	@Test
	void additionalHandlerRestoresTheFullScan(@TempDir Path folder) throws Exception {
		standIn(folder, ROAD + "mixin/neoforge/BeardifierMixin", type -> {
			var original = type.methods.stream().filter(m -> m.name.equals("roadweaver$addRoadDensity")).findFirst().orElseThrow();
			var extra = new MethodNode(original.access, "roadweaver$extra", original.desc, null, null);
			original.accept(extra);
			type.methods.add(extra);
		});
		String reason = run(folder, BeardReachProbe.Unknown.class);
		assertTrue(reason.contains("roadweaver.mixin.neoforge.BeardifierMixin"), reason);
	}

	@Test
	void missingGetterRestoresTheFullScan(@TempDir Path folder) throws Exception {
		standIn(folder, ROAD + "worldgen/road/RoadDensityStamp", type -> type.methods.removeIf(m -> m.name.equals("targetY")));
		String reason = run(folder, BeardReachProbe.Unknown.class);
		assertTrue(reason.contains("missing method") && reason.contains("targetY"), reason);
	}

	@Test
	void theForestsListEndsNothingWhileItIsEmpty(@TempDir Path folder) throws Exception {
		write(BEARD, WovenGame.transformed(folder, BEARD), ForestCode::addTo);
		String reason = run(folder, BeardReachProbe.Forest.class);
		assertTrue(reason.contains("unexpected density at the first excluded height") && reason.contains("TWILIGHT_FOREST"), reason);
		assertTrue(reason.contains("WARN"), reason);
	}

	@Test
	void otherCodeBeforeAnyMixinRestoresTheFullScan(@TempDir Path folder) throws Exception {
		write(BEARD, WovenGame.transformed(folder, BEARD), type -> {
			ForestCode.addTo(type);
			ForestCode.compute(type).instructions.insert(new InsnNode(Opcodes.NOP));
		});
		String reason = run(folder, BeardReachProbe.Unknown.class);
		assertTrue(reason.contains("other code in " + BEARD + ".compute"), reason);
	}

	/** Put only this test fixture ahead of the other stand-ins on the woven game's class path. */
	private static void standIn(Path folder, String name, Consumer<ClassNode> change) throws Exception {
		write(name, folder.resolve("services").resolve(name + ".class"), change);
	}

	private static void write(String name, Path output, Consumer<ClassNode> change) throws Exception {
		var type = new ClassNode();
		try (var input = BeardReachTest.class.getResourceAsStream("/" + name + ".class")) {
			new ClassReader(input).accept(type, 0);
		}
		change.accept(type);
		var writer = new ClassWriter(0);
		type.accept(writer);
		Files.createDirectories(output.getParent());
		Files.write(output, writer.toByteArray());
	}

	private static String run(Path folder, Class<?> program, String... extra) throws Exception {
		var configs = new ArrayList<String>();
		configs.add("reterraforged-common.mixins.json");
		for (String mod : List.of("litho", "golem", "iron", "moog", "yung", "road", "access")) {
			configs.add("reterraforged-beard-" + mod + "-test.mixins.json");
		}
		configs.addAll(List.of(extra));
		WovenGame.run(folder, program, configs.toArray(String[]::new));
		var output = Files.readAllLines(folder.resolve("output.txt"));
		output.stream().filter(line -> line.contains("[beard]")).forEach(System.out::println);
		var reasons = output.stream().filter(line -> line.contains("terrain adaptation has been changed: ")).toList();
		assertEquals(1, reasons.size(), reasons.toString());
		return reasons.getFirst();
	}
}
