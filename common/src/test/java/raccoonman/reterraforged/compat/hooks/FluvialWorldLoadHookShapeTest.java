package raccoonman.reterraforged.compat.hooks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import com.google.gson.JsonParser;

import net.minecraft.client.Minecraft;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess;

class FluvialWorldLoadHookShapeTest {
	@Test
	void clientOnlyCancellableHeadHookMatchesTheRealWorldLoadMethod() throws Exception {
		String mixinName = "MixinMinecraftWorldLoad";
		ClassNode mixin = new ClassNode();
		try (InputStream input = getClass().getResourceAsStream("/raccoonman/reterraforged/mixin/" + mixinName + ".class")) {
			assertNotNull(input);
			new ClassReader(input.readAllBytes()).accept(mixin, 0);
		}
		var target = Minecraft.class.getDeclaredMethod("doWorldLoad", LevelStorageAccess.class, PackRepository.class, WorldStem.class, boolean.class);
		String targetDescriptor = Type.getMethodDescriptor(target);
		var targetMixin = mixin.invisibleAnnotations.stream().filter(a -> a.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;")).findFirst().orElseThrow();
		assertEquals(List.of(Type.getType(Minecraft.class)), annotationValue(targetMixin, "value"));
		List<MethodNode> hooks = mixin.methods.stream().filter(method -> inject(method) != null).toList();
		assertEquals(1, hooks.size());
		MethodNode hook = hooks.getFirst();
		AnnotationNode inject = inject(hook);
		assertEquals(List.of(target.getName() + targetDescriptor), annotationValue(inject, "method"));
		Object at = annotationValue(inject, "at");
		assertTrue(at instanceof List<?> points && points.size() == 1 && annotationValue((AnnotationNode) points.getFirst(), "value").equals("HEAD"));
		assertEquals(true, annotationValue(inject, "cancellable"));
		assertEquals(1, annotationValue(inject, "require"));
		assertEquals(targetDescriptor.replace(")", "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)"), hook.desc);

		try (InputStream input = getClass().getResourceAsStream("/reterraforged-common.mixins.json")) {
			assertNotNull(input);
			var spec = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
			assertEquals("raccoonman.reterraforged.mixin", spec.get("package").getAsString());
			assertEquals(1L, spec.getAsJsonArray("client").asList().stream().filter(entry -> entry.getAsString().equals(mixinName)).count());
			assertFalse(spec.getAsJsonArray("mixins").asList().stream().anyMatch(entry -> entry.getAsString().equals(mixinName)));
		}
	}

	private static AnnotationNode inject(MethodNode method) {
		if (method.visibleAnnotations == null) {
			return null;
		}
		return method.visibleAnnotations.stream().filter(a -> a.desc.equals("Lorg/spongepowered/asm/mixin/injection/Inject;")).findFirst().orElse(null);
	}

	private static Object annotationValue(AnnotationNode annotation, String key) {
		int index = annotation.values.indexOf(key);
		return index < 0 ? null : annotation.values.get(index + 1);
	}
}
