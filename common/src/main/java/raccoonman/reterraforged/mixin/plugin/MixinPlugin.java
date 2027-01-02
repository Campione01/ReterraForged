package raccoonman.reterraforged.mixin.plugin;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.google.gson.JsonParseException;
import com.mojang.logging.LogUtils;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

import raccoonman.reterraforged.compat.hooks.ClassFiles;
import raccoonman.reterraforged.compat.hooks.OptionalHooks;
import raccoonman.reterraforged.compat.hooks.TerraBlenderHooks;
import raccoonman.reterraforged.compat.hooks.TerraBlenderHooks.Branch;
import raccoonman.reterraforged.compat.roadweaver.RoadWeaverHooks;
import raccoonman.reterraforged.world.worldgen.terrablender.TBCompat;

public class MixinPlugin implements IMixinConfigPlugin {
	private static final String MIXIN_PACKAGE = "raccoonman.reterraforged.mixin.";
	private static final String TB_PACKAGE = MIXIN_PACKAGE + "terrablender.";
	private final BooleanSupplier hasTerraBlender;
	private final Supplier<TerraBlenderHooks> probe;
	private final Consumer<String> warn;
	private Map<Branch, Boolean> terraBlenderBranches;

	public MixinPlugin() {
		this(TBCompat::isEnabled, () -> new TerraBlenderHooks(ClassFiles::read, MixinPlugin::hasHostMixin), LogUtils.getLogger()::warn);
	}

	MixinPlugin(BooleanSupplier hasTerraBlender, Supplier<TerraBlenderHooks> probe, Consumer<String> warn) {
		this.hasTerraBlender = hasTerraBlender;
		this.probe = probe;
		this.warn = warn;
	}

	private static boolean hasHostMixin(String mixin) {
		try (var stream = MixinService.getService().getResourceAsStream("terrablender.mixins.json")) {
			return stream != null && TerraBlenderHooks.configured(new InputStreamReader(stream, StandardCharsets.UTF_8), mixin);
		} catch (IOException | JsonParseException | IllegalStateException | NullPointerException e) {
			return false;
		}
	}

	@Override
	public void onLoad(String mixinPackage) {
	}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		if (mixinClassName.startsWith(MIXIN_PACKAGE + "roadweaver.")) {
			return RoadWeaverHooks.available();
		}
		if (mixinClassName.startsWith(MIXIN_PACKAGE + "lithostitched.")) {
			return OptionalHooks.lithostitchedBiomeSource();
		}
		if (!TBCompat.isTBMixin(mixinClassName)) {
			return true;
		}
		for (var branch : Branch.values()) {
			if (branch.includes(mixinClassName.substring(TB_PACKAGE.length()))) {
				return availableBranches().getOrDefault(branch, false);
			}
		}
		return false;
	}

	private synchronized Map<Branch, Boolean> availableBranches() {
		if (this.terraBlenderBranches != null) {
			return this.terraBlenderBranches;
		}
		var decisions = new EnumMap<Branch, Boolean>(Branch.class);
		if (this.hasTerraBlender.getAsBoolean()) {
			var hooks = this.probe.get();
			for (var branch : Branch.values()) {
				String warning = hooks.unavailable(branch);
				decisions.put(branch, warning == null);
				if (warning != null) {
					this.warn.accept(warning);
				}
			}
		}
		this.terraBlenderBranches = decisions;
		return decisions;
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
	}

	@Override
	public List<String> getMixins() {
		return TBCompat.TERRABLENDER_COMPAT_MIXINS.stream()
			.filter(mixin -> this.shouldApplyMixin(null, mixin))
			.map(mixin -> mixin.substring(MIXIN_PACKAGE.length()))
			.toList();
	}

	@Override
	public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}

	@Override
	public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
		if (!mixinClassName.equals(MIXIN_PACKAGE + "MixinVillagePlacer")) return;
		// MixinExtras 0.5 finishes @Local injections after postApply. Count the targets of
		// MixinVillagePlacer, including the slice that starts at the second List.iterator().
		int choices = 0, order = 0, fit = 0;
		int choiceCalls = 0, orderCalls = 0, fitCalls = 0;
		for (var method : targetClass.methods) {
			if (!method.name.equals("tryPlacingChildren")) continue;
			int iterators = 0;
			for (var instruction : method.instructions) {
				if (instruction instanceof FieldInsnNode field && iterators >= 2 && field.getOpcode() == Opcodes.GETFIELD
						&& targetClass.name.equals(field.owner) && field.name.equals("random") && field.desc.equals("Lnet/minecraft/util/RandomSource;")) {
					order++;
				}
				if (!(instruction instanceof MethodInsnNode call)) continue;
				if (call.getOpcode() == Opcodes.INVOKEINTERFACE && call.owner.equals("java/util/List")
						&& call.name.equals("iterator") && call.desc.equals("()Ljava/util/Iterator;")) {
					if (++iterators == 2) choices++;
				} else if (call.getOpcode() == Opcodes.INVOKESTATIC && call.owner.equals("net/minecraft/world/phys/shapes/Shapes")
						&& call.name.equals("joinIsNotEmpty") && call.desc.equals("(Lnet/minecraft/world/phys/shapes/VoxelShape;"
							+ "Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/BooleanOp;)Z")) {
					fit++;
				} else if (targetClass.name.equals(call.owner)) {
					if (call.name.contains("reterraforged$houseChoices")) choiceCalls++;
					if (call.name.contains("reterraforged$trialOrder")) orderCalls++;
					if (call.name.contains("reterraforged$fitHouse")) fitCalls++;
				}
			}
		}
		// Earlier versions have already woven the calls. If any are present, require all four.
		if (completeVillageHooks(choices, order, fit) && (choiceCalls != 0 || orderCalls != 0 || fitCalls != 0)) {
			choices = choiceCalls;
			order = orderCalls;
			fit = fitCalls;
		}
		boolean enabled = completeVillageHooks(choices, order, fit);
		for (var field : targetClass.fields) {
			if (field.name.equals("reterraforged$villageHooks") && field.desc.equals("Z") && (field.access & Opcodes.ACC_STATIC) != 0) {
				field.access |= Opcodes.ACC_FINAL;
				field.value = enabled ? 1 : 0;
				if (enabled) return;
				break;
			}
		}
		this.warn.accept("Incomplete village slope hooks in " + targetClassName + " (houseChoices " + choices
			+ "/1, trialOrder " + order + "/2, fitHouse " + fit + "/1), village slope fitting disabled");
	}

	private static boolean completeVillageHooks(int choices, int order, int fit) {
		return choices == 1 && order == 2 && fit == 1;
	}
}
