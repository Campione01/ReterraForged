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

import org.objectweb.asm.tree.ClassNode;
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
	}
}
