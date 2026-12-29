package raccoonman.reterraforged.world.worldgen.structure;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.npc.VillagerTrades;
import net.minecraft.world.entity.npc.VillagerTrades.ItemListing;
import net.minecraft.world.entity.npc.VillagerType;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.levelgen.structure.Structure;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.world.worldgen.structure.locate.LevelStructureLocateService;
import raccoonman.reterraforged.world.worldgen.structure.locate.LevelStructureLocateService.Prefetch;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTrace;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocateService;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocateService.Claim;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocateService.Query;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocateService.Request;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocateService.Status;

/** Owns the selected slots and remaining native draws for one cartographer. */
public final class CartographerTradeState {
	public static final String SAVE_KEY = "reterraforged:cartographer_trades";
	private static final int VERSION = 1;
	private static final int MAX_PENDING = 64;
	private static final int MAX_SAVED_LISTINGS = 4096;

	private final WeakReference<Villager> villager;
	private final Map<Long, Slot> pending = new LinkedHashMap<>();
	private final Map<MerchantOffer, Long> offerOrder = new IdentityHashMap<>();
	private final Map<TagKey<Structure>, PrefetchInterest> prefetches = new LinkedHashMap<>();
	private final CartographyWork.PendingOffer reorderTask = this::advanceReorder;
	private final CartographyWork.PendingOffer syncOffersTask = this::syncOffers;
	private final CartographyWork.PendingOffer syncInventoryTask = this::syncInventory;
	private long generation;
	private long nextOrder;
	private long[] savedOrder;
	private boolean reorder;
	private boolean tracked = true;
	private boolean localFallback;
	private @Nullable MerchantMenu queuedOffersMenu;
	private @Nullable MerchantMenu queuedInventoryMenu;
	private @Nullable CartographyWork reorderWork;
	private @Nullable LevelStructureLocateService prefetchService;
	private @Nullable Roll rolling;
	private @Nullable Draw drawing;

	public interface Host {
		@Nullable CartographerTradeState reterraforged$cartographerTrades(boolean create);
	}

	public interface ZombieHost {
		void reterraforged$copyCartographerTrades(Villager source);
	}

	public interface MapListing {
		TagKey<Structure> reterraforged$mapDestination();
	}

	public interface TypeSpecificListing {
		@Nullable ItemListing reterraforged$tradeForType(VillagerType type);
	}

	public interface OpenMenu {
		boolean reterraforged$usesMerchant(Merchant merchant);
		int reterraforged$merchantSelection();
		void reterraforged$updateMerchantResult(int selection);
	}

	public interface RandomAccess {
		RandomCursor reterraforged$saveCartographerRandom();
		void reterraforged$loadCartographerRandom(RandomCursor cursor);
	}

	public interface GaussianAccess {
		RandomCursor reterraforged$saveCartographerGaussian(long seed);
		void reterraforged$loadCartographerGaussian(RandomCursor cursor);
	}

	public record RandomCursor(long seed, boolean hasGaussian, double gaussian) {
		private RandomSource resume() {
			RandomSource random = RandomSource.create(this.seed);
			if (random instanceof RandomAccess access) access.reterraforged$loadCartographerRandom(this);
			return random;
		}
	}

	public CartographerTradeState(Villager villager) {
		this.villager = new WeakReference<>(villager);
	}

	public static @Nullable CartographerTradeState get(Villager villager, boolean create) {
		return villager instanceof Host host ? host.reterraforged$cartographerTrades(create) : null;
	}

	public static boolean isCartographer(Villager villager) {
		return villager.getVillagerData().getProfession() == VillagerProfession.CARTOGRAPHER;
	}

	public Roll beginRoll(Villager villager, MerchantOffers offers, ItemListing[] listings) {
		int tier = villager.getVillagerData().getLevel();
		Roll roll = new Roll(this.rolling, this.generation, tier, villager.blockPosition().immutable(),
			listings.clone(), Arrays.equals(listings, tierListings(villager, tier)), offers);
		for (int i = 0; i < listings.length; i++) roll.remaining.add(i);
		this.rolling = roll;
		return roll;
	}

	public void endRoll(Roll roll) {
		this.rolling = roll.previous;
		roll.previous = null;
		roll.offers = null;
	}

	public void selected(int index) {
		if (this.rolling == null) return;
		this.rolling.selectedListing = this.rolling.remaining.remove(index);
		this.rolling.draws++;
	}

