package raccoonman.reterraforged.compat.hooks;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import raccoonman.reterraforged.platform.ModLoaderUtil;

public final class OptionalHooks {
	/** The ids of the mods through which others place their biomes. */
	public static final String TERRABLENDER = "terrablender", LITHOSTITCHED = "lithostitched", BIOLITH = "biolith";
	private static final String C2ME = "com/ishland/c2me/base/common/GlobalExecutors";

	private static final Set<String> WARNED_BOUNDS = ConcurrentHashMap.newKeySet();
	private static final Contract C2ME_SCHEDULER = new Contract("c2me_base", "c2me-scheduler", C2ME, "<clinit>", "()V");
	private static final Contract TERRABLENDER_REGIONS = new Contract(TERRABLENDER, "terrablender-regions",
		"terrablender/api/Regions", "get", "(Lterrablender/api/RegionType;)Ljava/util/List;");
	private static final Contract LITHOSTITCHED_INJECTORS = new Contract(LITHOSTITCHED, "lithostitched-injectors",
		"dev/worldgen/lithostitched/api/event/AddBiomeInjectorsEvent", "addInjectors", "(Lnet/minecraft/core/RegistryAccess;Ljava/util/function/BiConsumer;)V");
	private static final Contract LITHOSTITCHED_BIOME_SOURCE = new Contract(LITHOSTITCHED, "lithostitched-biome-source",
		"dev/worldgen/lithostitched/impl/worldgen/biomeinjector/internal/InjectorBiomeSource", "getNoiseBiome",
		"(IIILnet/minecraft/world/level/biome/Climate$Sampler;)Lnet/minecraft/core/Holder;");
	private static final Contract BIOLITH_PLACEMENTS = new Contract(BIOLITH, "biolith-placements",
		"com/terraformersmc/biolith/impl/biome/BiomeCoordinator", "<clinit>", "()V");
	private static final Contract BOAT_CURRENTS = new Contract("minecraft", "mixin-MixinBoatCurrent-reterraforged$driftWithTheRiver",
		"net/minecraft/world/entity/vehicle/Boat", "tick", "()V");
	private static final Contract JIGSAW_COVER = new Contract("minecraft", "mixin-MixinJigsawStructure-reterraforged$fitStructure",
		"net/minecraft/world/level/levelgen/structure/structures/JigsawStructure", "findGenerationPoint",
		"(Lnet/minecraft/world/level/levelgen/structure/Structure$GenerationContext;)Ljava/util/Optional;");
	private static final Consumer<String> WARN = LogUtils.getLogger()::warn;

	private OptionalHooks() {
	}

	public static boolean byePregenBounds(Class<?> owner) {
		String name = owner.getName().replace('.', '/');
		if (!name.equals(ByePregenBiomeBounds.WRAPPER) && !name.equals(ByePregenBiomeBounds.PROFILED_WRAPPER)) {
			return false;
		}
		String failure = ByePregenBiomeBounds.failure(name, owner::getResourceAsStream);
		if (failure != null && WARNED_BOUNDS.add(name)) {
			WARN.accept("[reterraforged] hook unavailable: byepregen-bounds -> " + failure);
		}
		return failure == null;
	}

	public static boolean c2meScheduler() {
		return ModLoaderUtil.isLoaded("c2me_base") && C2ME_SCHEDULER.available(ClassFiles::read, WARN);
	}

	/** Whether the biome tables that mods register with TerraBlender can be read. */
	public static boolean terraBlenderRegions() {
		return ModLoaderUtil.isLoaded(TERRABLENDER) && TERRABLENDER_REGIONS.available(ClassFiles::read, WARN);
	}

	/** Whether the biome placements that mods and datapacks give to Lithostitched can be read. */
	public static boolean lithostitchedInjectors() {
		return ModLoaderUtil.isLoaded(LITHOSTITCHED) && LITHOSTITCHED_INJECTORS.available(ClassFiles::read, WARN);
	}

