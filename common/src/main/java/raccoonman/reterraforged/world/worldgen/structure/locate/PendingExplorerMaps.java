package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ClientboundMapItemDataPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.inventory.CartographyTableMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.MapDecorations;
import net.minecraft.world.item.component.MapPostProcessing;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.maps.MapDecoration;
import net.minecraft.world.level.saveddata.maps.MapDecorationType;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;

public final class PendingExplorerMaps extends SavedData {
	private static final String STORE = "reterraforged_explorer_maps";
	private static final int VERSION = 2;
	private static final int STEPS_PER_TICK = 8;
	private static final Factory<PendingExplorerMaps> FACTORY = new Factory<>(PendingExplorerMaps::new, PendingExplorerMaps::load, null);

	private final Map<MapId, Job> jobs = new HashMap<>();
	// Unloaded containers and cloned stacks can reference these results indefinitely.
	private final Map<MapId, Found> found = new HashMap<>();
	private final Map<MapId, ItemStack> exhausted = new HashMap<>();
	private final ArrayDeque<MapId> work = new ArrayDeque<>();
	private final Set<MapItemSavedData> terrainMaps = Collections.newSetFromMap(new WeakHashMap<>());

	public record Opening(BlockPos target, ItemStack pending) { }

	private record Found(BlockPos target, Holder<MapDecorationType> decoration) { }

	private enum State { SEARCH, PREVIEW, DERIVE }

	private static final class Job {
		final ResourceKey<Level> dimension;
		final byte scale;
		final boolean locked;
		final Holder<MapDecorationType> decoration;
		State state;
		BlockPos target;
		StructureLocateService.Query query;
		ItemStack original = ItemStack.EMPTY;
		MapId parent;
		MapPostProcessing operation;

		StructureLocateService service;
		StructureLocateService.Request request;
		ExplorerMapPreview preview;
		MapItemSavedData metadata;
		Set<ServerPlayer> metadataViewers;
		int earliestTick;
		boolean readyReported;

		Job(ResourceKey<Level> dimension, byte scale, boolean locked, Holder<MapDecorationType> decoration, State state) {
			this.dimension = dimension;
			this.scale = scale;
			this.locked = locked;
			this.decoration = decoration;
			this.state = state;
		}

		void resetSearch() {
			if (this.request != null) this.service.cancel(this.request);
			this.request = null;
			this.service = null;
		}
	}

	public static Opening open(ServerLevel level, StructureLocateService service, StructureLocateService.Query query,
			byte scale, Holder<MapDecorationType> decoration, ItemStack original) {
		try (var scope = LocateTickAccounting.open(level)) {
			var request = service.request(query, () -> { });
			var answer = service.peek(request);
			if (answer.status() == StructureLocateService.Status.FOUND || answer.status() == StructureLocateService.Status.EXHAUSTED) {
				ExplorerMapTiming.reportReady(level, null, query.origin(), service, request);
				answer = service.claim(request);
				if (answer.status() == StructureLocateService.Status.FOUND) return new Opening(answer.target().position(), null);
				if (answer.status() == StructureLocateService.Status.EXHAUSTED) return new Opening(null, null);
			}

			MapId id = level.getFreeMapId();
			var job = get(level.getServer()).rememberSearch(id, level.dimension(), query, scale, decoration, original);
			job.service = service;
			job.request = request;
			job.earliestTick = level.getServer().getTickCount() + 1;
			return new Opening(null, pendingStack(id));
		}
	}

	public static void deferWarmPreview(ServerLevel level, ItemStack map, BlockPos target, byte scale, Holder<MapDecorationType> decoration) {
		try (var scope = LocateTickAccounting.open(level)) {
			var job = new Job(level.dimension(), scale, false, decoration, State.PREVIEW);
			job.target = target.immutable();
			job.earliestTick = level.getServer().getTickCount() + 1;
			get(level.getServer()).add(map.get(DataComponents.MAP_ID), job);
		}
	}

	private static PendingExplorerMaps get(MinecraftServer server) {
		return server.overworld().getDataStorage().computeIfAbsent(FACTORY, STORE);
	}

	public static boolean enabled(ServerLevel level) {
		return HydrologySearch.enabled(level) || HydrologySearch.enabled(level.getServer().overworld());
	}

	Job rememberSearch(MapId id, ResourceKey<Level> dimension, StructureLocateService.Query query,
			byte scale, Holder<MapDecorationType> decoration, ItemStack original) {
		var job = new Job(dimension, scale, false, decoration, State.SEARCH);
		job.query = query;
		job.original = original.copy();
		this.add(id, job);
		return job;
	}