	public @Nullable Draw beginDraw(RandomSource random) {
		if (this.rolling == null) return null;
		return this.beginDraw(this.rolling, random, false);
	}

	private Draw beginDraw(Roll roll, RandomSource random, boolean resumed) {
		Draw draw = new Draw(this.drawing, roll, random, resumed);
		this.drawing = draw;
		return draw;
	}

	public @Nullable Draw currentDraw() {
		return this.drawing;
	}

	public boolean endDraw(Villager villager, Draw draw, @Nullable MerchantOffer result) {
		this.drawing = draw.previous;
		draw.roll.cursor = cursor(draw.random, villager, draw.roll);
		if (result != null) {
			if (draw.hasTarget() && draw.roll.offers != null) {
				traceSlot(villager, "immediate", draw.roll.selectedListing, draw.roll.draws, draw.roll.offers.size(), -1L);
			}
			draw.finishOffer(villager, result);
		}
		if (result != null || draw.map == null || draw.roll.generation != this.generation || this.pending.size() >= MAX_PENDING) {
			draw.cancel();
			return false;
		}
		if (draw.roll.offers == null) {
			draw.cancel();
			return false;
		}
		this.observe(draw.roll.offers);
		Slot slot = new Slot(this.nextOrder++, draw.roll.draws, draw.roll, draw.map);
		this.pending.put(slot.order, slot);
		slot.take(draw);
		traceSlot(villager, "reserved", draw.roll.selectedListing, slot.draw, draw.roll.offers.size(), slot.order);
		return true;
	}

	public void abortDraw(Draw draw) {
		this.drawing = draw.previous;
		draw.cancel();
	}

	public void loaded(Villager villager, ServerLevel level) {
		this.tracked = true;
		CartographyWork work = CartographerMap.work(level);
		this.localFallback = work == null;
		if (work != null) {
			this.pending.values().forEach(work::enqueue);
			this.updatePrefetch(villager, level);
		} else {
			// A saved query cannot resume without a queue, even in its original dimension.
			this.pending.values().forEach(Slot::enterFallback);
		}
		this.checkReady(villager, level);
		this.continueFallback(villager);
	}

	/** Finish one remaining draw at a time when the locate queue is unavailable. */
	public void continueFallback(Villager villager) {
		if (!this.localFallback || !this.tracked || this.pending.isEmpty() || villager.getTradingPlayer() != null
				|| !villager.isAlive() || !isCartographer(villager) || !(villager.level() instanceof ServerLevel level)
				|| !LocateTickAccounting.canWork(level)) return;
		try (var timing = LocateTickAccounting.open(level, "cartographer-fallback")) {
			Slot slot = this.pending.values().iterator().next();
			if (slot.map == null) slot.fallback(villager, null);
		}
	}

	public void unloaded() {
		this.tracked = false;
		this.queuedOffersMenu = null;
		this.queuedInventoryMenu = null;
		this.cancelReorder();
		this.cancelPrefetch();
		for (Slot slot : this.pending.values()) slot.cancel();
	}

	public void reset() {
		Villager owner = this.villager.get();
		try (var timing = owner != null && owner.level() instanceof ServerLevel level && LevelStructureLocateService.enabled(level)
				? LocateTickAccounting.open(level) : null) {
			this.cancelReorder();
			this.queuedOffersMenu = null;
			this.queuedInventoryMenu = null;
			this.cancelPrefetch();
			for (Slot slot : this.pending.values()) slot.cancel();
			this.pending.clear();
			this.offerOrder.clear();
			this.savedOrder = null;
			this.reorder = false;
			this.nextOrder = 0L;
			this.generation++;
		}
	}

	public void updatePrefetch(Villager villager, ServerLevel level) {
		try (var timing = LocateTickAccounting.open(level, "profession-prefetch")) {
			if (!LocateTickAccounting.canWork(level)) return;
			if (!this.tracked || !villager.isAlive() || !isCartographer(villager) || level.getEntity(villager.getUUID()) != villager
					|| !(StructureLocateService.get(level) instanceof LevelStructureLocateService service) || !service.looksAhead()) {
				this.cancelPrefetch();
				return;
			}
			Set<TagKey<Structure>> destinations = nextMapDestinations(villager);
			if (destinations.isEmpty()) {
				this.cancelPrefetch();
				return;
			}
			if (this.prefetchService != service) {
				this.cancelPrefetch();
				this.prefetchService = service;
			}
			this.prefetches.entrySet().removeIf(entry -> {
				if (destinations.contains(entry.getKey())) return false;
				Prefetch handle = entry.getValue().handle;
				if (handle != null) service.cancelPrefetch(handle);
				return true;
			});
			for (TagKey<Structure> destination : destinations) {
				PrefetchInterest interest = this.prefetches.computeIfAbsent(destination,
					unused -> new PrefetchInterest(villager.blockPosition().immutable()));
				if (LocateTickAccounting.canWork(level) && (interest.handle == null || !service.prefetchActive(interest.handle))) {
					interest.handle = service.prefetch(new Query(destination, interest.origin, 100, true));
				}
			}
		}
	}

