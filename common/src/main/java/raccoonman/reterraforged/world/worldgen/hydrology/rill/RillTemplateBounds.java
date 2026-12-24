package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import org.jetbrains.annotations.Nullable;

import com.google.gson.JsonElement;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.LegacySinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/** Detached start-pool geometry for the normal Jigsaw placement algorithm. */
final class RillTemplateBounds {
	private static final int CHUNK_SIZE = 16;
	private static final int REFERENCE_REACH = 8 * CHUNK_SIZE;
	private static final int LAST_REFERENCE = REFERENCE_REACH + CHUNK_SIZE - 1;
	static final Bounds NATIVE_WRITES = new Bounds(-REFERENCE_REACH - CHUNK_SIZE, -REFERENCE_REACH - CHUNK_SIZE,
		LAST_REFERENCE + CHUNK_SIZE, LAST_REFERENCE + CHUNK_SIZE);

	private final HolderLookup.Provider registries;
	private final RegistryOps<JsonElement> ops;
	private final Function<ResourceLocation, Optional<RillTemplateSizes.Template>> lookup;
	private final Map<ResourceLocation, Optional<RillTemplateSizes.Template>> templates = new HashMap<>();

	RillTemplateBounds(HolderLookup.Provider registries, RegistryOps<JsonElement> ops,
		Function<ResourceLocation, Optional<RillTemplateSizes.Template>> lookup) {
		this.registries = registries;
		this.ops = ops;
		this.lookup = lookup;
	}

	@Nullable Layout layout(JigsawStructure structure) {
		try {
			return this.readLayout(structure);
		} catch (RuntimeException unavailable) {
			return null;
		}
	}

	private @Nullable Layout readLayout(JigsawStructure structure) {
		var encoded = JigsawStructure.CODEC.codec().encodeStart(this.ops, structure).result().orElse(null);
		if (encoded == null || !encoded.isJsonObject()) return null;
		var settings = encoded.getAsJsonObject();
		var key = readId(settings.get("start_pool"));
		var radiusValue = settings.get("max_distance_from_center");
		if (key == null || radiusValue == null || !keepsStartPool(settings.get("pool_aliases"), key)) return null;
		int radius = radiusValue.getAsInt();
		if (radius < 1 || radius > 128) return null;

		var poolRegistry = this.registries.lookup(Registries.TEMPLATE_POOL);
		if (poolRegistry.isEmpty()) return null;
		var holder = poolRegistry.orElseThrow().get(ResourceKey.create(Registries.TEMPLATE_POOL, key));
		if (holder.isEmpty() || holder.get().value().getClass() != StructureTemplatePool.class) return null;
		var pool = holder.get().value();
		for (var element : pool.getShuffledTemplates(RandomSource.create(0))) {
			if (element != EmptyPoolElement.INSTANCE && element.getClass() != SinglePoolElement.class
				&& element.getClass() != LegacySinglePoolElement.class) return null;
		}

		var data = StructureTemplatePool.DIRECT_CODEC.encodeStart(this.ops, pool).result().orElse(null);
		if (data == null || !data.isJsonObject()) return null;
		var entries = data.getAsJsonObject().getAsJsonArray("elements");
		if (entries == null || entries.isEmpty()) return null;
		ResourceLocation named = readId(settings.get("start_jigsaw_name"));
		if (settings.has("start_jigsaw_name") && named == null) return null;
		int halo = structure.terrainAdaptation() == TerrainAdjustment.NONE ? 0 : Beardifier.BEARD_KERNEL_RADIUS;
		List<Start> starts = new ArrayList<>();
		Bounds union = null;
		int weight = 0;
		for (var value : entries) {
			var pair = value.getAsJsonObject();
			var element = pair.getAsJsonObject("element");
			int count = pair.get("weight").getAsInt();
			if (count <= 0 || weight > Integer.MAX_VALUE - count) return null;
			weight += count;
			var type = readId(element.get("element_type"));
			if (ResourceLocation.withDefaultNamespace("empty_pool_element").equals(type)) {
				starts.add(new Start(weight, List.of()));
				continue;
			}
			var id = readId(element.get("location"));
			if (id == null) return null;
			var template = this.templates.computeIfAbsent(id, this.lookup).orElse(null);
			if (template == null || !validSize(template.size())) return null;
			var anchors = named == null ? List.of(BlockPos.ZERO) : template.anchors().get(named);
			if (anchors == null || anchors.isEmpty() || anchors.size() > 32) return null;

			List<List<Bounds>> rotations = new ArrayList<>();
			for (Rotation rotation : Rotation.values()) {
				List<Bounds> boxes = new ArrayList<>();
				for (BlockPos anchor : anchors) {
					Bounds box = rotated(template.size(), anchor, rotation);
					boxes.add(box);
					// The midpoint is rounded toward zero at the world coordinate, so an odd sum can round either way.
					int x = box.minX + box.maxX;
					int z = box.minZ + box.maxZ;
					var pieces = box.union(new Bounds(Math.floorDiv(x, 2) - radius, Math.floorDiv(z, 2) - radius,
						Math.floorDiv(x + 1, 2) + radius, Math.floorDiv(z + 1, 2) + radius));
					var reserve = pieces.reserved(halo);
					if (reserve != null) union = union == null ? reserve : union.union(reserve);
				}
				rotations.add(List.copyOf(boxes));
			}
			starts.add(new Start(weight, List.copyOf(rotations)));
		}
		return union == null ? null : new Layout(union, List.copyOf(starts), weight, radius, halo, startHeight(settings.get("start_height")));
	}