	private void add(MapId id, Job job) {
		this.jobs.put(id, job);
		this.work.addLast(id);
		this.setDirty();
	}

	public static ItemStack resolve(ServerLevel level, ItemStack stack) {
		if (!ExplorerMapMarker.isPending(stack) || !enabled(level)) return stack;
		try (var scope = LocateTickAccounting.open(level)) {
			return get(level.getServer()).resolveStack(stack, level);
		}
	}

	ItemStack resolveStack(ItemStack stack, @Nullable ServerLevel level) {
		var id = stack.get(DataComponents.MAP_ID);
		var job = this.jobs.get(id);
		if (job != null && job.state == State.PREVIEW) return finishStack(stack, job.target, job.decoration);
		var result = this.found.get(id);
		if (result != null) return finishStack(stack, result.target, result.decoration);
		var original = this.exhausted.get(id);
		return original == null ? stack : restore(stack, original, level);
	}

	public static void refreshTable(ServerPlayer player, CartographyTableMenu table) {
		var input = table.getSlot(CartographyTableMenu.MAP_SLOT);
		var stack = input.getItem();
		if (!ExplorerMapMarker.isPending(stack)) return;
		try (var scope = LocateTickAccounting.open(player.serverLevel())) {
			var resolved = resolve(player.serverLevel(), stack);
			if (resolved != stack) replaceInput(input, table.getSlot(CartographyTableMenu.RESULT_SLOT), resolved);
			view(player, resolved);
		}
	}

	static void replaceInput(Slot input, Slot output, ItemStack resolved) {
		// Vanilla leaves the previous result untouched when the restored map has no saved data.
		output.container.removeItemNoUpdate(output.getContainerSlot());
		input.set(resolved);
	}

	static ItemStack pendingStack(MapId id) {
		var stack = new ItemStack(Items.FILLED_MAP);
		ExplorerMapMarker.mark(stack, id);
		return stack;
	}

	static ItemStack finishStack(ItemStack pending, BlockPos target, Holder<MapDecorationType> decoration) {
		ItemStack result = pending.copy();
		if (!result.getOrDefault(DataComponents.MAP_DECORATIONS, MapDecorations.EMPTY).decorations().containsKey("+")) {
			var color = result.get(DataComponents.MAP_COLOR);
			MapItemSavedData.addTargetDecoration(result, target, "+", decoration);
			if (color != null) result.set(DataComponents.MAP_COLOR, color);
		}
		ExplorerMapMarker.clear(result);
		return result;
	}

	static ItemStack restore(ItemStack stack, ItemStack original) {
		return restore(stack, original, null);
	}

	private static ItemStack restore(ItemStack stack, ItemStack original, @Nullable ServerLevel level) {
		ItemStack restored = original.copyWithCount(stack.getCount() == 1 ? original.getCount() : stack.getCount());
		ItemStack downstream = stack.copy();
		ExplorerMapMarker.clear(downstream);
		downstream.remove(DataComponents.MAP_ID);
		downstream.remove(DataComponents.MAP_POST_PROCESSING);
		DataComponentPatch patch = downstream.getComponentsPatch()
			.forget(type -> type == DataComponents.MAP_ID || type == DataComponents.MAP_POST_PROCESSING
				|| type == DataComponents.CUSTOM_DATA && !downstream.has(DataComponents.CUSTOM_DATA));
		restored.applyComponents(patch);
		if (level != null && LocateTrace.ENABLED) {
			LocateTickAccounting.recordMapWork(level, 0, patch.entrySet().size(), 0);
		}
		return restored;
	}

	/** Supplies metadata only to server-side crafting. No placeholder is installed as world map data. */
	public static MapItemSavedData craftingData(ItemStack stack, Level level) {
		if (!(level instanceof ServerLevel serverLevel) || !enabled(serverLevel)) return null;
		try (var scope = LocateTickAccounting.open(serverLevel)) {
			Job job = get(level.getServer()).jobs.get(stack.get(DataComponents.MAP_ID));
			if (job == null) return null;
			if (job.metadata == null) {
				job.metadata = MapItemSavedData.createForClient(job.scale, job.locked, job.dimension);
				if (job.decoration.value().explorationMapElement()) {
					job.metadata.addClientSideDecorations(java.util.List.of(new MapDecoration(job.decoration, (byte) 0, (byte) 0, (byte) 0, Optional.empty())));
				}
			}
			return job.metadata;
		}
	}

