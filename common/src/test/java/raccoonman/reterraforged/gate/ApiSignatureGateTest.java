package raccoonman.reterraforged.gate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodNode;

import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;

/**
 * Gate G4: every non-private member that add-ons may link against keeps existing. New members are allowed; a removed or
 * changed signature fails. Covers the classes named in the add-on contract plus the classes REALISTIC will touch, and the
 * mixin classes add-ons rely on (their targets and injector descriptors are read from the class files).
 */
class ApiSignatureGateTest {
	static final List<String> CLASSES = List.of(
		"raccoonman.reterraforged.world.worldgen.GeneratorContext",
		"raccoonman.reterraforged.world.worldgen.RTFRandomState",
		"raccoonman.reterraforged.world.worldgen.WorldFilters",
		"raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile",
		"raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile$Chunk",
		"raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache",
		"raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileFactory",
		"raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator",
		"raccoonman.reterraforged.world.worldgen.cell.Cell",
		"raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap",
		"raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels",
		"raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup",
		"raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler",
		"raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler$Field",
		"raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler$Cache2d",
		"raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler$CacheChunk",
		"raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler$Marker",
		"raccoonman.reterraforged.world.worldgen.structure.rule.StructureRule",
		"raccoonman.reterraforged.world.worldgen.terrablender.TBCompat",
		"raccoonman.reterraforged.world.worldgen.terrablender.TBClimateSampler",
		"raccoonman.reterraforged.world.worldgen.terrablender.TBTargetPoint",
		"raccoonman.reterraforged.world.worldgen.feature.placement.BlacklistDimensionFilter",
		"raccoonman.reterraforged.config.PerformanceConfig",
		"raccoonman.reterraforged.concurrent.ThreadPools",
		"raccoonman.reterraforged.concurrent.cache.Cache",
		"raccoonman.reterraforged.concurrent.cache.CacheEntry",
		"raccoonman.reterraforged.data.worldgen.preset.settings.Preset",
		"raccoonman.reterraforged.data.worldgen.preset.settings.RiverSettings",
		"raccoonman.reterraforged.mixin.MixinRandomState",
		"raccoonman.reterraforged.mixin.MixinNoiseChunk",
		"raccoonman.reterraforged.mixin.MixinStructure",
		"raccoonman.reterraforged.mixin.MixinChunkMap",
		"raccoonman.reterraforged.mixin.MixinSurfaceSystem"
	);

	@Test
	void addOnSignaturesStayAvailable() throws Exception {
		Map<String, String> entries = new TreeMap<>();
		ClassLoader loader = ApiSignatureGateTest.class.getClassLoader();
		for (String name : CLASSES) {
			Class<?> owner = Class.forName(name, false, loader);
			String simple = name.substring(name.lastIndexOf('.') + 1);
			entries.put(simple + "|class", compact(classHeader(owner)));
			for (Constructor<?> constructor : owner.getDeclaredConstructors()) {
				if (visible(constructor.getModifiers())) {
					entries.put(simple + "|" + compact(executable(constructor, "<init>", null)), annotations(constructor.getDeclaredAnnotations()));
				}
			}
			for (Method method : owner.getDeclaredMethods()) {
				if (visible(method.getModifiers()) && !method.isSynthetic()) {
					entries.put(simple + "|" + compact(executable(method, method.getName(), method.getGenericReturnType())), annotations(method.getDeclaredAnnotations()));
				}
			}
			for (Field field : owner.getDeclaredFields()) {
				if (visible(field.getModifiers()) && !field.isSynthetic()) {
					String text = access(field.getModifiers()) + (Modifier.isStatic(field.getModifiers()) ? "static " : "") + (Modifier.isFinal(field.getModifiers()) ? "final " : "")
						+ field.getGenericType().getTypeName() + " " + field.getName();
					entries.put(simple + "|" + compact(text), "field");
				}
			}
			if (name.startsWith("raccoonman.reterraforged.mixin.")) {
				mixinAnnotations(owner, simple, entries);
			}
		}
		GateGolden.checkSubset("g4-api", entries);
	}

