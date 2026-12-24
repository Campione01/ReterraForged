package raccoonman.reterraforged.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

/**
 * Companion mods use or hook the members of this list, private ones and generated names included. Each switches a feature off when one of its
 * members is gone or has another descriptor. The list is made from their hooks and byte code: before a member on it changes, its users have to be
 * told, and the list is made again.
 */
class CompanionMembersTest {
	private static final String LIST = "/gates/companion-members.tsv";
	private final Map<String, ClassNode> classes = new HashMap<>();

	@Test
	void everyMemberThatCompanionModsUseIsThere() throws IOException {
		List<String> missing = new ArrayList<>();
		int members = 0;
		for (String line : lines()) {
			if (line.startsWith("#")) continue;
			String[] member = line.split("\t", -1);
			assertEquals(4, member.length, line);
			members++;
			if (!this.has(member[0], member[1], member[2], member[3])) missing.add(line.replace('\t', ' '));
		}
		assertFalse(members == 0, "the list is empty");
		assertEquals(List.of(), missing, "companion mods use these members");
	}

	/** Also where the class inherits it. */
	private boolean has(String owner, String name, String descriptor, String kind) throws IOException {
		var node = this.read(owner);
		if (node == null) return false;
		boolean own = switch (kind) {
			case "class" -> true;
			case "field" -> node.fields.stream().anyMatch(field -> field.name.equals(name) && field.desc.equals(descriptor));
			case "ctor", "method" -> node.methods.stream().anyMatch(method -> method.name.equals(name) && method.desc.equals(descriptor));
			default -> throw new IllegalArgumentException(kind);
		};
		if (own || kind.equals("ctor")) return own;
		if (node.superName != null && this.has(node.superName, name, descriptor, kind)) return true;
		for (String parent : node.interfaces) if (this.has(parent, name, descriptor, kind)) return true;
		return false;
	}

	private ClassNode read(String name) throws IOException {
		var known = this.classes.get(name);
		if (known != null) return known;
		try (InputStream in = ClassLoader.getSystemResourceAsStream(name + ".class")) {
			if (in == null) return null;
			var node = new ClassNode();
			new ClassReader(in).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
			this.classes.put(name, node);
			return node;
		}
	}

	private static List<String> lines() throws IOException {
		try (InputStream in = CompanionMembersTest.class.getResourceAsStream(LIST)) {
			return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
		}
	}
}
