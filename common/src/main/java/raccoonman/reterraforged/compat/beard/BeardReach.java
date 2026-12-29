package raccoonman.reterraforged.compat.beard;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.compat.hooks.TransformedClass;
import raccoonman.reterraforged.world.worldgen.densityfunction.MutableFunctionContext;
import raccoonman.reterraforged.world.worldgen.densityfunction.StructureBeard;

/** Readers for the changes actually woven into Beardifier. The first three leave their pieces in the game's own iterators. */
public final class BeardReach {
	enum Source {
		LITHOSTITCHED("lithostitched", "dev.worldgen.lithostitched.mixin.common.BeardifierMixin", List.of("overrideTerrainAdaptation")),
		GOLEM_DUNGEONS("golemdungeons", "dev.xkmc.golemdungeons.mixin.BeardifierMixin", List.of("golemdungeons$add")),
		IRONS_SPELLBOOKS("irons_spellbooks", "io.redspace.ironsspellbooks.mixin.BeardifierMixin", List.of("irons_spellbooks$injectCustomTerrainAdaptation")),
		MOOGS_STRUCTURES("moogs_structures", "com.finndog.moogs_structures.mixins.terrainadaptation.BeardifierMixin",
			List.of("moogs_structures_supportEnhancedTerrainAdaptations", "moogs_structures_calculateDensity"),
			"moogs_structures_getEnhancedPieceIterator", "moogs_structures_setEnhancedPieceIterator",
			"moogs_structures_getEnhancedJunctionIterator", "moogs_structures_setEnhancedJunctionIterator",
			"moogs_structures_getRoofFloorY", "moogs_structures_setRoofFloorY"),
		YUNGSAPI("yungsapi", "com.yungnickyoung.minecraft.yungsapi.mixin.BeardifierMixin",
			List.of("yungsapi_supportCustomTerrainAdaptations", "yungsapi_calculateDensity"),
			"yungsapi_getEnhancedPieceIterator", "yungsapi_setEnhancedPieces",
			"yungsapi_getEnhancedJunctionIterator", "yungsapi_setEnhancedJunctions",
			"yungsapi_getNoiseChunk", "yungsapi_setNoiseChunk"),
		ROADWEAVER("roadweaver", "net.shiroha233.roadweaver.mixin.neoforge.BeardifierMixin",
			List.of("roadweaver$injectRoadData", "roadweaver$addRoadDensity"),
			"roadweaver$resolveServerLevel", "roadweaver$getRoadChunkPlan", "roadweaver$setRoadChunkPlan"),
		/** Changes the code itself before any mixin, so no method of Beardifier bears its mark. */
		TWILIGHT_FOREST("twilightforest", "", List.of());

		// MethodMapper combines a letter-encoded class index (padded with z) and a hexadecimal method index.
		private static final Pattern FRONT = Pattern.compile("(?:handler|wrapMethod|wrapOperation|modifyReturnValue|sugarWrapper)\\$(?:zz[a-p]|z[a-p]{2}|[a-p]{3,})[0-9a-f]{3,}\\$");
		private static final Pattern BRIDGE = Pattern.compile("\\$mixinextras\\$bridge\\$[0-9]+\\z");
		private final String modId, cleanId, mixin;
		private final List<String> handlers, helpers;

		Source(String modId, String mixin, List<String> handlers, String... helpers) {
			this.modId = modId;
			String letters = modId.replace("_", "");
			this.cleanId = letters.substring(0, Math.min(12, letters.length()));
			this.mixin = mixin;
			this.handlers = handlers;
			this.helpers = List.of(helpers);
		}

		boolean matches(String method) {
			var front = FRONT.matcher(method);
			if (!front.lookingAt()) return this.helpers.contains(method) || this.handlers.contains(method);
			String name = BRIDGE.matcher(method.substring(front.end())).replaceFirst("");
			return this.handlers.contains(name) || this.decorated(name, this.modId) || this.decorated(name, this.cleanId);
		}

		private boolean decorated(String name, String id) {
			if (!name.startsWith(id + "$")) return false;
			String rest = name.substring(id.length() + 1);
			for (String handler : this.handlers) {
				int start = handler.startsWith(id + "_") || handler.startsWith(id + "$") ? id.length() + 1 : 0;
				if (rest.equals(handler.substring(start))) return true;
			}
			return false;
		}