	public boolean prefetchReady() {
		LevelStructureLocateService service = this.prefetchService;
		if (service == null || this.prefetches.isEmpty()) return false;
		for (PrefetchInterest interest : this.prefetches.values()) {
			if (interest.handle == null || !service.prefetchReady(interest.handle)) return false;
		}
		return true;
	}

	private void cancelPrefetch() {
		if (this.prefetchService != null) {
			for (PrefetchInterest interest : this.prefetches.values()) {
				if (interest.handle != null) this.prefetchService.cancelPrefetch(interest.handle);
			}
		}
		this.prefetches.clear();
		this.prefetchService = null;
	}

	public void checkReady(Villager villager, ServerLevel level) {
		this.closeMenu(villager);
		if (this.pending.isEmpty() || !this.tracked || !LocateTickAccounting.canWork(level)) return;
		CartographyWork work = CartographerMap.work(level);
		if (work == null) return;
		try (var timing = LocateTickAccounting.open(level)) {
			for (Slot slot : List.copyOf(this.pending.values())) {
				if (!LocateTickAccounting.canWork(level)) break;
				slot.advance(villager, level, work, false);
			}
		}
	}

	public void closeMenu(Villager villager) {
		if (!this.reorder || !this.tracked || villager.getTradingPlayer() != null || !(villager.level() instanceof ServerLevel level)) return;
		boolean enabled = LevelStructureLocateService.enabled(level);
		try (var timing = enabled ? LocateTickAccounting.open(level) : null) {
			if (enabled && !LocateTickAccounting.canWork(level)) {
				CartographyWork work = CartographerMap.work(level);
				if (work != null && this.reorderWork != work) {
					this.cancelReorder();
					this.reorderWork = work;
					work.enqueue(this.reorderTask);
				}
				return;
			}
			this.cancelReorder();
			this.orderOffers(villager.getOffers());
		}
	}

	private void cancelReorder() {
		if (this.reorderWork == null) return;
		this.reorderWork.dequeue(this.reorderTask);
		this.reorderWork = null;
	}

	private void advanceReorder(ServerLevel level, CartographyWork work) {
		if (this.reorderWork != work) return;
		this.reorderWork = null;
		Villager owner = this.villager.get();
		if (owner != null && owner.level() == level) this.closeMenu(owner);
	}

	public void save(Villager villager, CompoundTag entity) {
		if (this.pending.isEmpty() && !this.reorder) return;
		try (var timing = villager.level() instanceof ServerLevel level && LevelStructureLocateService.enabled(level)
				? LocateTickAccounting.open(level) : null) {
			MerchantOffers offers = villager.getOffers();
			if (!entity.contains("Offers", Tag.TAG_COMPOUND)) {
				entity.put("Offers", MerchantOffers.CODEC.encodeStart(villager.registryAccess().createSerializationContext(NbtOps.INSTANCE), offers).getOrThrow());
			}
			entity.put(SAVE_KEY, this.saveActiveSlots(villager, offers));
		}
	}

	public @Nullable CompoundTag zombify(Villager villager, UUID zombie) {
		if (this.pending.isEmpty() && !this.reorder) return null;
		CompoundTag tag = this.saveActiveSlots(villager, villager.getOffers());
		tag.putUUID("owner", zombie);
		return tag;
	}

	private CompoundTag saveActiveSlots(Villager villager, MerchantOffers offers) {
		this.observe(offers);
		CompoundTag tag = new CompoundTag();
		tag.putInt("version", VERSION);
		tag.putUUID("owner", villager.getUUID());
		tag.putString("dimension", villager.level().dimension().location().toString());
		tag.putLong("generation", this.generation);
		tag.putLong("next_order", this.nextOrder);
		tag.putLongArray("offer_order", offers.stream().mapToLong(this.offerOrder::get).toArray());
		tag.putBoolean("reorder", this.reorder);
		ListTag rolls = new ListTag();
		ListTag slots = new ListTag();
		Map<Roll, Integer> indexes = new IdentityHashMap<>();
		for (Slot slot : this.pending.values()) {
			int index = indexes.computeIfAbsent(slot.roll, roll -> {
				int nextIndex = rolls.size();
				rolls.add(roll.save());
				return nextIndex;
			});
			CompoundTag row = new CompoundTag();
			row.putLong("order", slot.order);
			row.putInt("draw", slot.draw);
			row.putInt("roll", index);
			if (slot.map != null) row.put("map", slot.map.save());
			slots.add(row);
		}
		tag.put("rolls", rolls);
		tag.put("slots", slots);
		return tag;
	}

