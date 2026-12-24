package raccoonman.reterraforged.compat.hooks;

import java.io.IOException;
import java.io.Reader;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import com.google.gson.JsonParser;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;

public final class TerraBlenderHooks {
	private static final String MIXIN = "raccoonman/reterraforged/mixin/terrablender/";
	private static final String MC = "net/minecraft/";
	private static final String CLIMATE = MC + "world/level/biome/Climate";
	private static final String LEVELGEN = MC + "world/level/levelgen/";
	private static final String PARAMETER_LIST = CLIMATE + "$ParameterList";
	private static final String SAMPLER = CLIMATE + "$Sampler";
	private static final String TARGET_POINT = CLIMATE + "$TargetPoint";
	private static final String NOISE_CHUNK = LEVELGEN + "NoiseChunk";
	private static final String RANDOM_STATE = LEVELGEN + "RandomState";
	private static final String DENSITY = LEVELGEN + "DensityFunction";
	private static final String REGISTRY_ACCESS = MC + "core/RegistryAccess";
	private static final String RESOURCE_LOCATION = MC + "resources/ResourceLocation";
	private static final String QUART_POS = MC + "core/QuartPos";
	private static final String HOST_MIXIN = "terrablender/mixin/MixinParameterList";
	private static final String HOST_INTERFACE = "terrablender/worldgen/IExtendedParameterList";
	private static final String REGIONS = "terrablender/api/Regions";
	private static final String REGION_TYPE = "terrablender/api/RegionType";

	private static final Hook INITIALIZE = new Hook(PARAMETER_LIST, "initializeForTerraBlender", "(L" + REGISTRY_ACCESS + ";L" + REGION_TYPE + ";J)V");
	private static final Hook POSITIONAL = new Hook(PARAMETER_LIST, "findValuePositional", "(L" + TARGET_POINT + ";III)Ljava/lang/Object;");
	private static final Hook UNIQUENESS = new Hook(PARAMETER_LIST, "getUniqueness", "(III)I");
	private static final Hook SAMPLE = new Hook(SAMPLER, "sample", "(III)L" + TARGET_POINT + ";");
	private static final Hook TARGET_INIT = new Hook(TARGET_POINT, "<init>", "(JJJJJJ)V");
	private static final Hook CHUNK_INIT = new Hook(NOISE_CHUNK, "<init>", "(IL" + RANDOM_STATE + ";IIL"
		+ LEVELGEN + "NoiseSettings;L" + LEVELGEN + "DensityFunctions$BeardifierOrMarker;L"
		+ LEVELGEN + "NoiseGeneratorSettings;L" + LEVELGEN + "Aquifer$FluidPicker;L" + LEVELGEN + "blending/Blender;)V");
	private static final Hook CACHED_SAMPLER = new Hook(NOISE_CHUNK, "cachedClimateSampler", "(L"
		+ LEVELGEN + "NoiseRouter;Ljava/util/List;)L" + SAMPLER + ";");

	// The same common mixins also ship in Fabric's intermediary namespace.
	private static final Map<String, String> INTERMEDIARY = Map.ofEntries(
		Map.entry(CLIMATE, "class_6544"),
		Map.entry(PARAMETER_LIST, "class_6544$class_6547"),
		Map.entry(SAMPLER, "class_6544$class_6552"),
		Map.entry(TARGET_POINT, "class_6544$class_6553"),
		Map.entry(NOISE_CHUNK, "class_6568"),
		Map.entry(RANDOM_STATE, "class_7138"),
		Map.entry(DENSITY, "class_6910"),
		Map.entry(DENSITY + "$FunctionContext", "class_6910$class_6912"),
		Map.entry(DENSITY + "$SinglePointContext", "class_6910$class_6914"),
		Map.entry(LEVELGEN + "NoiseSettings", "class_5309"),
		Map.entry(LEVELGEN + "DensityFunctions$BeardifierOrMarker", "class_6916$class_7050"),
		Map.entry(LEVELGEN + "NoiseGeneratorSettings", "class_5284"),
		Map.entry(LEVELGEN + "Aquifer$FluidPicker", "class_6350$class_6565"),
		Map.entry(LEVELGEN + "blending/Blender", "class_6748"),
		Map.entry(LEVELGEN + "NoiseRouter", "class_6953"),
		Map.entry(REGISTRY_ACCESS, "class_5455"),
		Map.entry(RESOURCE_LOCATION, "class_2960"),
		Map.entry(QUART_POS, "class_5742")
	);