	/** Whether RTF can answer in the biome source that Lithostitched puts around that of a generator. Loads no class of either. */
	public static boolean lithostitchedBiomeSource() {
		return ModLoaderUtil.isLoaded(LITHOSTITCHED) && LITHOSTITCHED_BIOME_SOURCE.available(ClassFiles::read, WARN);
	}

	/** Whether the biome placements that mods and datapacks ask of Biolith can be read. */
	public static boolean biolithPlacements() {
		return ModLoaderUtil.isLoaded(BIOLITH) && BIOLITH_PLACEMENTS.available(ClassFiles::read, WARN);
	}

	/** Whether the current of a river reaches the boats of this game. Without it they move as in the game itself. */
	public static boolean boatCurrents() {
		return BOAT_CURRENTS.available(ClassFiles::read, WARN);
	}

	/** A transformed method can miss the call even when the original class file still has it. */
	public static void missingJigsawCover() {
		if (!JIGSAW_COVER.warned.get() && JIGSAW_COVER.available(ClassFiles::read, WARN)) {
			JIGSAW_COVER.warn(new Failure(JIGSAW_COVER.first, "cover check did not run, using the water footprint"), WARN);
		}
	}

	/** The beard reports a failed reader together with the change to terrain adaptation, once for all sources. */
	public static void requireBeard(String host, String owner, String method, String desc) throws ReflectiveOperationException {
		var contract = new Contract(host, "beard-reach", owner.replace('.', '/'), method, desc);
		Failure failure = contract.failure(ClassFiles::read);
		if (failure != null) {
			throw new ReflectiveOperationException(host + " " + failure.site.address() + " (" + failure.detail + ")");
		}
	}

	@FunctionalInterface
	interface ClassSource {
		ClassNode read(String name) throws IOException, ClassNotFoundException;
	}

	static final class Contract {
		private final String host;
		private final String branch;
		private final Site first;
		private final AtomicBoolean warned = new AtomicBoolean();

		Contract(String host, String branch, String owner, String method, String desc) {
			this.host = host;
			this.branch = branch;
			this.first = new Site(owner, method, desc);
		}

		boolean available(ClassSource bytes, Consumer<String> logger) {
			Failure failure = this.failure(bytes);
			if (failure != null) this.warn(failure, logger);
			return failure == null;
		}

		private Failure failure(ClassSource bytes) {
			try {
				var classes = new HashMap<String, Optional<ClassNode>>();
				ClassSource read = name -> {
					if (!classes.containsKey(name)) {
						try {
							classes.put(name, Optional.ofNullable(bytes.read(name)).filter(node -> name.equals(node.name)));
						} catch (ClassNotFoundException | IOException | IllegalArgumentException exception) {
							classes.put(name, Optional.empty());
						}
					}
					return classes.get(name).orElse(null);
				};
				return verify(read);
			} catch (ClassNotFoundException | IOException | RuntimeException exception) {
				return new Failure(this.first, "unreadable hook contract");
			}
		}

		private void warn(Failure failure, Consumer<String> logger) {
			if (this.warned.compareAndSet(false, true)) {
				logger.accept("[reterraforged] hook unavailable: " + this.branch + " -> " + failure.site.address()
					+ " (" + failure.detail + ")");
			}
		}

		private Failure verify(ClassSource read) throws IOException, ClassNotFoundException {
			JsonArray hooks = Manifest.ROOT == null ? null : Manifest.ROOT.getAsJsonArray("hosts").asList().stream()
				.map(element -> element.getAsJsonObject()).filter(item -> this.host.equals(string(item, "modId")))
				.map(item -> item.getAsJsonArray("hooks")).findFirst().orElse(null);
			if (hooks == null) {
				return new Failure(this.first, "missing hook contract");
			}
			boolean found = false;
			for (var entry : hooks) {
				var hook = entry.getAsJsonObject();
				if (!this.branch.equals(string(hook, "branch"))) {
					continue;
				}
				found = true;
				var failure = checkHook(hook, read, this.first);
				if (failure != null) {
					return failure;
				}
			}
			if (!found) {
				return new Failure(this.first, "missing hook contract");
			}
			return null;
		}
	}