	public static boolean hasSavedState(CompoundTag entity) {
		return entity.contains(SAVE_KEY, Tag.TAG_COMPOUND);
	}

	public void load(Villager villager, ServerLevel level, CompoundTag entity) {
		int count = entity.contains("Offers", Tag.TAG_COMPOUND) ? entity.getCompound("Offers").getList("Recipes", Tag.TAG_COMPOUND).size() : -1;
		this.restore(villager, level, entity.getCompound(SAVE_KEY), villager.getUUID(), count);
	}

	public void cure(Villager villager, ServerLevel level, CompoundTag tag, UUID zombie, int offerCount) {
		this.restore(villager, level, tag, zombie, offerCount);
		// convertTo adds the villager before vanilla restores its profession and offers.
		if (level.getEntity(villager.getUUID()) == villager) this.loaded(villager, level);
	}

	public static @Nullable CompoundTag readReservations(CompoundTag tag, UUID owner, String dimension) {
		if (!tag.hasUUID("owner") || !tag.getUUID("owner").equals(owner) || tag.getInt("version") != VERSION
				|| !tag.contains("dimension", Tag.TAG_STRING)) return null;
		int count = tag.getList("slots", Tag.TAG_COMPOUND).size();
		if (count > MAX_PENDING || tag.getList("rolls", Tag.TAG_COMPOUND).size() > count) return null;
		if (dimension.equals(tag.getString("dimension"))) return tag;
		// Preserve shared draw cursors and offer positions, but never claim a target from another dimension.
		CompoundTag transferred = tag.copy();
		transferred.putString("dimension", dimension);
		for (Tag row : transferred.getList("slots", Tag.TAG_COMPOUND)) ((CompoundTag) row).remove("map");
		return transferred;
	}

	private void restore(Villager villager, ServerLevel level, CompoundTag saved, UUID owner, int offerCount) {
		this.reset();
		this.tracked = false;
		CompoundTag tag = readReservations(saved, owner, level.dimension().location().toString());
		if (tag == null) {
			this.rejectSavedState(villager, "invalid version, villager identity, dimension or roll count");
			return;
		}
		ListTag rolls = tag.getList("rolls", Tag.TAG_COMPOUND);
		ListTag slots = tag.getList("slots", Tag.TAG_COMPOUND);
		long generation = tag.getLong("generation");
		long nextOrder = tag.getLong("next_order");
		long[] offerOrder = tag.getLongArray("offer_order");
		if (generation < 0L || nextOrder < 0L
				|| !tag.contains("offer_order", Tag.TAG_LONG_ARRAY) || offerOrder.length != offerCount) {
			this.rejectSavedState(villager, "invalid generation or offer order");
			return;
		}
		HashSet<Long> ids = new HashSet<>();
		for (long order : offerOrder) {
			if (order < 0L || order >= nextOrder || !ids.add(order)) {
				this.rejectSavedState(villager, "invalid order for an existing offer");
				return;
			}
		}
		List<Roll> restored = new ArrayList<>(rolls.size());
		for (int i = 0; i < rolls.size(); i++) {
			Roll roll = Roll.restore(rolls.getCompound(i), generation, villager);
			if (roll == null) {
				this.rejectSavedState(villager, "invalid remaining listing cursor");
				return;
			}
			restored.add(roll);
		}
		for (int i = 0; i < slots.size(); i++) {
			CompoundTag row = slots.getCompound(i);
			int rollIndex = row.getInt("roll");
			long order = row.getLong("order");
			int draw = row.getInt("draw");
			if (rollIndex < 0 || rollIndex >= restored.size() || order < 0L || order >= nextOrder || !ids.add(order)
					|| draw < 1 || draw > restored.get(rollIndex).draws) {
				this.rejectSavedState(villager, "invalid pending slot identity");
				return;
			}
			CartographerMap map = row.contains("map", Tag.TAG_COMPOUND) ? CartographerMap.restore(row.getCompound("map"), level) : null;
			if (map == null && row.contains("map")) {
				this.rejectSavedState(villager, "invalid saved map parameters or dimension");
				return;
			}
			this.pending.put(order, new Slot(order, draw, restored.get(rollIndex), map));
		}
		this.generation = generation;
		this.nextOrder = nextOrder;
		this.savedOrder = offerOrder;
		this.reorder = tag.getBoolean("reorder");
	}