	/**
	 * A private method, so it is not among the members above. An add-on hooks it to limit the threads of predicted tiles and to compress tiles,
	 * and gives up both when its shape changes.
	 */
	@Test
	void theMethodThatMakesTilesKeepsItsShape() throws Exception {
		ClassNode node = new ClassNode();
		try (InputStream input = TileGenerator.class.getResourceAsStream("TileGenerator.class")) {
			new ClassReader(input).accept(node, 0);
		}
		List<MethodNode> methods = node.methods.stream().filter(method -> method.name.equals("generateTile")).toList();
		assertEquals(List.of("(IIZFFFZ)Ljava/util/concurrent/CompletableFuture;"), methods.stream().map(method -> method.desc).toList());
		assertTrue(Stream.of(methods.getFirst().instructions.toArray())
			.anyMatch(step -> step instanceof FieldInsnNode field && field.name.equals("executor")), "it reads its executor itself");
	}

	/** Mixin annotations are class-retained; read them from the class file: the targets and every injector's descriptor. */
	private static void mixinAnnotations(Class<?> owner, String simple, Map<String, String> entries) throws Exception {
		ClassNode node = new ClassNode();
		try (InputStream input = owner.getClassLoader().getResourceAsStream(owner.getName().replace('.', '/') + ".class")) {
			new ClassReader(input).accept(node, ClassReader.SKIP_CODE);
		}
		entries.put(simple + "|@class", compact(annotationList(node.invisibleAnnotations) + annotationList(node.visibleAnnotations)));
		for (MethodNode method : node.methods) {
			String annotations = annotationList(method.invisibleAnnotations) + annotationList(method.visibleAnnotations);
			if (annotations.contains("org/spongepowered/")) {
				entries.put(simple + "|@" + method.name + method.desc, compact(annotations));
			}
		}
	}

	private static String annotationList(List<AnnotationNode> annotations) {
		if (annotations == null) {
			return "";
		}
		StringBuilder text = new StringBuilder();
		for (AnnotationNode annotation : annotations) {
			text.append(format(annotation));
		}
		return text.toString();
	}

	private static String format(Object value) {
		if (value instanceof AnnotationNode annotation) {
			StringBuilder text = new StringBuilder(annotation.desc).append('{');
			if (annotation.values != null) {
				for (int i = 0; i < annotation.values.size(); i += 2) {
					text.append(i == 0 ? "" : ",").append(annotation.values.get(i)).append('=').append(format(annotation.values.get(i + 1)));
				}
			}
			return text.append('}').toString();
		}
		if (value instanceof List<?> list) {
			StringBuilder text = new StringBuilder("[");
			for (int i = 0; i < list.size(); i++) {
				text.append(i == 0 ? "" : ",").append(format(list.get(i)));
			}
			return text.append(']').toString();
		}
		if (value instanceof String[] enumValue) {
			return enumValue[0] + "." + enumValue[1];
		}
		return String.valueOf(value);
	}

	private static boolean visible(int modifiers) {
		return !Modifier.isPrivate(modifiers);
	}

	private static String access(int modifiers) {
		return Modifier.isPublic(modifiers) ? "public " : Modifier.isProtected(modifiers) ? "protected " : "package ";
	}

	private static String classHeader(Class<?> owner) {
		StringBuilder text = new StringBuilder(access(owner.getModifiers()));
		text.append(owner.isInterface() ? "interface" : owner.isEnum() ? "enum" : owner.isRecord() ? "record" : "class");
		if (owner.getGenericSuperclass() != null && owner.getSuperclass() != Object.class && !owner.isEnum() && !owner.isRecord()) {
			text.append(":extends:").append(owner.getGenericSuperclass().getTypeName());
		}
		List<String> interfaces = new ArrayList<>();
		for (Type type : owner.getGenericInterfaces()) {
			interfaces.add(type.getTypeName());
		}
		interfaces.sort(null);
		for (String type : interfaces) {
			text.append(":implements:").append(type);
		}
		return text.toString();
	}

	private static String executable(Executable executable, String name, Type returnType) {
		StringBuilder text = new StringBuilder(access(executable.getModifiers()));
		if (Modifier.isStatic(executable.getModifiers())) {
			text.append("static ");
		}
		if (returnType != null) {
			text.append(returnType.getTypeName()).append(' ');
		}
		text.append(name).append('(');
		Type[] parameters = executable.getGenericParameterTypes();
		for (int i = 0; i < parameters.length; i++) {
			text.append(i == 0 ? "" : ",").append(parameters[i].getTypeName());
		}
		return text.append(')').toString();
	}

	// Reflection sees the class-retained mixin annotations only after another test has bootstrapped Mixin, so they are read
	// from the class file instead (mixinAnnotations) and members carry no annotation text.
	private static String annotations(Annotation[] annotations) {
		return "member";
	}

	private static String compact(String text) {
		return text.replace(", ", ",").replace(' ', '_');
	}
}