	public static boolean deferOperation(Level level, ItemStack stack, MapPostProcessing operation) {
		if (!(level instanceof ServerLevel serverLevel) || !enabled(serverLevel)) return false;
		try (var scope = LocateTickAccounting.open(serverLevel)) {
			ItemStack resolved = resolve(serverLevel, stack);
			if (resolved != stack && resolved.is(Items.FILLED_MAP)) {
				var patch = resolved.getComponentsPatch();
				stack.applyComponents(patch);
				if (LocateTrace.ENABLED) LocateTickAccounting.recordMapWork(serverLevel, 0, patch.entrySet().size(), 0);
				ExplorerMapMarker.clear(stack);
			}
			var maps = get(level.getServer());
			MapId parentId = stack.get(DataComponents.MAP_ID);
			var parent = maps.jobs.get(parentId);
			if (parent == null) return false;
			byte scale = operation == MapPostProcessing.SCALE ? (byte) Mth.clamp(parent.scale + 1, 0, 4) : parent.scale;
			var child = new Job(parent.dimension, scale, operation == MapPostProcessing.LOCK, parent.decoration, State.DERIVE);
			child.parent = parentId;
			child.operation = operation;
			child.earliestTick = serverLevel.getServer().getTickCount() + 1;
			MapId id = level.getFreeMapId();
			maps.add(id, child);
			ExplorerMapMarker.mark(stack, id);
			return true;
		}
	}

	public static boolean painting(ServerLevel level, ItemStack stack) {
		var job = get(level.getServer()).jobs.get(stack.get(DataComponents.MAP_ID));
		return job != null && job.state == State.PREVIEW;
	}

	public static void trackTerrainMap(ServerLevel level, ItemStack stack, MapItemSavedData data) {
		var maps = get(level.getServer());
		if (maps.manages(stack.get(DataComponents.MAP_ID))) maps.terrainMaps.add(data);
	}

	public static boolean usesLoadedTerrain(ServerLevel level, MapItemSavedData data) {
		return get(level.getServer()).terrainMaps.contains(data);
	}

	public static net.minecraft.network.protocol.Packet<?> pendingPacket(ServerPlayer player, ItemStack stack) {
		if (!ExplorerMapMarker.isPending(stack) || !enabled(player.serverLevel())) return null;
		try (var scope = LocateTickAccounting.open(player.serverLevel())) {
			var id = stack.get(DataComponents.MAP_ID);
			var job = get(player.getServer()).jobs.get(id);
			if (job == null || job.state != State.SEARCH && job.state != State.DERIVE) return null;
			if (job.metadataViewers == null) job.metadataViewers = Collections.newSetFromMap(new WeakHashMap<>());
			return job.metadataViewers.add(player)
				? new ClientboundMapItemDataPacket(id, job.scale, job.locked, Optional.empty(), Optional.empty())
				: null;
		}
	}

	public static void view(ServerPlayer viewer, ItemStack map) {
		if (!map.has(DataComponents.MAP_ID) || !enabled(viewer.serverLevel())) return;
		try (var scope = LocateTickAccounting.open(viewer.serverLevel())) {
			var id = map.get(DataComponents.MAP_ID);
			var maps = get(viewer.getServer());
			var job = maps.jobs.get(id);
			if (job == null && !maps.found.containsKey(id)) return;
			if (job != null && job.state != State.PREVIEW) {
				var packet = pendingPacket(viewer, map);
				if (packet != null) viewer.connection.send(packet);
				return;
			}
			var data = viewer.serverLevel().getMapData(id);
			if (data != null) {
				data.tickCarriedBy(viewer, map);
				data.getHoldingPlayer(viewer);
				var packet = data.getUpdatePacket(id, viewer);
				if (packet != null) viewer.connection.send(packet);
			}
		}
	}

	public static void tick(MinecraftServer server) {
		try (var scope = LocateTickAccounting.open(server, "explorer-map-queue")) {
			boolean recovery = !LevelStructureLocateService.asyncEnabled();
			boolean recoveryFirst = (server.getTickCount() & 2) == 0;
			if (recovery && recoveryFirst) LevelStructureLocateService.tickRecovery(server);
			get(server).advance(server);
			if (recovery && !recoveryFirst) LevelStructureLocateService.tickRecovery(server);
		}
	}

	private void advance(MinecraftServer server) {
		int visits = Math.min(this.work.size(), STEPS_PER_TICK);
		while (visits-- > 0 && LocateTickAccounting.canWork(server)) {
			MapId id = this.work.removeFirst();
			var job = this.jobs.get(id);
			ServerLevel level = server.getLevel(job.dimension);
			if (level != null && job.earliestTick <= server.getTickCount() && HydrologySearch.enabled(level)) {
				this.step(id, level);
			}
			if (this.jobs.containsKey(id)) this.work.addLast(id);
		}
	}