	private void rejectSavedState(Villager villager, String reason) {
		this.reset();
		RTFCommon.LOGGER.warn("Discarding invalid cartographer trade reservations for {}: {}", villager.getUUID(), reason);
	}

	private void observe(MerchantOffers offers) {
		if (this.savedOrder != null) {
			int count = Math.min(this.savedOrder.length, offers.size());
			for (int i = 0; i < count; i++) this.offerOrder.put(offers.get(i), this.savedOrder[i]);
			this.savedOrder = null;
		}
		this.offerOrder.keySet().retainAll(offers);
		for (MerchantOffer offer : offers) this.offerOrder.computeIfAbsent(offer, unused -> this.nextOrder++);
	}

	private void orderOffers(MerchantOffers offers) {
		this.observe(offers);
		offers.sort(Comparator.comparingLong(this.offerOrder::get));
		this.reorder = false;
		if (this.pending.isEmpty()) this.offerOrder.clear();
	}

	private void publish(Villager villager, MerchantOffer offer, Slot slot, @Nullable CartographyWork work) {
		try (var timing = LocateTickAccounting.open((ServerLevel) villager.level(), "install-offer")) {
			this.installOffer(villager, offer, slot, work);
		}
	}

	private void installOffer(Villager villager, MerchantOffer offer, Slot slot, @Nullable CartographyWork work) {
		MerchantOffers offers = villager.getOffers();
		ServerPlayer player = villager.getTradingPlayer() instanceof ServerPlayer serverPlayer ? serverPlayer : null;
		MerchantMenu menu = player != null && player.containerMenu instanceof MerchantMenu merchantMenu ? merchantMenu : null;
		OpenMenu open = menu instanceof OpenMenu current && current.reterraforged$usesMerchant(villager) ? current : null;
		int selection = open == null ? -1 : open.reterraforged$merchantSelection();
		MerchantOffer selectedOffer = selection >= 0 && selection < offers.size() ? offers.get(selection) : null;
		if (open != null) {
			int reputation = villager.getPlayerReputation(player);
			if (reputation != 0) offer.addToSpecialPriceDiff(-Mth.floor((float) reputation * offer.getPriceMultiplier()));
			var hero = player.getEffect(MobEffects.HERO_OF_THE_VILLAGE);
			if (hero != null) {
				double discount = 0.3D + 0.0625D * hero.getAmplifier();
				offer.addToSpecialPriceDiff(-Math.max((int) Math.floor(discount * offer.getBaseCostA().getCount()), 1));
			}
		}
		if (this.reorder) this.orderOffers(offers);
		else this.observe(offers);
		int position = 0;
		while (position < offers.size() && this.offerOrder.get(offers.get(position)) < slot.order) position++;
		this.offerOrder.put(offer, slot.order);
		offers.add(position, offer);
		if (work != null) work.published();
		slot.complete(work);
		if (open != null && work != null) {
			open.reterraforged$updateMerchantResult(selectedOffer == null ? -1 : offers.indexOf(selectedOffer));
			this.queuedOffersMenu = menu;
			work.enqueue(this.syncOffersTask);
		}
		traceSlot(villager, "published", -1, slot.draw, position, slot.order);
	}

	private void syncOffers(ServerLevel level, CartographyWork work) {
		MerchantMenu menu = this.queuedOffersMenu;
		Villager owner = this.villager.get();
		if (menu == null || owner == null || owner.level() != level
				|| !(owner.getTradingPlayer() instanceof ServerPlayer player) || player.containerMenu != menu) {
			this.queuedOffersMenu = null;
			return;
		}
		if (!LocateTickAccounting.canWork(level)) {
			work.enqueue(this.syncOffersTask);
			return;
		}
		this.queuedOffersMenu = null;
		try (var timing = LocateTickAccounting.open(level, "sync-merchant-offers")) {
			player.sendMerchantOffers(menu.containerId, owner.getOffers(), owner.getVillagerData().getLevel(), owner.getVillagerXp(),
				owner.showProgressBar(), owner.canRestock());
		}
		this.queuedInventoryMenu = menu;
		work.enqueue(this.syncInventoryTask);
	}

