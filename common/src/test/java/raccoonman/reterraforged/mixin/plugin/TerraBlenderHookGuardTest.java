package raccoonman.reterraforged.mixin.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import raccoonman.reterraforged.compat.hooks.TerraBlenderHooks;

class TerraBlenderHookGuardTest {
	private static final String HOST = "terrablender/mixin/MixinParameterList";
	private static final String TARGET = "net/minecraft/world/level/biome/Climate$ParameterList";
	private static final String PKG = "raccoonman.reterraforged.mixin.";
	private static final String PARAMETER = "terrablender.MixinParameterList";
	private static final List<String> CLIMATE = List.of("terrablender.MixinClimateSampler", "terrablender.MixinNoiseChunk", "terrablender.MixinTargetPoint");
	private static final String WARNING = "[reterraforged] hook unavailable: parameter-list -> " + TARGET + "#";
	private static final String POSITIONAL = "findValuePositional(Lnet/minecraft/world/level/biome/Climate$TargetPoint;III)Ljava/lang/Object;";
	private static final String INITIALIZE = "initializeForTerraBlender(Lnet/minecraft/core/RegistryAccess;Lterrablender/api/RegionType;J)V";

	@Test
	void buildDependencyPassesSilently() {
		var warnings = new ArrayList<String>();
		assertAccepted(plugin(node -> {}, warnings));
		assertEquals(List.of(), warnings);
		System.out.println("PASS stock-build-dependency all four mixins selected; warnings=0");
	}

	@Test
	void unrelatedInstructionAndFieldPassSilently() {
		var warnings = new ArrayList<String>();
		var plugin = plugin(host -> {
			host.fields.add(new FieldNode(Opcodes.ACC_PRIVATE, "fixtureUnrelated", "I", null, null));
			method(host, "findValuePositional").instructions.insert(new InsnNode(Opcodes.NOP));
		}, warnings);
		assertAccepted(plugin);
		assertEquals(List.of(), warnings);
		System.out.println("PASS mutant unrelated-instruction-and-field all four mixins selected; warnings=0");
	}

	@Test
	void removedInvokeSkipsOnlyParameterList() {
		var warnings = new ArrayList<String>();
		var plugin = plugin(host -> {
			var positional = method(host, "findValuePositional");
			var anchor = positional.instructions.iterator();
			while (anchor.hasNext()) {
				var instruction = anchor.next();
				if (instruction instanceof MethodInsnNode call && call.owner.equals(HOST)
					&& call.name.equals("getUniqueness") && call.desc.equals("(III)I")) {
					var replacement = new InsnList();
					replacement.add(new InsnNode(Opcodes.POP2));
					replacement.add(new InsnNode(Opcodes.POP2));
					replacement.add(new InsnNode(Opcodes.ICONST_0));
					positional.instructions.insertBefore(call, replacement);
					positional.instructions.remove(call);
					return;
				}
			}
			throw new AssertionError("The anchor to remove is missing from the stock dependency");
		}, warnings);
		assertParameterSkipped(plugin, warnings, WARNING + POSITIONAL + " (INVOKE " + TARGET + "#getUniqueness(III)I)");
		System.out.println("PASS mutant removed-positional-invoke only parameter-list skipped; warnings=1");
	}

	@Test
	void renamedInitializerSkipsOnlyParameterList() {
		var warnings = new ArrayList<String>();
		var plugin = plugin(host -> method(host, "initializeForTerraBlender").name = "fixtureRenamedInitializer", warnings);
		assertParameterSkipped(plugin, warnings, WARNING + INITIALIZE + " (method)");
		System.out.println("PASS mutant renamed-initializer only parameter-list skipped; warnings=1");
	}

	@Test
	void absentHostSkipsProbingAndKeepsVanillaMixins() {
		var warnings = new ArrayList<String>();
		var reads = new AtomicInteger();
		var plugin = new MixinPlugin(() -> false, () -> {
			reads.incrementAndGet();
			throw new AssertionError("A missing host must bypass bytecode probing");
		}, warnings::add);
		assertTrue(plugin.getMixins().isEmpty());
		assertFalse(plugin.shouldApplyMixin(null, PKG + PARAMETER));
		assertTrue(plugin.shouldApplyMixin(null, PKG + "MixinRandomState"));
		assertEquals(0, reads.get());
		assertEquals(List.of(), warnings);
		System.out.println("PASS terrablender-absent guard reads=0; warnings=0; vanilla mixins unchanged");
	}

	private static void assertAccepted(MixinPlugin plugin) {
		assertEquals(4, plugin.getMixins().size());
		assertTrue(plugin.getMixins().contains(PARAMETER));
		assertTrue(plugin.getMixins().containsAll(CLIMATE));
		assertTrue(plugin.shouldApplyMixin(null, PKG + PARAMETER));
	}

	private static void assertParameterSkipped(MixinPlugin plugin, List<String> warnings, String expected) {
		assertEquals(CLIMATE, plugin.getMixins());
		assertFalse(plugin.shouldApplyMixin(null, PKG + PARAMETER));
		assertEquals(CLIMATE, plugin.getMixins());
		assertEquals(List.of(expected), warnings);
		System.out.println(warnings.getFirst());
	}

	private static MixinPlugin plugin(Consumer<ClassNode> mutation, List<String> warnings) {
		return new MixinPlugin(() -> true, () -> new TerraBlenderHooks(name -> {
			ClassNode node = load(name);
			if (name.equals(HOST)) {
				mutation.accept(node);
			}
			return node;
		}, TerraBlenderHookGuardTest::configured), warnings::add);
	}

	private static ClassNode load(String name) throws IOException, ClassNotFoundException {
		try (var stream = TerraBlenderHookGuardTest.class.getResourceAsStream('/' + name + ".class")) {
			if (stream == null) {
				throw new ClassNotFoundException(name);
			}
			var node = new ClassNode();
			new ClassReader(stream).accept(node, 0);
			return node;
		}
	}

	private static boolean configured(String mixin) {
		try (var stream = TerraBlenderHookGuardTest.class.getResourceAsStream("/terrablender.mixins.json")) {
			assertNotNull(stream);
			return TerraBlenderHooks.configured(new InputStreamReader(stream, StandardCharsets.UTF_8), mixin);
		} catch (IOException exception) {
			throw new AssertionError(exception);
		}
	}

	private static MethodNode method(ClassNode host, String name) {
		return host.methods.stream().filter(method -> method.name.equals(name)).findFirst().orElseThrow();
	}
}
