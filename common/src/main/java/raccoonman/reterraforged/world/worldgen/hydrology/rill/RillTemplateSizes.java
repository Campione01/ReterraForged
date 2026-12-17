package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/** Copies template geometry from the selected resources without placing any pieces. */
public final class RillTemplateSizes {
	private RillTemplateSizes() {
	}

	public static Optional<Vec3i> read(ResourceManager packs, ResourceLocation template) {
		return readTemplate(packs, template).map(Template::size);
	}

	public static Optional<Template> readTemplate(ResourceManager packs, ResourceLocation template) {
		var resource = packs.getResource(template.withPath("structure/" + template.getPath() + ".nbt"));
		if (resource.isEmpty()) return Optional.empty();
		try (var stream = resource.get().open()) {
			return describe(NbtIo.readCompressed(stream, NbtAccounter.create(16L << 20)));
		} catch (IOException | RuntimeException unavailable) {
			return Optional.empty();
		}
	}

	public static Optional<Template> describe(StructureTemplate template) {
		return describe(template.save(new CompoundTag()));
	}

	private static Optional<Template> describe(CompoundTag data) {
		if (data.getInt("DataVersion") != SharedConstants.getCurrentVersion().getDataVersion().getVersion()) return Optional.empty();
		var size = data.getList("size", Tag.TAG_INT);
		if (size.size() != 3) return Optional.empty();
		int x = size.getInt(0), y = size.getInt(1), z = size.getInt(2);
		if (x <= 0 || y <= 0 || z <= 0) return Optional.empty();

		BitSet jigsawStates = new BitSet();
		if (data.contains("palettes", Tag.TAG_LIST)) {
			var palettes = data.getList("palettes", Tag.TAG_LIST);
			for (int i = 0; i < palettes.size(); i++) {
				var palette = palettes.getList(i);
				for (int state = 0; state < palette.size(); state++) {
					if (palette.getCompound(state).getString("Name").equals("minecraft:jigsaw")) jigsawStates.set(state);
				}
			}
		} else {
			var palette = data.getList("palette", Tag.TAG_COMPOUND);
			for (int state = 0; state < palette.size(); state++) {
				if (palette.getCompound(state).getString("Name").equals("minecraft:jigsaw")) jigsawStates.set(state);
			}
		}
		Map<ResourceLocation, List<BlockPos>> anchors = new HashMap<>();
		var blocks = data.getList("blocks", Tag.TAG_COMPOUND);
		for (int i = 0; i < blocks.size() && !jigsawStates.isEmpty(); i++) {
			var block = blocks.getCompound(i);
			int state = block.getInt("state");
			if (state < 0 || !jigsawStates.get(state)) continue;
			var name = ResourceLocation.tryParse(block.getCompound("nbt").getString("name"));
			if (name == null) continue;
			var pos = block.getList("pos", Tag.TAG_INT);
			if (pos.size() != 3) return Optional.empty();
			int px = pos.getInt(0), py = pos.getInt(1), pz = pos.getInt(2);
			if (px < 0 || px >= x || py < 0 || py >= y || pz < 0 || pz >= z) return Optional.empty();
			anchors.computeIfAbsent(name, ignored -> new ArrayList<>()).add(new BlockPos(px, py, pz));
		}
		return Optional.of(new Template(new Vec3i(x, y, z), anchors));
	}

	public record Template(Vec3i size, Map<ResourceLocation, List<BlockPos>> anchors) {
		public Template {
			size = new Vec3i(size.getX(), size.getY(), size.getZ());
			var copy = new HashMap<ResourceLocation, List<BlockPos>>();
			anchors.forEach((name, positions) -> copy.put(name, positions.stream().map(BlockPos::immutable).toList()));
			anchors = Map.copyOf(copy);
		}
	}
}