	private void syncInventory(ServerLevel level, CartographyWork work) {
		MerchantMenu menu = this.queuedInventoryMenu;
		Villager owner = this.villager.get();
		if (menu == null || owner == null || owner.level() != level
				|| !(owner.getTradingPlayer() instanceof ServerPlayer player) || player.containerMenu != menu) {
			this.queuedInventoryMenu = null;
			return;
		}
		if (!LocateTickAccounting.canWork(level)) {
			work.enqueue(this.syncInventoryTask);
			return;
		}
		this.queuedInventoryMenu = null;
		try (var timing = LocateTickAccounting.open(level, "sync-merchant-inventory")) {
			menu.broadcastChanges();
		}
	}

	private static void traceSlot(Villager villager, String phase, int listing, int draw, int position, long order) {
		if (LocateTrace.ENABLED) {
			RTFCommon.LOGGER.info("RTF_CARTOGRAPHER_SLOT uuid={} gameTime={} phase={} listing={} draw={} position={} order={}",
				villager.getUUID(), villager.level().getGameTime(), phase, listing, draw, position, order);
		}
	}

	private static void delivered(Villager villager, ServerLevel level, CartographyWork work, BlockPos target, MerchantOffer offer) {
		LocateTickAccounting.recordMapWork(level, 0, 0, 1);
		work.paintPreview(MapItem.getSavedData(offer.getResult(), level));
		if (LocateTrace.ENABLED) {
			RTFCommon.LOGGER.info("RTF_CARTOGRAPHER_DELIVERY uuid={} gameTime={} x={} z={}",
				villager.getUUID(), level.getGameTime(), target.getX(), target.getZ());
		}
	}

	private static RandomCursor cursor(RandomSource random, Villager villager, Roll roll) {
		if (random instanceof RandomAccess access) return access.reterraforged$saveCartographerRandom();
		long seed = villager.getUUID().getLeastSignificantBits() ^ roll.origin.asLong() ^ ((long) roll.tier << 32) ^ roll.draws;
		return new RandomCursor(seed, false, 0.0D);
	}

	private static @Nullable ItemListing[] tierListings(Villager villager, int tier) {
		var experimental = villager.level().enabledFeatures().contains(FeatureFlags.TRADE_REBALANCE)
			? VillagerTrades.EXPERIMENTAL_TRADES.get(VillagerProfession.CARTOGRAPHER) : null;
		var trades = experimental != null ? experimental : VillagerTrades.TRADES.get(VillagerProfession.CARTOGRAPHER);
		return trades == null ? null : trades.get(tier);
	}

	private static Set<TagKey<Structure>> nextMapDestinations(Villager villager) {
		var data = villager.getVillagerData();
		ItemListing[] listings = tierListings(villager, data.getLevel() + 1);
		if (listings == null) return Set.of();
		Set<TagKey<Structure>> destinations = new LinkedHashSet<>();
		for (ItemListing listing : listings) {
			if (listing instanceof TypeSpecificListing specific) listing = specific.reterraforged$tradeForType(data.getType());
			if (listing instanceof MapListing map) destinations.add(map.reterraforged$mapDestination());
		}
		return destinations;
	}

	private static final class PrefetchInterest {
		final BlockPos origin;
		@Nullable Prefetch handle;

		PrefetchInterest(BlockPos origin) {
			this.origin = origin;
		}
	}

	public static final class Roll {
		private @Nullable Roll previous;
		private final long generation;
		private final int tier;
		private final BlockPos origin;
		private final @Nullable ItemListing[] listings;
		private final boolean rebind;
		private final List<Integer> remaining = new ArrayList<>();
		private @Nullable MerchantOffers offers;
		private RandomCursor cursor;
		private int draws;
		private int selectedListing;

		private Roll(@Nullable Roll previous, long generation, int tier, BlockPos origin, @Nullable ItemListing[] listings,
				boolean rebind, @Nullable MerchantOffers offers) {
			this.previous = previous;
			this.generation = generation;
			this.tier = tier;
			this.origin = origin;
			this.listings = listings;
			this.rebind = rebind;
			this.offers = offers;
		}

