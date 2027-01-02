package raccoonman.reterraforged.compat.hooks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** A pack checks the hooks against an updated host with the manifest alone, so no mixin, handler or member of the common config may be left out of it. */
class HooksManifestTest {
	/** The mixins of another mod that the manifest lists under that mod, by a branch of another form. */
	private static final Map<String, String> OTHER_BRANCHES = Map.of("lithostitched.MixinInjectorBiomeSource", "lithostitched-biome-source");
	private static final String ANNOTATIONS = "Lorg/spongepowered/asm/mixin/";

	@Test
	void everyMixinHandlerAndMemberHasAnEntry() throws Exception {
		List<JsonObject> hooks = new ArrayList<>();
		for (JsonElement host : read("/META-INF/hooks/reterraforged.json").getAsJsonArray("hosts")) {
			for (JsonElement hook : host.getAsJsonObject().getAsJsonArray("hooks")) {
				hooks.add(hook.getAsJsonObject());
			}
		}
		List<String> branches = hooks.stream().map(hook -> hook.get("branch").getAsString()).toList();

		JsonObject config = read("/reterraforged-common.mixins.json");
		List<String> missing = new ArrayList<>();
		for (String side : List.of("mixins", "client", "server")) {
			for (JsonElement entry : config.getAsJsonArray(side)) {
				String name = entry.getAsString();
				String prefix = "mixin-" + name.substring(name.lastIndexOf('.') + 1) + "-";
				if (branches.contains(OTHER_BRANCHES.get(name))) {
					continue;
				}
				if (branches.stream().noneMatch(branch -> branch.startsWith(prefix))) {
					missing.add(name);
				}
				ClassNode mixin = mixinClass(name);
				for (var method : mixin.methods) {
					if (annotations(method.visibleAnnotations).anyMatch(HooksManifestTest::injects) && !branches.contains(prefix + method.name)) {
						missing.add(name + " " + method.name);
					}
				}
				// A member may stand in the entry of the handler that needs it, so every entry of the mixin counts.
				List<JsonObject> listed = hooks.stream().filter(hook -> hook.get("branch").getAsString().startsWith(prefix) && hook.has("members"))
					.flatMap(hook -> hook.getAsJsonArray("members").asList().stream()).map(JsonElement::getAsJsonObject).toList();
				for (var field : mixin.fields) {
					if (annotations(field.visibleAnnotations).anyMatch(annotation -> annotation.desc.equals(ANNOTATIONS + "Shadow;"))
							&& !lists(listed, field.name, field.desc)) {
						missing.add(name + " member " + field.name);
					}
				}
				for (var method : mixin.methods) {
					annotations(method.visibleAnnotations).forEach(annotation -> {
						if (annotation.desc.equals(ANNOTATIONS + "Shadow;") && !lists(listed, method.name, method.desc)) {
							missing.add(name + " member " + method.name);
						}
						if (annotation.desc.equals(ANNOTATIONS + "gen/Accessor;") || annotation.desc.equals(ANNOTATIONS + "gen/Invoker;")) {
							String target = (String) annotation.values.get(annotation.values.indexOf("value") + 1);
							if (!lists(listed, target, null)) {
								missing.add(name + " member " + target);
							}
						}
					});
				}
			}
		}
		assertEquals(List.of(), missing, "mixins, handlers and members without a manifest entry");
	}

	private static boolean injects(AnnotationNode annotation) {
		return annotation.desc.startsWith(ANNOTATIONS + "injection/") || annotation.desc.startsWith("Lcom/llamalad7/mixinextras/injector/")
			|| annotation.desc.equals(ANNOTATIONS + "Overwrite;");
	}

	/** @param desc null for an accessor or invoker, whose own descriptor is not that of its target */
	private static boolean lists(List<JsonObject> members, String name, String desc) {
		return members.stream().anyMatch(member -> member.get("name").getAsString().equals(name)
			&& (desc == null || member.get("desc").getAsString().equals(desc)));
	}

	private static Stream<AnnotationNode> annotations(List<AnnotationNode> all) {
		return all == null ? Stream.empty() : all.stream();
	}

	private static ClassNode mixinClass(String mixin) throws Exception {
		String resource = "/raccoonman/reterraforged/mixin/" + mixin.replace('.', '/') + ".class";
		try (InputStream input = HooksManifestTest.class.getResourceAsStream(resource)) {
			assertNotNull(input, resource);
			var node = new ClassNode();
			new ClassReader(input).accept(node, ClassReader.SKIP_CODE);
			return node;
		}
	}

	private static JsonObject read(String resource) throws Exception {
		try (InputStream input = HooksManifestTest.class.getResourceAsStream(resource)) {
			assertNotNull(input, resource);
			return JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
		}
	}
}