	@FunctionalInterface
	public interface ClassBytes {
		ClassNode read(String internalName) throws ClassNotFoundException, IOException;
	}

	public enum Branch {
		PARAMETER_LIST("parameter-list", INITIALIZE, "MixinParameterList"),
		CLIMATE_UNIQUENESS("climate-uniqueness", SAMPLE, "MixinClimateSampler", "MixinTargetPoint", "MixinNoiseChunk");

		private final String id;
		private final Hook firstHook;
		private final List<String> mixins;

		Branch(String id, Hook firstHook, String... mixins) {
			this.id = id;
			this.firstHook = firstHook;
			this.mixins = List.of(mixins);
		}

		public boolean includes(String mixin) {
			return this.mixins.contains(mixin);
		}
	}

	private record Hook(String owner, String name, String desc) {
		String address() {
			return owner + "#" + name + desc;
		}
	}

	private record Failure(Hook hook, String detail) {
		String warning(Branch branch) {
			return "[reterraforged] hook unavailable: " + branch.id + " -> " + hook.address() + " (" + detail + ")";
		}
	}

	private final ClassBytes bytes;
	private final Predicate<String> hostMixinConfigured;
	private final Map<String, ClassNode> classes = new HashMap<>();
	private final Remapper descriptors = new Remapper() {
		@Override
		public String map(String name) {
			return runtimeClass(name);
		}
	};
	private final boolean intermediary;

	public TerraBlenderHooks(ClassBytes bytes, Predicate<String> hostMixinConfigured) {
		this.bytes = bytes;
		this.hostMixinConfigured = hostMixinConfigured;
		var mixin = read(MIXIN + "MixinClimateSampler");
		this.intermediary = mixin != null && targets(mixin, MC + INTERMEDIARY.get(SAMPLER));
	}

	public static boolean configured(Reader config, String mixin) {
		if (config == null) {
			return false;
		}
		var root = JsonParser.parseReader(config).getAsJsonObject();
		String pkg = root.get("package").getAsString().replace('.', '/') + "/";
		return root.getAsJsonArray("mixins").asList().stream().anyMatch(name -> (pkg + name.getAsString()).equals(mixin));
	}

	public String unavailable(Branch branch) {
		Failure failure = switch (branch) {
			case PARAMETER_LIST -> parameterList();
			case CLIMATE_UNIQUENESS -> climateUniqueness();
		};
		return failure == null ? null : failure.warning(branch);
	}