		private CompoundTag save() {
			CompoundTag tag = new CompoundTag();
			tag.putInt("tier", this.tier);
			tag.putLong("origin", this.origin.asLong());
			tag.putInt("draws", this.draws);
			tag.putBoolean("rebind", this.rebind);
			tag.putInt("listings", this.listings == null ? 0 : this.listings.length);
			tag.putInt("signature", signature(this.listings));
			tag.putIntArray("remaining", this.remaining.stream().mapToInt(Integer::intValue).toArray());
			tag.putLong("seed", this.cursor.seed());
			tag.putBoolean("has_gaussian", this.cursor.hasGaussian());
			tag.putDouble("gaussian", this.cursor.gaussian());
			return tag;
		}

		private static @Nullable Roll restore(CompoundTag tag, long generation, Villager villager) {
			int tier = tag.getInt("tier");
			int listingCount = tag.getInt("listings");
			int draws = tag.getInt("draws");
			int[] remaining = tag.getIntArray("remaining");
			if (tier < 1 || tier > villager.getVillagerData().getLevel() || listingCount < 0 || listingCount > MAX_SAVED_LISTINGS
					|| draws < 1 || draws > MAX_SAVED_LISTINGS || remaining.length > listingCount || !tag.contains("seed", Tag.TAG_LONG)
					|| !tag.contains("origin", Tag.TAG_LONG) || !Double.isFinite(tag.getDouble("gaussian"))) return null;
			ItemListing[] current = tag.getBoolean("rebind") ? tierListings(villager, tier) : null;
			if (current != null && (current.length != listingCount || signature(current) != tag.getInt("signature"))) current = null;
			Roll roll = new Roll(null, generation, tier, BlockPos.of(tag.getLong("origin")), current, current != null, null);
			roll.cursor = new RandomCursor(tag.getLong("seed"), tag.getBoolean("has_gaussian"), tag.getDouble("gaussian"));
			roll.draws = draws;
			int previous = -1;
			for (int index : remaining) {
				if (index <= previous || index >= listingCount) return null;
				if (current != null) roll.remaining.add(index);
				previous = index;
			}
			return roll;
		}

		private static int signature(@Nullable ItemListing[] listings) {
			if (listings == null) return 0;
			int hash = 1;
			for (ItemListing listing : listings) hash = 31 * hash + listing.getClass().getName().hashCode();
			return hash;
		}
	}

	public final class Draw {
		private final @Nullable Draw previous;
		private final Roll roll;
		private final RandomSource random;
		private final boolean resumed;
		private @Nullable CartographerMap map;
		private @Nullable Request request;
		private @Nullable CartographyWork work;
		private @Nullable StructureLocateService service;
		private @Nullable BlockPos target;
		private @Nullable Slot slot;

		private Draw(@Nullable Draw previous, Roll roll, RandomSource random, boolean resumed) {
			this.previous = previous;
			this.roll = roll;
			this.random = random;
			this.resumed = resumed;
		}

		public BlockPos origin(BlockPos actual, Villager villager) {
			return this.resumed ? this.roll.origin.offset(actual.subtract(villager.blockPosition())) : actual;
		}

		public @Nullable BlockPos locate(CartographerMap map, ServerLevel level, CartographyWork work) {
			if (this.map != null) return null;
			this.map = map;
			this.work = work;
			this.service = work.service();
			if (!CartographerTradeState.this.tracked || !LocateTickAccounting.canWork(level)) return null;
			this.request = this.service.request(map.query(), this::signal);
			Status status = this.service.peek(this.request).status();
			if (LocateTickAccounting.canWork(level) && (status == Status.EXHAUSTED || status == Status.FOUND && work.canPublish(level))) {
				Claim result = this.service.claim(this.request);
				if (result.status() == Status.FOUND) {
					this.target = result.target().position();
					if (!this.resumed) work.published();
					this.map = null;
					return this.target;
				}
				if (result.status() == Status.EXHAUSTED) this.map = null;
			}
			return null;
		}

		public boolean hasTarget() {
			return this.target != null;
		}

		private void finishOffer(Villager villager, MerchantOffer offer) {
			if (this.target != null && villager.level() instanceof ServerLevel level) {
				delivered(villager, level, this.work, this.target, offer);
			}
		}

		private void signal() {
			if (this.slot != null && this.work != null && CartographerTradeState.this.tracked) this.work.enqueue(this.slot);
		}

		private void cancel() {
			if (this.request != null) this.service.cancel(this.request);
		}
	}

	private final class Slot implements CartographyWork.PendingOffer {
		private final long order;
		private final int draw;
		private final Roll roll;
		private @Nullable CartographerMap map;
		private @Nullable Request request;
		private @Nullable StructureLocateService service;
		private @Nullable CartographyWork work;