	private static boolean validSize(Vec3i size) {
		return size.getX() > 0 && size.getX() <= 512 && size.getY() > 0 && size.getZ() > 0 && size.getZ() <= 512;
	}

	private static boolean keepsStartPool(@Nullable JsonElement aliases, ResourceLocation start) {
		if (aliases == null) return true;
		for (var binding : aliases.getAsJsonArray()) {
			var rule = binding.getAsJsonObject();
			var type = readId(rule.get("type"));
			if (ResourceLocation.withDefaultNamespace("random_group").equals(type)) {
				for (var group : rule.getAsJsonArray("groups")) {
					if (!keepsStartPool(group.getAsJsonObject().get("data"), start)) return false;
				}
			} else if (ResourceLocation.withDefaultNamespace("direct").equals(type) || ResourceLocation.withDefaultNamespace("random").equals(type)) {
				var alias = readId(rule.get("alias"));
				if (alias == null || start.equals(alias)) return false;
			} else {
				return false;
			}
		}
		return true;
	}

	private static @Nullable HeightDraw startHeight(@Nullable JsonElement value) {
		var absolute = absolute(value);
		if (absolute != null) return new HeightDraw(absolute, absolute, false);
		if (value == null || !value.isJsonObject()) return null;
		var object = value.getAsJsonObject();
		if (!ResourceLocation.withDefaultNamespace("uniform").equals(readId(object.get("type")))) return null;
		var min = absolute(object.get("min_inclusive"));
		var max = absolute(object.get("max_inclusive"));
		return min == null || max == null || min > max || (long) max - min > 8192 ? null : new HeightDraw(min, max, true);
	}

	private static @Nullable Integer absolute(@Nullable JsonElement value) {
		if (value == null || !value.isJsonObject()) return null;
		var absolute = value.getAsJsonObject().get("absolute");
		return absolute == null ? null : absolute.getAsInt();
	}

	private static Bounds rotated(Vec3i size, BlockPos anchor, Rotation rotation) {
		var shift = StructureTemplate.transform(anchor, Mirror.NONE, rotation, BlockPos.ZERO);
		var far = StructureTemplate.transform(new BlockPos(size.getX() - 1, 0, size.getZ() - 1), Mirror.NONE, rotation, BlockPos.ZERO);
		return new Bounds(Math.min(0, far.getX()) - shift.getX(), Math.min(0, far.getZ()) - shift.getZ(),
			Math.max(0, far.getX()) - shift.getX(), Math.max(0, far.getZ()) - shift.getZ());
	}

	private static @Nullable ResourceLocation readId(@Nullable JsonElement value) {
		return value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
			? null : ResourceLocation.tryParse(value.getAsString());
	}

	private record Start(int cumulativeWeight, List<List<Bounds>> rotations) {}