	private Failure parameterList() {
		ClassNode target = read(runtimeClass(PARAMETER_LIST));
		if (target == null) {
			return missing(INITIALIZE, "target class");
		}
		ClassNode contributor = read(HOST_MIXIN);
		if (contributor == null || !targets(contributor, target.name) || !hostMixinConfigured.test(HOST_MIXIN)
			|| !contributor.interfaces.contains(HOST_INTERFACE)) {
			return missing(INITIALIZE, "TerraBlender mixin contribution");
		}
		MethodNode initialize = method(contributor, INITIALIZE.name, INITIALIZE.desc, null);
		if (initialize == null || !instance(initialize, Opcodes.ACC_PUBLIC)) {
			return missing(INITIALIZE, "method");
		}
		if (!has(initialize, instruction -> instruction.getOpcode() >= 0)) {
			return missing(INITIALIZE, "HEAD");
		}
		MethodNode positional = method(contributor, POSITIONAL.name, POSITIONAL.desc, null);
		if (positional == null || !instance(positional, Opcodes.ACC_PUBLIC)) {
			return missing(POSITIONAL, "method");
		}
		if (!has(positional, instruction -> instruction instanceof MethodInsnNode call
			&& call.getOpcode() == Opcodes.INVOKEVIRTUAL && call.owner.equals(contributor.name)
			&& call.name.equals(UNIQUENESS.name) && call.desc.equals(UNIQUENESS.desc))) {
			return missing(POSITIONAL, "INVOKE " + UNIQUENESS.address());
		}
		MethodNode uniqueness = method(contributor, UNIQUENESS.name, UNIQUENESS.desc, null);
		if (uniqueness == null || !instance(uniqueness, Opcodes.ACC_PUBLIC)) {
			return missing(UNIQUENESS, "method");
		}
		if (!has(uniqueness, instruction -> instruction.getOpcode() == Opcodes.IRETURN)) {
			return missing(UNIQUENESS, "RETURN");
		}
		String countDesc = "(L" + REGION_TYPE + ";)I";
		String indexDesc = "(L" + REGION_TYPE + ";L" + RESOURCE_LOCATION + ";)I";
		return firstMissing(
			member(INITIALIZE, RESOURCE_LOCATION, "fromNamespaceAndPath", "(Ljava/lang/String;Ljava/lang/String;)L" + RESOURCE_LOCATION + ";", "method_60655", Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC),
			member(POSITIONAL, HOST_INTERFACE, UNIQUENESS.name, UNIQUENESS.desc, null, Opcodes.ACC_PUBLIC),
			member(INITIALIZE, REGIONS, "getCount", countDesc, null, Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC),
			member(INITIALIZE, REGIONS, "getIndex", indexDesc, null, Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC),
			field(INITIALIZE, REGION_TYPE, "OVERWORLD", "L" + REGION_TYPE + ";"),
			member(POSITIONAL, TARGET_POINT, "depth", "()J", "comp_116", Opcodes.ACC_PUBLIC),
			member(POSITIONAL, CLIMATE, "unquantizeCoord", "(J)F", "method_38666", Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC),
			member(POSITIONAL, QUART_POS, "toBlock", "(I)I", "method_33101", Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC)
		);
	}

	private Failure climateUniqueness() {
		ClassNode sampler = read(runtimeClass(SAMPLER));
		MethodNode sample = method(sampler, SAMPLE.name, SAMPLE.desc, "method_40444");
		Failure failure = returnAnchor(SAMPLE, sample, Opcodes.ARETURN);
		if (failure != null) {
			return failure;
		}
		ClassNode targetPoint = read(runtimeClass(TARGET_POINT));
		failure = returnAnchor(TARGET_INIT, method(targetPoint, TARGET_INIT.name, TARGET_INIT.desc, null), Opcodes.RETURN);
		if (failure != null) {
			return failure;
		}
		if (!sampleLocals(sampler, sample)) {
			return missing(SAMPLE, "RETURN locals IIIL" + DENSITY + "$SinglePointContext;");
		}
		ClassNode noiseChunk = read(runtimeClass(NOISE_CHUNK));
		MethodNode constructor = method(noiseChunk, CHUNK_INIT.name, CHUNK_INIT.desc, null);
		failure = returnAnchor(CHUNK_INIT, constructor, Opcodes.RETURN);
		if (failure != null) {
			return failure;
		}
		MethodNode cached = method(noiseChunk, CACHED_SAMPLER.name, CACHED_SAMPLER.desc, "method_40531");
		failure = returnAnchor(CACHED_SAMPLER, cached, Opcodes.ARETURN);
		if (failure != null) {
			return failure;
		}
		return firstMissing(
			member(CACHED_SAMPLER, NOISE_CHUNK, "wrap", "(L" + DENSITY + ";)L" + DENSITY + ";", "method_40529", 0),
			member(CACHED_SAMPLER, RANDOM_STATE, "sampler", "()L" + SAMPLER + ";", "method_42371", Opcodes.ACC_PUBLIC),
			member(SAMPLE, DENSITY, "compute", "(L" + DENSITY + "$FunctionContext;)D", "method_40464", Opcodes.ACC_PUBLIC)
		);
	}