		private Slot(long order, int draw, Roll roll, @Nullable CartographerMap map) {
			this.order = order;
			this.draw = draw;
			this.roll = roll;
			this.map = map;
		}

		private void take(Draw draw) {
			this.request = draw.request;
			this.service = draw.service;
			this.work = draw.work;
			draw.slot = this;
			draw.signal();
		}

		private void cancel() {
			if (this.work != null) this.work.dequeue(this);
			if (this.request != null) this.service.cancel(this.request);
			this.request = null;
			this.service = null;
			this.work = null;
		}

		private void enterFallback() {
			this.cancel();
			this.map = null;
		}

		@Override
		public void advance(ServerLevel level, CartographyWork work) {
			Villager villager = CartographerTradeState.this.villager.get();
			if (villager != null) this.advance(villager, level, work, true);
		}

		private void advance(Villager villager, ServerLevel level, CartographyWork work, boolean allowFallback) {
			if (!CartographerTradeState.this.tracked || CartographerTradeState.this.pending.get(this.order) != this
					|| this.roll.generation != CartographerTradeState.this.generation || villager.level() != level
					|| !villager.isAlive() || !isCartographer(villager)) return;
			if (!LocateTickAccounting.canWork(level) || !work.canPublish(level)) {
				work.enqueue(this);
				return;
			}
			if (this.map == null) {
				if (allowFallback) this.fallback(villager, work);
				else work.enqueue(this);
				return;
			}
			var icon = this.map.icon(level);
			if (icon == null) {
				this.enterFallback();
				work.enqueue(this);
				return;
			}
			if (this.service != work.service()) this.cancel();
			if (this.request == null) {
				if (!LocateTickAccounting.canWork(level)) {
					work.enqueue(this);
					return;
				}
				this.work = work;
				this.service = work.service();
				this.request = this.service.request(this.map.query(), () -> {
					if (CartographerTradeState.this.tracked) work.enqueue(this);
				});
			}
			Claim result = this.service.peek(this.request);
			if (result.status() == Status.PENDING) return;
			if (!LocateTickAccounting.canWork(level)) {
				work.enqueue(this);
				return;
			}
			if (result.status() != Status.CANCELLED) result = this.service.claim(this.request);
			switch (result.status()) {
				case PENDING -> work.enqueue(this);
				case CANCELLED -> {
					this.cancel();
					work.enqueue(this);
				}
				case EXHAUSTED -> {
					this.enterFallback();
					work.enqueue(this);
				}
				case FOUND -> {
					BlockPos target = result.target().position();
					MerchantOffer offer = this.map.create(level, target, icon);
					CartographerTradeState.this.publish(villager, offer, this, work);
					delivered(villager, level, work, target, offer);
				}
			}
		}

		private void fallback(Villager villager, @Nullable CartographyWork work) {
			if (this.roll.listings == null || this.roll.remaining.isEmpty()) {
				this.complete(work);
				return;
			}
			for (Slot other : CartographerTradeState.this.pending.values()) {
				if (other.roll == this.roll && other.order < this.order) return;
			}
			RandomSource random = this.roll.cursor.resume();
			int next = this.roll.remaining.remove(random.nextInt(this.roll.remaining.size()));
			this.roll.draws++;
			Draw draw = CartographerTradeState.this.beginDraw(this.roll, random, true);
			MerchantOffer offer;
			try {
				offer = this.roll.listings[next].getOffer(villager, random);
			} catch (RuntimeException | Error failure) {
				draw.cancel();
				throw failure;
			} finally {
				CartographerTradeState.this.drawing = draw.previous;
				this.roll.cursor = cursor(random, villager, this.roll);
			}
			if (offer != null) {
				draw.cancel();
				CartographerTradeState.this.publish(villager, offer, this, work);
				draw.finishOffer(villager, offer);
			} else if (draw.map != null) {
				this.map = draw.map;
				this.take(draw);
			} else {
				draw.cancel();
				if (work != null) work.enqueue(this);
			}
		}

		private void complete(@Nullable CartographyWork work) {
			this.cancel();
			CartographerTradeState.this.pending.remove(this.order);
			if (CartographerTradeState.this.pending.isEmpty() && !CartographerTradeState.this.reorder) {
				CartographerTradeState.this.offerOrder.clear();
			}
			if (work == null) return;
			for (Slot other : CartographerTradeState.this.pending.values()) {
				if (other.roll == this.roll && other.map == null) work.enqueue(other);
			}
		}
	}
}