	private record HeightDraw(int min, int max, boolean uniform) {}

	record Layout(Bounds envelope, List<Start> starts, int weight, int radius, int halo, @Nullable HeightDraw height) {
		List<Site> sites(long seed, int startX, int startZ) {
			if (this.height == null) return this.possibleSites(startX, startZ);
			var random = new WorldgenRandom(new LegacyRandomSource(0));
			random.setLargeFeatureSeed(seed, startX, startZ);
			if (this.height.uniform) Mth.randomBetweenInclusive(random, this.height.min, this.height.max);
			int rotation = Rotation.getRandom(random).ordinal();
			int roll = random.nextInt(this.weight);
			for (var start : this.starts) {
				if (roll < start.cumulativeWeight) {
					return start.rotations.isEmpty() ? List.of() : this.sites(start.rotations.get(rotation), startX, startZ);
				}
			}
			throw new IllegalStateException("No start element for pool weight " + roll);
		}

		private List<Site> possibleSites(int startX, int startZ) {
			List<Site> result = new ArrayList<>();
			for (var start : this.starts) {
				for (var rotated : start.rotations) {
					result.addAll(this.sites(rotated, startX, startZ));
				}
			}
			return result;
		}

		private List<Site> sites(List<Bounds> boxes, int startX, int startZ) {
			List<Site> result = new ArrayList<>(boxes.size());
			long x = (long) startX * CHUNK_SIZE;
			long z = (long) startZ * CHUNK_SIZE;
			for (var box : boxes) {
				int offsetX = (int) ((2 * x + box.minX + box.maxX) / 2 - x);
				int offsetZ = (int) ((2 * z + box.minZ + box.maxZ) / 2 - z);
				var pieces = box.union(new Bounds(offsetX - this.radius, offsetZ - this.radius, offsetX + this.radius, offsetZ + this.radius));
				var reserve = pieces.reserved(this.halo);
				if (reserve != null) result.add(new Site(reserve, x + offsetX, z + offsetZ));
			}
			return result;
		}
	}

	record Site(Bounds bounds, long blockX, long blockZ) {}

	record Bounds(int minX, int minZ, int maxX, int maxZ) {
		Bounds union(Bounds other) {
			return new Bounds(Math.min(this.minX, other.minX), Math.min(this.minZ, other.minZ),
				Math.max(this.maxX, other.maxX), Math.max(this.maxZ, other.maxZ));
		}

		boolean contains(long x, long z) {
			return x >= this.minX && x <= this.maxX && z >= this.minZ && z <= this.maxZ;
		}

		private @Nullable Bounds reserved(int halo) {
			// Features, unlike beard terrain, can write one chunk outside a recipient chunk.
			var terrain = this.padded(halo).referenced();
			var referencedPieces = this.referenced();
			var writes = referencedPieces == null ? null : referencedPieces.wholeChunks().padded(CHUNK_SIZE);
			return terrain == null ? writes : writes == null ? terrain : terrain.union(writes);
		}

		private @Nullable Bounds referenced() {
			int x0 = Math.max(-REFERENCE_REACH, this.minX);
			int z0 = Math.max(-REFERENCE_REACH, this.minZ);
			int x1 = Math.min(LAST_REFERENCE, this.maxX);
			int z1 = Math.min(LAST_REFERENCE, this.maxZ);
			return x0 > x1 || z0 > z1 ? null : new Bounds(x0, z0, x1, z1);
		}

		private Bounds wholeChunks() {
			return new Bounds(Math.floorDiv(this.minX, CHUNK_SIZE) * CHUNK_SIZE, Math.floorDiv(this.minZ, CHUNK_SIZE) * CHUNK_SIZE,
				Math.floorDiv(this.maxX, CHUNK_SIZE) * CHUNK_SIZE + CHUNK_SIZE - 1,
				Math.floorDiv(this.maxZ, CHUNK_SIZE) * CHUNK_SIZE + CHUNK_SIZE - 1);
		}

		private Bounds padded(int padding) {
			return new Bounds(this.minX - padding, this.minZ - padding, this.maxX + padding, this.maxZ + padding);
		}
	}
}