	void step(MapId id, ServerLevel level) {
		var job = this.jobs.get(id);
		switch (job.state) {
			case SEARCH -> this.search(id, level, job);
			case PREVIEW -> this.preview(id, level, job);
			case DERIVE -> this.derive(id, level, job);
		}
	}

	private void search(MapId id, ServerLevel level, Job job) {
		var service = LevelStructureLocateService.forMaps(level, true);
		if (job.service != service) job.resetSearch();
		if (service == null || !LocateTickAccounting.canWork(level)) return;
		if (job.request == null) {
			if (service instanceof LevelStructureLocateService engine && !engine.canRequestMap(job.query)) return;
			job.service = service;
			job.request = service.request(job.query, () -> { });
		}
		if (!job.readyReported) job.readyReported = ExplorerMapTiming.reportReady(level, id, job.query.origin(), service, job.request);
		var answer = service.peek(job.request);
		if (answer.status() == StructureLocateService.Status.PENDING) return;
		if (answer.status() == StructureLocateService.Status.CANCELLED) {
			job.resetSearch();
			return;
		}
		var accepted = service.claim(job.request);
		switch (accepted.status()) {
			case FOUND -> this.accept(id, level, job, accepted.target().position());
			case EXHAUSTED -> this.accept(id, level, job, null);
			case CANCELLED -> job.resetSearch();
			case PENDING -> { }
		}
	}

	private void accept(MapId id, ServerLevel level, Job job, @Nullable BlockPos target) {
		job.resetSearch();
		if (target == null) {
			this.exhaust(id, job.original);
			return;
		}
		installTargetData(level, id, job, target);
		LocateTickAccounting.recordMapWork(level, 0, 0, 1);
		job.target = target;
		job.state = State.PREVIEW;
		job.original = ItemStack.EMPTY;
		job.query = null;
		job.metadata = null;
		job.metadataViewers = null;
		job.earliestTick = level.getServer().getTickCount() + 1;
		this.setDirty();
	}

	private void preview(MapId id, ServerLevel level, Job job) {
		try (var scope = LocateTickAccounting.open(level, "explorer-map-preview")) {
			// getMapData also resumes a pending shared cursor after loading the map from disk.
			MapItemSavedData data = level.getMapData(id);
			if (data == null) data = installTargetData(level, id, job, job.target);
			if (job.preview == null) job.preview = new ExplorerMapPreview();
			if (job.preview.completeOrQueue(level, data)) this.complete(id, new Found(job.target, job.decoration));
		}
	}

	private void derive(MapId id, ServerLevel level, Job job) {
		var original = this.exhausted.get(job.parent);
		if (original != null) {
			this.exhaust(id, original);
			return;
		}
		var parent = this.found.get(job.parent);
		if (parent == null) return;
		MapItemSavedData source = level.getMapData(job.parent);
		if (source == null) return;
		installData(level, id, applyOperation(source, job.operation));
		this.complete(id, parent);
	}

	static MapItemSavedData applyOperation(MapItemSavedData source, MapPostProcessing operation) {
		return operation == MapPostProcessing.LOCK ? source.locked() : source.scaled();
	}

	private void complete(MapId id, Found result) {
		this.jobs.remove(id);
		this.found.put(id, result);
		this.setDirty();
	}

	private static MapItemSavedData installTargetData(ServerLevel level, MapId id, Job job, BlockPos target) {
		var data = MapItemSavedData.createFresh(target.getX(), target.getZ(), job.scale, true, true, job.dimension);
		installData(level, id, data);
		return data;
	}

	private static void installData(ServerLevel level, MapId id, MapItemSavedData data) {
		try (var scope = LocateTickAccounting.open(level)) {
			level.setMapData(id, data);
		}
	}

	public static boolean manages(ServerLevel level, MapId id) {
		if (!enabled(level)) return false;
		try (var scope = LocateTickAccounting.open(level)) {
			return get(level.getServer()).manages(id);
		}
	}

	private boolean manages(MapId id) {
		return this.jobs.containsKey(id) || this.found.containsKey(id);
	}

	private void exhaust(MapId id, ItemStack original) {
		this.jobs.remove(id);
		this.exhausted.put(id, original);
		this.setDirty();
	}

