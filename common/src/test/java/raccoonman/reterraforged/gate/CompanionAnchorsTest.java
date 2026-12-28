package raccoonman.reterraforged.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

/** A wrapper needs an instruction in the named body, even if the same callee still exists elsewhere. */
class CompanionAnchorsTest {
	private static final String LIST = "/gates/companion-anchors-v1.tsv";
	private final Map<String, ClassNode> classes = new HashMap<>();

	@Test
	void companionSitesRemainInTheirDeclaredBodies() throws IOException {
		var failures = new ArrayList<String>();
		int sites = 0;
		try (var input = getClass().getResourceAsStream(LIST)) {
			assertNotNull(input, LIST);
			for (String line : new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().toList()) {
				if (line.startsWith("#")) continue;
				String[] fields = line.split("\t", -1);
				assertEquals(10, fields.length, line);
				check(fields, failures);
				sites++;
			}
		}
		assertTrue(sites > 0, LIST);
		assertTrue(failures.isEmpty(), () -> failures.size() + " unmet companion site(s)\n" + String.join("\n", failures));
	}

	private void check(String[] f, List<String> failures) throws IOException {
		var site = new Site(f[3], f[4], f[5], f[6]);
		int ordinal = Integer.parseInt(f[7]);
		int expected = Integer.parseInt(f[8]);
		var method = declared(f[0], f[1], f[2]);
		int found = 0;
		if (method != null) {
			for (var step : method.instructions) {
				if (step.getOpcode() < 0) continue;
				if (site.matches(step)) found++;
				if (site.op.equals("HEAD")) break;
			}
		}
		if (method == null || found != expected || ordinal >= found) {
			failures.add(f[9] + " in " + f[0] + "." + f[1] + f[2] + " needs " + site.op + " "
				+ site.owner + "." + site.name + site.desc + " ordinal " + ordinal + " count " + expected
				+ (method == null ? ", missing declared body" : ", found " + found));
		}
	}

	private MethodNode declared(String owner, String name, String desc) throws IOException {
		var node = classes.get(owner);
		if (node == null) {
			try (var input = getClass().getResourceAsStream("/" + owner + ".class")) {
				if (input == null) return null;
				node = new ClassNode();
				new ClassReader(input).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
				classes.put(owner, node);
			}
		}
		for (var method : node.methods) {
			if (method.name.equals(name) && method.desc.equals(desc)) return method;
		}
		return null;
	}

	private record Site(String op, String owner, String name, String desc) {
		boolean matches(AbstractInsnNode step) {
			int code = step.getOpcode();
			return switch (op) {
				case "INVOKE" -> step instanceof MethodInsnNode m && owner.equals(m.owner) && name.equals(m.name) && desc.equals(m.desc);
				case "FIELD" -> step instanceof FieldInsnNode f && owner.equals(f.owner) && name.equals(f.name) && desc.equals(f.desc);
				case "NEW" -> code == Opcodes.NEW && owner.equals(((TypeInsnNode) step).desc);
				case "HEAD" -> true;
				case "RETURN" -> code >= Opcodes.IRETURN && code <= Opcodes.RETURN;
				case "LDC" -> {
					if (step instanceof LdcInsnNode ldc) yield desc.equals(String.valueOf(ldc.cst));
					if (code == Opcodes.BIPUSH || code == Opcodes.SIPUSH) yield desc.equals(Integer.toString(((IntInsnNode) step).operand));
					yield code >= Opcodes.ICONST_M1 && code <= Opcodes.ICONST_5 && desc.equals(Integer.toString(code - Opcodes.ICONST_0));
				}
				default -> throw new IllegalArgumentException(op);
			};
		}
	}
}