	private boolean sampleLocals(ClassNode sampler, MethodNode sample) {
		var interpreter = new BasicInterpreter(Opcodes.ASM9) {
			@Override
			public BasicValue newValue(Type type) {
				if (type != null && (type.getSort() == Type.OBJECT || type.getSort() == Type.ARRAY)) {
					return new BasicValue(type);
				}
				return super.newValue(type);
			}
		};
		Frame<BasicValue>[] frames;
		try {
			frames = new Analyzer<>(interpreter).analyze(sampler.name, sample);
		} catch (AnalyzerException exception) {
			return false;
		}
		BasicValue context = new BasicValue(Type.getObjectType(runtimeClass(DENSITY + "$SinglePointContext")));
		int index = 0;
		for (AbstractInsnNode instruction : sample.instructions) {
			var frame = frames[index++];
			if (instruction.getOpcode() == Opcodes.ARETURN && (frame == null || frame.getLocals() < 8
				|| !BasicValue.INT_VALUE.equals(frame.getLocal(4)) || !BasicValue.INT_VALUE.equals(frame.getLocal(5))
				|| !BasicValue.INT_VALUE.equals(frame.getLocal(6)) || !context.equals(frame.getLocal(7)))) {
				return false;
			}
		}
		return true;
	}

	private Failure member(Hook hook, String owner, String name, String desc, String intermediaryName, int access) {
		MethodNode member = method(read(runtimeClass(owner)), name, desc, intermediaryName);
		if (member != null && (member.access & (access | Opcodes.ACC_STATIC)) == access) {
			return null;
		}
		return missing(hook, "method " + new Hook(owner, name, desc).address());
	}

	private Failure field(Hook hook, String owner, String name, String desc) {
		ClassNode type = read(runtimeClass(owner));
		int access = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;
		if (type != null && type.fields.stream().anyMatch(field -> field.name.equals(name)
			&& field.desc.equals(descriptors.mapDesc(desc)) && (field.access & access) == access)) {
			return null;
		}
		return missing(hook, "field " + owner + "#" + name + ":" + desc);
	}

	private MethodNode method(ClassNode owner, String name, String desc, String intermediaryName) {
		if (owner == null) {
			return null;
		}
		String runtimeName = intermediary && intermediaryName != null ? intermediaryName : name;
		String runtimeDesc = descriptors.mapMethodDesc(desc);
		return owner.methods.stream().filter(method -> method.name.equals(runtimeName)
			&& method.desc.equals(runtimeDesc)).findFirst().orElse(null);
	}

	private String runtimeClass(String name) {
		String mapped = INTERMEDIARY.get(name);
		return intermediary && mapped != null ? MC + mapped : name;
	}

	private ClassNode read(String name) {
		if (!classes.containsKey(name)) {
			try {
				classes.put(name, bytes.read(name));
			} catch (ClassNotFoundException | IOException | IllegalArgumentException e) {
				classes.put(name, null);
			}
		}
		return classes.get(name);
	}

	private static boolean targets(ClassNode mixin, String className) {
		if (mixin.invisibleAnnotations == null) {
			return false;
		}
		for (AnnotationNode annotation : mixin.invisibleAnnotations) {
			if (!annotation.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;") || annotation.values == null) {
				continue;
			}
			for (int i = 0; i < annotation.values.size(); i += 2) {
				if (annotation.values.get(i + 1) instanceof List<?> targets) {
					String key = (String) annotation.values.get(i);
					for (Object target : targets) {
						if (key.equals("value") && target instanceof Type type && type.getInternalName().equals(className)
							|| key.equals("targets") && target instanceof String name && name.replace('.', '/').equals(className)) {
							return true;
						}
					}
				}
			}
		}
		return false;
	}

	private static Failure returnAnchor(Hook hook, MethodNode method, int opcode) {
		if (method == null || !instance(method, 0)) {
			return missing(hook, "method");
		}
		return has(method, instruction -> instruction.getOpcode() == opcode)
			? null : missing(hook, opcode == Opcodes.RETURN ? "TAIL" : "RETURN");
	}

	private static boolean instance(MethodNode method, int access) {
		return (method.access & (access | Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == access;
	}

	private static boolean has(MethodNode method, Predicate<AbstractInsnNode> predicate) {
		for (AbstractInsnNode instruction : method.instructions) {
			if (predicate.test(instruction)) {
				return true;
			}
		}
		return false;
	}

	private static Failure firstMissing(Failure... failures) {
		for (Failure failure : failures) {
			if (failure != null) {
				return failure;
			}
		}
		return null;
	}

	private static Failure missing(Hook hook, String detail) {
		return new Failure(hook, detail);
	}
}