	@Override
	public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
		tag.putInt("Version", VERSION);
		var ops = registries.createSerializationContext(NbtOps.INSTANCE);
		ListTag entries = new ListTag();
		this.jobs.forEach((id, job) -> {
			CompoundTag entry = new CompoundTag();
			entry.putInt("Id", id.id());
			entry.putString("Dimension", job.dimension.location().toString());
			entry.putByte("Scale", job.scale);
			entry.putBoolean("Locked", job.locked);
			entry.put("Decoration", MapDecorationType.CODEC.encodeStart(ops, job.decoration).getOrThrow());
			entry.putString("State", job.state.name());
			if (!job.original.isEmpty()) entry.put("Original", job.original.save(registries));
			if (job.target != null) entry.putLong("Target", job.target.asLong());
			if (job.query != null) {
				entry.putString("Destination", job.query.destination().location().toString());
				entry.putLong("Origin", job.query.origin().asLong());
				entry.putInt("Radius", job.query.radius());
				entry.putBoolean("SkipKnown", job.query.skipKnown());
			}
			if (job.state == State.DERIVE) {
				entry.putInt("Parent", job.parent.id());
				entry.putString("Operation", job.operation.name());
			}
			entries.add(entry);
		});
		tag.put("Maps", entries);
		ListTag results = new ListTag();
		this.found.forEach((id, result) -> {
			var entry = new CompoundTag();
			entry.putInt("Id", id.id());
			entry.putLong("Target", result.target.asLong());
			entry.put("Decoration", MapDecorationType.CODEC.encodeStart(ops, result.decoration).getOrThrow());
			results.add(entry);
		});
		this.exhausted.forEach((id, original) -> {
			var entry = new CompoundTag();
			entry.putInt("Id", id.id());
			if (!original.isEmpty()) entry.put("Original", original.save(registries));
			results.add(entry);
		});
		tag.put("Results", results);
		return tag;
	}

	static PendingExplorerMaps load(CompoundTag tag, HolderLookup.Provider registries) {
		int version = tag.getInt("Version");
		if ((version != 1 && version != VERSION) || !tag.contains("Maps", Tag.TAG_LIST)) {
			throw new IllegalArgumentException("Unsupported explorer map work data");
		}
		var maps = new PendingExplorerMaps();
		var ops = registries.createSerializationContext(NbtOps.INSTANCE);
		for (Tag value : tag.getList("Results", Tag.TAG_COMPOUND)) {
			var entry = (CompoundTag) value;
			var id = new MapId(entry.getInt("Id"));
			if (entry.contains("Target", Tag.TAG_LONG)) {
				var decoration = MapDecorationType.CODEC.parse(ops, entry.get("Decoration")).getOrThrow();
				maps.found.put(id, new Found(BlockPos.of(entry.getLong("Target")), decoration));
			} else {
				maps.exhausted.put(id, original(entry, registries));
			}
		}
		for (Tag value : tag.getList("Maps", Tag.TAG_COMPOUND)) {
			var entry = (CompoundTag) value;
			var dimension = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(entry.getString("Dimension")));
			var decoration = MapDecorationType.CODEC.parse(ops, entry.get("Decoration")).getOrThrow();
			var id = new MapId(entry.getInt("Id"));
			String name = entry.getString("State");
			if (name.equals("FOUND")) {
				maps.complete(id, new Found(BlockPos.of(entry.getLong("Target")), decoration));
				continue;
			}
			if (name.equals("EXHAUSTED")) {
				maps.exhaust(id, original(entry, registries));
				continue;
			}
			var state = State.valueOf(name);
			var job = new Job(dimension, entry.getByte("Scale"), entry.getBoolean("Locked"), decoration, state);
			job.original = original(entry, registries);
			if (entry.contains("Target", Tag.TAG_LONG)) job.target = BlockPos.of(entry.getLong("Target"));
			if (state == State.SEARCH) {
				job.query = new StructureLocateService.Query(
					TagKey.create(Registries.STRUCTURE, ResourceLocation.parse(entry.getString("Destination"))),
					BlockPos.of(entry.getLong("Origin")), entry.getInt("Radius"), entry.getBoolean("SkipKnown"));
			} else if (state == State.DERIVE) {
				job.parent = new MapId(entry.getInt("Parent"));
				job.operation = MapPostProcessing.valueOf(entry.getString("Operation"));
			}
			maps.jobs.put(id, job);
			maps.work.addLast(id);
		}
		return maps;
	}

	private static ItemStack original(CompoundTag entry, HolderLookup.Provider registries) {
		return entry.contains("Original", Tag.TAG_COMPOUND)
			? ItemStack.parse(registries, entry.get("Original")).orElseThrow() : ItemStack.EMPTY;
	}
}
