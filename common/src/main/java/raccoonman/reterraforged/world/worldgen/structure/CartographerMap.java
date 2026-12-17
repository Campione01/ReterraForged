package raccoonman.reterraforged.world.worldgen.structure;

import java.util.ArrayList;
import java.util.Optional;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.saveddata.maps.MapDecorationType;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.structure.MapBiomePreview.PaintProgress;
import raccoonman.reterraforged.world.worldgen.structure.locate.LevelStructureLocateService;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.PendingExplorerMaps;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocateService;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocateService.Query;

/** Parameters from the actual explorer listing and its invocation of the map locate method. */
public record CartographerMap(Query query, ResourceLocation dimension, int emeralds, String name,
		ResourceLocation decoration, int uses, int xp) {
	public static final byte SCALE = 2;

	public interface LevelHost {
		CartographyWork reterraforged$cartographyWork();
	}

	public static int tick(ServerLevel level, long deadline) {
		CartographyWork work = work(level);
		if (work == null) return 0;
		try (var timing = LocateTickAccounting.open(level, "preview-queue")) {
			return work.tick(level, deadline);
		}
	}

	public static void advanceOffers(ServerLevel level, long deadline) {
		CartographyWork work = work(level);
		if (work == null) return;
		try (var timing = LocateTickAccounting.open(level, "offer-queue")) {
			work.advanceOffers(level, deadline);
		}
	}

	public static void warmTarget(ServerLevel level, BlockPos position) {
		CartographyWork work = work(level);
		if (work == null) return;
		try (var timing = LocateTickAccounting.open(level)) {
			work.warmTarget(position);
		}
	}

	/** Register a delivered target's real saved map with the shared, restartable renderer. */
	public static boolean queuePreview(ServerLevel level, MapItemSavedData map, PaintProgress progress) {
		if (!level.dimension().equals(map.dimension)) return false;
		CartographyWork work = work(level);
		if (work == null) return false;
		try (var timing = LocateTickAccounting.open(level, "preview-queue")) {
			if (progress.reterraforged$previewPixel() == PaintProgress.UNSTARTED) progress.reterraforged$setPreviewPixel(0);
			work.resumePreview(map);
			return true;
		}
	}

	public static void resumePreview(ServerLevel accessLevel, MapId id, @Nullable MapItemSavedData map) {
		if (!(map instanceof PaintProgress progress) || !MapBiomePreview.isPendingPaint(progress.reterraforged$previewPixel())) return;
		var server = accessLevel.getServer();
		if (!server.isSameThread()) return;
		ServerLevel level = server.getLevel(map.dimension);
		if (level instanceof LevelHost host && HydrologySearch.enabled(level)) {
			try (var timing = LocateTickAccounting.open(level)) {
				boolean async = LevelStructureLocateService.enabled(level);
				boolean managed = !async && PendingExplorerMaps.manages(level, id);
				host.reterraforged$cartographyWork().resumePreview(map, progress, async, managed);
			}
		}
	}

	public static void tickFallbacks(MinecraftServer server) {
		if (!LocateTickAccounting.canWork(server)) return;
		try (var timing = LocateTickAccounting.open(server, "trade-map-preview")) {
			var levels = new ArrayList<ServerLevel>();
			for (var level : server.getAllLevels()) {
				if (level instanceof LevelHost host && HydrologySearch.enabled(level)
						&& host.reterraforged$cartographyWork().hasFallbacks()) levels.add(level);
			}
			if (levels.isEmpty()) return;
			// Each pair of ticks gives the ledger and trade maps one turn at the full budget.
			int first = Math.floorMod(server.getTickCount() / 2, levels.size());
			for (int i = 0; i < levels.size() && LocateTickAccounting.canWork(server); i++) {
				ServerLevel level = levels.get((first + i) % levels.size());
				((LevelHost) level).reterraforged$cartographyWork().tickFallbacks(level);
			}
		}
	}

	public static void invalidatePreviews(ServerLevel level) {
		CartographyWork work = work(level);
		if (work == null) return;
		try (var timing = LocateTickAccounting.open(level)) {
			work.invalidatePreviews();
		}
	}

	public static void close(ServerLevel level) {
		if (level instanceof LevelHost host) {
			CartographyWork work = host.reterraforged$cartographyWork();
			try (var timing = work.service() != null ? LocateTickAccounting.open(level) : null) {
				work.clear();
			}
		}
	}

	public static @Nullable CartographyWork work(ServerLevel level) {
		StructureLocateService service = StructureLocateService.get(level);
		if (service == null || !(level instanceof LevelHost host)) return null;
		try (var timing = LocateTickAccounting.open(level)) {
			CartographyWork work = host.reterraforged$cartographyWork();
			work.bind(service);
			return work;
		}
	}

	public CompoundTag save() {
		CompoundTag tag = new CompoundTag();
		tag.putString("destination", this.query.destination().location().toString());
		tag.putLong("origin", this.query.origin().asLong());
		tag.putInt("radius", this.query.radius());
		tag.putBoolean("skip_known", this.query.skipKnown());
		tag.putString("dimension", this.dimension.toString());
		tag.putInt("emeralds", this.emeralds);
		tag.putString("name", this.name);
		tag.putString("decoration", this.decoration.toString());
		tag.putInt("uses", this.uses);
		tag.putInt("xp", this.xp);
		return tag;
	}

	public static @Nullable CartographerMap restore(CompoundTag tag, ServerLevel level) {
		ResourceLocation destination = ResourceLocation.tryParse(tag.getString("destination"));
		ResourceLocation dimension = ResourceLocation.tryParse(tag.getString("dimension"));
		ResourceLocation decoration = ResourceLocation.tryParse(tag.getString("decoration"));
		int emeralds = tag.getInt("emeralds");
		int radius = tag.getInt("radius");
		int uses = tag.getInt("uses");
		String name = tag.getString("name");
		if (destination == null || !level.dimension().location().equals(dimension) || decoration == null || emeralds < 1
				|| uses < 1 || name.isEmpty() || radius < 0 || !tag.contains("origin", Tag.TAG_LONG)
				|| !tag.contains("radius", Tag.TAG_INT) || !tag.contains("skip_known", Tag.TAG_BYTE)) {
			return null;
		}
		Query query = new Query(TagKey.create(Registries.STRUCTURE, destination), BlockPos.of(tag.getLong("origin")),
			radius, tag.getBoolean("skip_known"));
		return new CartographerMap(query, dimension, emeralds, name, decoration, uses, tag.getInt("xp"));
	}

	public @Nullable Holder<MapDecorationType> icon(ServerLevel level) {
		return level.registryAccess().registryOrThrow(Registries.MAP_DECORATION_TYPE).getHolder(this.decoration).orElse(null);
	}

	public MerchantOffer create(ServerLevel level, BlockPos target, Holder<MapDecorationType> icon) {
		try (var timing = LocateTickAccounting.open(level, "prepare-map")) {
			ItemStack map = MapItem.create(level, target.getX(), target.getZ(), SCALE, true, true);
			MapItemSavedData.addTargetDecoration(map, target, "+", icon);
			map.set(DataComponents.ITEM_NAME, Component.translatable(this.name));
			return new MerchantOffer(new ItemCost(Items.EMERALD, this.emeralds), Optional.of(new ItemCost(Items.COMPASS)),
				map, this.uses, this.xp, 0.2F);
		}
	}
}