	private static final class Manifest {
		private static final JsonObject ROOT = read();

		private static JsonObject read() {
			try (var input = OptionalHooks.class.getResourceAsStream("/META-INF/hooks/reterraforged.json")) {
				return input == null ? null : JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
			} catch (IOException | RuntimeException exception) {
				return null;
			}
		}
	}

	private record Site(String owner, String method, String desc) {
		String address() {
			return owner + "#" + method + desc;
		}
	}

	private record Failure(Site site, String detail) {
	}

	private static Failure checkHook(JsonObject hook, ClassSource read, Site fallback) throws IOException, ClassNotFoundException {
		String owner = string(hook, "class");
		Site site = hook.has("method") ? new Site(owner, string(hook, "method"), string(hook, "desc")) : fallback;
		ClassNode target = read.read(owner);
		if (target == null) {
			return new Failure(site, "missing class " + owner);
		}
		if (hook.has("method")) {
			MethodNode method = method(target, site.method, site.desc);
			if (method == null) {
				return new Failure(site, "missing method");
			}
			for (var item : hook.getAsJsonArray("anchors")) {
				var anchor = item.getAsJsonObject();
				String type = string(anchor, "type");
				String name = string(anchor, "name");
				String desc = string(anchor, "desc");
				String anchorOwner = string(anchor, "owner");
				if (!hasAnchor(method, type, anchorOwner, name, desc)) {
					return new Failure(site, type + " " + anchorOwner + "#" + name + desc);
				}
			}
		}
		for (var item : hook.getAsJsonArray("members")) {
			var member = item.getAsJsonObject();
			String memberOwner = string(member, "owner");
			String kind = string(member, "kind");
			String name = string(member, "name");
			String desc = string(member, "desc");
			ClassNode declaring = read.read(memberOwner);
			if (!hasMember(declaring, kind, name, desc, member.getAsJsonArray("access"))) {
				return new Failure(site, "missing " + kind + " " + memberOwner + "#" + name + desc);
			}
		}
		return null;
	}

	private static boolean hasMember(ClassNode owner, String kind, String name, String desc, JsonArray access) {
		if (owner == null) {
			return false;
		}
		if (kind.equals("field")) {
			return owner.fields.stream().anyMatch(field -> field.name.equals(name) && field.desc.equals(desc) && access(field.access, access));
		}
		MethodNode method = method(owner, name, desc);
		return method != null && access(method.access, access);
	}

	private static boolean access(int flags, JsonArray access) {
		for (var item : access) {
			String name = item.getAsString();
			int flag = switch (name.startsWith("!") ? name.substring(1) : name) {
				case "private" -> Opcodes.ACC_PRIVATE;
				case "public" -> Opcodes.ACC_PUBLIC;
				case "static" -> Opcodes.ACC_STATIC;
				case "final" -> Opcodes.ACC_FINAL;
				default -> throw new IllegalArgumentException(name);
			};
			if (((flags & flag) != 0) == name.startsWith("!")) {
				return false;
			}
		}
		return true;
	}

	private static boolean hasAnchor(MethodNode method, String type, String owner, String name, String desc) {
		for (var instruction : method.instructions) {
			if (type.equals("INVOKE") && instruction instanceof MethodInsnNode call
				&& call.owner.equals(owner) && call.name.equals(name) && call.desc.equals(desc)) {
				return true;
			}
			if (type.equals("FIELD") && instruction instanceof FieldInsnNode field
				&& field.owner.equals(owner) && field.name.equals(name) && field.desc.equals(desc)) {
				return true;
			}
		}
		return false;
	}

	private static MethodNode method(ClassNode owner, String name, String desc) {
		return owner.methods.stream().filter(candidate -> candidate.name.equals(name) && candidate.desc.equals(desc)).findFirst().orElse(null);
	}

	private static String string(JsonObject value, String key) {
		return value.get(key).getAsString();
	}
}
