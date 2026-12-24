package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.util.UUID;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.entity.animal.Dolphin;

public final class DolphinTreasureSearch {
	public static final String SAVE_KEY = "reterraforged:treasure_search";

	public interface Host {
		DolphinTreasureSearch reterraforged$treasureSearch();
		void reterraforged$treasureSearch(DolphinTreasureSearch search);
	}

	private final UUID dolphin;
	private final ResourceLocation dimension;
	private final BlockPos origin;
	private StructureLocateService service;
	private StructureLocateService.Request request;
	private boolean consumed;
	private BlockPos target;

	DolphinTreasureSearch(UUID dolphin, ResourceLocation dimension, BlockPos origin) {
		this.dolphin = dolphin;
		this.dimension = dimension;
		this.origin = origin.immutable();
	}

	public static DolphinTreasureSearch forFeeding(Dolphin dolphin, ServerLevel level) {
		Host host = (Host) dolphin;
		DolphinTreasureSearch search = host.reterraforged$treasureSearch();
		if (search == null || !search.belongsTo(dolphin, level)) {
			reset(dolphin);
			search = new DolphinTreasureSearch(dolphin.getUUID(), level.dimension().location(), dolphin.blockPosition());
			host.reterraforged$treasureSearch(search);
		}
		return search;
	}

	private boolean belongsTo(Dolphin dolphin, ServerLevel level) {
		return this.dolphin.equals(dolphin.getUUID()) && this.dimension.equals(level.dimension().location())
			&& dolphin.isAlive() && dolphin.gotFish();
	}

	public boolean ready(Dolphin dolphin, ServerLevel level, StructureLocateService service) {
		if (!this.belongsTo(dolphin, level) || ((Host) dolphin).reterraforged$treasureSearch() != this) return false;
		return this.ready(service);
	}

	boolean ready(StructureLocateService service) {
		if (this.consumed) return true;
		if (this.service != service) this.detach();
		if (this.request == null) {
			this.service = service;
			this.request = service.request(new StructureLocateService.Query(StructureTags.DOLPHIN_LOCATED, this.origin, 50, false), () -> { });
		}
		return switch (service.peek(this.request).status()) {
			case FOUND, EXHAUSTED -> true;
			case CANCELLED -> {
				this.detach();
				yield false;
			}
			case PENDING -> false;
		};
	}

	public boolean consume(Dolphin dolphin, ServerLevel level) {
		if (!this.belongsTo(dolphin, level) || ((Host) dolphin).reterraforged$treasureSearch() != this) return false;
		return this.consume();
	}

	boolean consume() {
		if (this.consumed) return true;
		if (this.request == null) return false;
		var answer = this.service.claim(this.request);
		switch (answer.status()) {
			case FOUND, EXHAUSTED -> {
				this.consumed = true;
				this.target = answer.target() == null ? null : answer.target().position();
				this.request = null;
				this.service = null;
				return true;
			}
			case CANCELLED -> this.detach();
			case PENDING -> { }
		}
		return false;
	}

	public BlockPos target() {
		return this.target;
	}

	public static void detach(Dolphin dolphin) {
		var search = ((Host) dolphin).reterraforged$treasureSearch();
		if (search != null) search.detach();
	}

	private void detach() {
		if (this.request != null) this.service.cancel(this.request);
		this.request = null;
		this.service = null;
	}

	public static void reset(Dolphin dolphin) {
		detach(dolphin);
		((Host) dolphin).reterraforged$treasureSearch(null);
	}

	public static void save(Dolphin dolphin, CompoundTag data) {
		var search = ((Host) dolphin).reterraforged$treasureSearch();
		if (search == null || !dolphin.gotFish()) return;
		data.put(SAVE_KEY, search.save());
	}

	CompoundTag save() {
		CompoundTag tag = new CompoundTag();
		tag.putUUID("Dolphin", this.dolphin);
		tag.putString("Dimension", this.dimension.toString());
		tag.putLong("Origin", this.origin.asLong());
		tag.putBoolean("Consumed", this.consumed);
		if (this.target != null) tag.putLong("Target", this.target.asLong());
		return tag;
	}

	public static void load(Dolphin dolphin, ServerLevel level, CompoundTag data) {
		if (!data.contains(SAVE_KEY, CompoundTag.TAG_COMPOUND)) return;
		var search = load(data.getCompound(SAVE_KEY));
		if (search != null && search.belongsTo(dolphin, level)) ((Host) dolphin).reterraforged$treasureSearch(search);
	}

	static DolphinTreasureSearch load(CompoundTag tag) {
		if (!tag.hasUUID("Dolphin") || !tag.contains("Origin", CompoundTag.TAG_LONG)) return null;
		ResourceLocation dimension = ResourceLocation.tryParse(tag.getString("Dimension"));
		if (dimension == null) return null;
		var search = new DolphinTreasureSearch(tag.getUUID("Dolphin"), dimension, BlockPos.of(tag.getLong("Origin")));
		search.consumed = tag.getBoolean("Consumed");
		if (search.consumed && tag.contains("Target", CompoundTag.TAG_LONG)) search.target = BlockPos.of(tag.getLong("Target"));
		return search;
	}
}