		private static boolean recognize(String mixin, String method, EnumSet<Source> found) {
			if (mixin.startsWith("com.ishland.c2me.opts.worldgen.vanilla.mixin.structure_weight_sampler.")
					|| mixin.startsWith("com.ishland.c2me.base.mixin.access.")) return true;
			for (Source source : values()) {
				if (source.mixin.equals(mixin) && source.matches(method)) {
					found.add(source);
					return true;
				}
			}
			return false;
		}
	}

	interface Reader {
		int endOf(Object beard, int minY, int topY) throws Throwable;
	}

	private static final AtomicReference<BeardReach> ACTIVE = new AtomicReference<>(detect());

	private final Reader[] readers;
	private final String mods;

	private BeardReach(EnumSet<Source> sources) throws ReflectiveOperationException {
		this.mods = sources.isEmpty() ? "" : sources.toString();
		List<Reader> readers = new ArrayList<>();
		if (sources.contains(Source.MOOGS_STRUCTURES)) {
			readers.add(new EnhancedBeard("com.finndog.moogs_structures.world.structures.terrainadaptation", "moogs_structures", true));
		}
		if (sources.contains(Source.YUNGSAPI)) {
			readers.add(new EnhancedBeard("com.yungnickyoung.minecraft.yungsapi.world.structure.terrainadaptation", "yungsapi", false));
		}
		if (sources.contains(Source.ROADWEAVER)) readers.add(new RoadBeard());
		if (sources.contains(Source.TWILIGHT_FOREST)) readers.add(new ForestBeard());
		this.readers = readers.toArray(Reader[]::new);
	}

	static MethodHandle method(String owner, String name, Class<?>... parameters) throws ReflectiveOperationException {
		Class<?> type = Class.forName(owner, false, BeardReach.class.getClassLoader());
		return MethodHandles.publicLookup().unreflect(type.getMethod(name, parameters));
	}

	private static BeardReach detect() {
		var found = EnumSet.noneOf(Source.class);
		String other = TransformedClass.change(Beardifier.class, Beardifier.class, (mixin, method) -> Source.recognize(mixin, method, found), method -> {
			boolean known = ForestBeard.takeOut(method);
			if (known) found.add(Source.TWILIGHT_FOREST);
			return known;
		});
		if (other == null) {
			try {
				return new BeardReach(found);
			} catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
				other = found + " " + failure;
			}
		}
		report(other);
		return null;
	}

	private static void report(String reason) {
		RTFCommon.LOGGER.warn("The air above structures is asked block by block, because the game's terrain adaptation has been changed: {}", reason);
	}

	private void disable(String reason) {
		if (ACTIVE.compareAndSet(this, null)) report(this.mods + " " + reason);
	}

	public static int endOf(StructureBeard beard, int minY, int topY) {
		BeardReach active = ACTIVE.get();
		if (active == null) return topY;
		int end = beard.reterraforged$endY();
		try {
			for (Reader reader : active.readers) end = Math.max(end, reader.endOf(beard, minY, topY));
		} catch (Throwable failure) {
			if (failure instanceof Error error && !(failure instanceof LinkageError)) throw error;
			active.disable(failure.toString());
			return topY;
		}
		if (end == Integer.MIN_VALUE) return end;
		return end < minY ? topY : Math.min(topY, end);
	}

	/** Ask the first excluded layer before trusting a mod's geometry, even when the ground itself reaches higher. */
	public static int checkedEnd(DensityFunction beard, MutableFunctionContext at, int minX, int minZ, int end, int topY) {
		BeardReach active = ACTIVE.get();
		if (active == null) return topY;
		if (active.mods.isEmpty() || end == Integer.MIN_VALUE) return end;
		for (int z = 0; z < 16; z++) {
			for (int x = 0; x < 16; x++) {
				if (!(beard.compute(at.at(minX + x, end, minZ + z)) <= 0.0)) {
					active.disable("unexpected density at the first excluded height " + end);
					return topY;
				}
			}
		}
		return end;
	}
}
