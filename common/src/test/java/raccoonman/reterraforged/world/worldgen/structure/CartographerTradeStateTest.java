package raccoonman.reterraforged.world.worldgen.structure;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.structure.StructureProbeRoutingTest.allocate;
import static raccoonman.reterraforged.world.worldgen.structure.StructureProbeRoutingTest.set;

import java.util.Arrays;
import java.util.UUID;
import java.util.function.Predicate;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerData;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.npc.VillagerTrades;
import net.minecraft.world.entity.npc.VillagerType;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.Level;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocateService;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocateService.Query;

class CartographerTradeStateTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void dimensionTransferDrawsTheRemainingListingOnceAtTheReservedPosition() throws Exception {
		TestVillager villager = villager(Level.NETHER);
		var later = new MerchantOffer(new ItemCost(Items.EMERALD, 1), new ItemStack(Items.PAPER), 2, 1, 0.05F);
		villager.getOffers().add(later);
		var saved = reservations(villager.getUUID(), true);
		var state = new CartographerTradeState(villager);
		state.load(villager, villager.world, saved);
		state.loaded(villager, villager.world);
		state.continueFallback(villager);
		assertEquals(2, villager.getOffers().size());
		assertTrue(villager.getOffers().getFirst().getBaseCostA().is(Items.COMPASS));
		assertSame(later, villager.getOffers().getLast());
		assertNull(state.zombify(villager, UUID.randomUUID()));
		assertTrue(slot(saved.getCompound(CartographerTradeState.SAVE_KEY)).contains("map"));
	}

	@Test
	void sameDimensionLoadWithoutServiceDrainsSharedAndLaterRollsInOrder() throws Exception {
		TestVillager villager = villager(Level.OVERWORLD);
		var existing = new MerchantOffer(new ItemCost(Items.EMERALD, 1), new ItemStack(Items.PAPER), 2, 1, 0.05F);
		villager.getOffers().add(existing);
		var saved = reservations(villager.getUUID(), true);
		var tag = saved.getCompound(CartographerTradeState.SAVE_KEY);
		var slots = tag.getList("slots", Tag.TAG_COMPOUND);
		var rolls = tag.getList("rolls", Tag.TAG_COMPOUND);
		var shared = slot(tag).copy();
		shared.putLong("order", 2);
		shared.putInt("draw", 2);
		slots.add(shared);
		var later = slot(tag).copy();
		later.putLong("order", 3);
		later.putInt("roll", 1);
		slots.add(later);
		rolls.add(rolls.getCompound(0).copy());
		tag.putLong("next_order", 4);

		var state = new CartographerTradeState(villager);
		state.load(villager, villager.world, saved);
		state.loaded(villager, villager.world);
		assertEquals(2, villager.getOffers().size());
		assertTrue(villager.getOffers().getFirst().getBaseCostA().is(Items.COMPASS));
		assertSame(existing, villager.getOffers().getLast());
		var pending = state.zombify(villager, UUID.randomUUID());
		assertNotNull(pending);
		var remaining = pending.getList("slots", Tag.TAG_COMPOUND);
		assertEquals(2, remaining.size());
		assertFalse(remaining.getCompound(0).contains("map"));
		assertFalse(remaining.getCompound(1).contains("map"));
		var cursors = pending.getList("rolls", Tag.TAG_COMPOUND);
		assertEquals(0, cursors.getCompound(0).getIntArray("remaining").length);
		assertEquals(rolls.getCompound(1), cursors.getCompound(1));
		assertTrue(slot(tag).contains("map"));

		state.continueFallback(villager);
		assertEquals(2, villager.getOffers().size());
		state.continueFallback(villager);
		state.continueFallback(villager);
		assertEquals(3, villager.getOffers().size());
		assertSame(existing, villager.getOffers().get(1));
		assertTrue(villager.getOffers().getLast().getBaseCostA().is(Items.COMPASS));
		assertNull(state.zombify(villager, UUID.randomUUID()));
	}

	@Test
	void sameDimensionReloadFallsBackOnlyAfterServiceDisappears() throws Exception {
		TestVillager villager = villager(Level.OVERWORLD);
		var service = new PendingService();
		villager.world.service = service;
		var state = new CartographerTradeState(villager);
		state.load(villager, villager.world, reservations(villager.getUUID(), false));
		state.loaded(villager, villager.world);
		state.continueFallback(villager);
		assertEquals(new Query(StructureTags.ON_WOODLAND_EXPLORER_MAPS, BlockPos.ZERO, 100, true), service.query);
		assertTrue(villager.getOffers().isEmpty());

		state.unloaded();
		assertTrue(service.cancelled);
		villager.world.service = null;
		state.loaded(villager, villager.world);
		state.continueFallback(villager);
		assertEquals(1, villager.getOffers().size());
		assertTrue(villager.getOffers().getFirst().getBaseCostA().is(Items.COMPASS));
		assertNull(state.zombify(villager, UUID.randomUUID()));
	}

	@Test
	void sameDimensionCureWithoutServiceUsesTheRemainingDrawOnce() throws Exception {
		TestVillager cured = villager(Level.OVERWORLD);
		UUID zombie = UUID.randomUUID();
		var saved = reservations(zombie, false).getCompound(CartographerTradeState.SAVE_KEY);
		var state = new CartographerTradeState(cured);
		state.cure(cured, cured.world, saved, zombie, 0);
		state.continueFallback(cured);
		assertEquals(1, cured.getOffers().size());
		assertTrue(cured.getOffers().getFirst().getBaseCostA().is(Items.COMPASS));
		assertNull(state.zombify(cured, UUID.randomUUID()));
		assertTrue(slot(saved).contains("map"));
	}

	@Test
	void zombieSaveAndCureCarryAnEmptyOfferListAndRebindBothIdentities() throws Exception {
		TestVillager source = villager(Level.OVERWORLD);
		var state = new CartographerTradeState(source);
		state.load(source, source.world, reservations(source.getUUID(), false));
		UUID zombie = UUID.randomUUID();
		CompoundTag saved = state.zombify(source, zombie);
		assertNotNull(saved);
		state.reset();
		String dimension = Level.OVERWORLD.location().toString();
		assertNull(CartographerTradeState.readReservations(saved, source.getUUID(), dimension));
		var reloaded = CartographerTradeState.readReservations(saved.copy(), zombie, dimension);
		assertNotNull(reloaded);
		assertTrue(slot(reloaded).contains("map"));

		TestVillager cured = villager(Level.OVERWORLD);
		cured.world.service = new PendingService();
		var after = new CartographerTradeState(cured);
		after.cure(cured, cured.world, reloaded, zombie, 0);
		assertEquals(new Query(StructureTags.ON_WOODLAND_EXPLORER_MAPS, BlockPos.ZERO, 100, true), cured.world.service.query);
		var output = new CompoundTag();
		output.put("Offers", new CompoundTag());
		after.save(cured, output);
		var tag = output.getCompound(CartographerTradeState.SAVE_KEY);
		assertEquals(cured.getUUID(), tag.getUUID("owner"));
		assertEquals(slot(saved), slot(tag));
		assertEquals(saved.get("rolls"), tag.get("rolls"));
		assertTrue(cured.getOffers().isEmpty());
	}

	@Test
	void zombieChangingDimensionsCannotReviveAnOldQueryOnReturn() throws Exception {
		TestVillager villager = villager(Level.OVERWORLD);
		UUID zombie = UUID.randomUUID();
		var saved = reservations(zombie, false).getCompound(CartographerTradeState.SAVE_KEY);
		var moved = CartographerTradeState.readReservations(saved, zombie, Level.NETHER.location().toString());
		assertFalse(slot(moved).contains("map"));
		var state = new CartographerTradeState(villager);
		state.cure(villager, villager.world, moved, zombie, 0);
		assertEquals(1, villager.getOffers().size());
		assertTrue(villager.getOffers().getFirst().getBaseCostA().is(Items.COMPASS));
	}

	private static CompoundTag slot(CompoundTag tag) {
		return tag.getList("slots", Tag.TAG_COMPOUND).getCompound(0);
	}

	private static CompoundTag reservations(UUID owner, boolean laterOffer) {
		var entity = new CompoundTag();
		var recipes = new ListTag();
		if (laterOffer) recipes.add(new CompoundTag());
		var offers = new CompoundTag();
		offers.put("Recipes", recipes);
		entity.put("Offers", offers);
		var tag = new CompoundTag();
		entity.put(CartographerTradeState.SAVE_KEY, tag);
		tag.putInt("version", 1);
		tag.putUUID("owner", owner);
		tag.putString("dimension", Level.OVERWORLD.location().toString());
		tag.putLong("generation", 5);
		tag.putLong("next_order", laterOffer ? 2 : 1);
		tag.putLongArray("offer_order", laterOffer ? new long[] { 1 } : new long[0]);

		var listings = VillagerTrades.TRADES.get(VillagerProfession.CARTOGRAPHER).get(3);
		var roll = new CompoundTag();
		roll.putInt("tier", 3);
		roll.putLong("origin", BlockPos.ZERO.asLong());
		roll.putInt("draws", 2);
		roll.putBoolean("rebind", true);
		roll.putInt("listings", listings.length);
		roll.putInt("signature", Arrays.hashCode(Arrays.stream(listings).map(item -> item.getClass().getName()).toArray()));
		roll.putIntArray("remaining", new int[] { 0 });
		roll.putLong("seed", 93L);
		roll.putBoolean("has_gaussian", false);
		roll.putDouble("gaussian", 0.0);
		var rolls = new ListTag();
		rolls.add(roll);
		tag.put("rolls", rolls);

		var row = new CompoundTag();
		row.putLong("order", 0);
		row.putInt("draw", 1);
		row.putInt("roll", 0);
		row.put("map", new CartographerMap(new Query(StructureTags.ON_WOODLAND_EXPLORER_MAPS, BlockPos.ZERO, 100, true),
			Level.OVERWORLD.location(), 14, "filled_map.mansion", ResourceLocation.withDefaultNamespace("mansion"), 12, 10).save());
		var slots = new ListTag();
		slots.add(row);
		tag.put("slots", slots);
		return entity;
	}

	private static TestVillager villager(ResourceKey<Level> dimension) throws Exception {
		var world = allocate(TestLevel.class);
		world.work = new CartographyWork();
		set(Level.class, world, "dimension", dimension);
		set(ServerLevel.class, world, "server", allocate(DedicatedServer.class));
		var villager = allocate(TestVillager.class);
		world.owner = villager;
		villager.world = world;
		villager.setUUID(UUID.randomUUID());
		villager.setOffers(new MerchantOffers());
		return villager;
	}

	private static final class PendingService implements StructureLocateService {
		Query query;
		boolean cancelled;

		@Override public void warm(Query query, int desired) { }
		@Override public void drainCompleted() { }
		@Override public void cancel(Request request) { this.cancelled = true; }
		@Override public Claim peek(Request request) { return new Claim(Status.PENDING, null); }
		@Override public Claim claim(Request request, Predicate<Target> accept) { throw new AssertionError("Pending query claimed"); }

		@Override
		public Request request(Query query, Runnable notification) {
			this.query = query;
			return new Request() { };
		}
	}

	private static final class TestLevel extends ServerLevel implements StructureLocateService.Host, CartographerMap.LevelHost {
		TestVillager owner;
		PendingService service;
		CartographyWork work;
		private TestLevel() { super(null, null, null, null, null, null, null, false, 0L, null, false, null); }
		@Override public Entity getEntity(UUID id) { return this.owner; }
		@Override public FeatureFlagSet enabledFeatures() { return FeatureFlagSet.of(); }
		@Override public long getGameTime() { return 0L; }
		@Override public RegistryAccess registryAccess() { return RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY); }
		@Override public StructureLocateService reterraforged$structureLocateService() { return this.service; }
		@Override public CartographyWork reterraforged$cartographyWork() { return this.work; }
	}

	private static final class TestVillager extends Villager {
		TestLevel world;
		private TestVillager() { super(null, null); }
		@Override public Level level() { return this.world; }
		@Override public boolean isAlive() { return true; }
		@Override public VillagerData getVillagerData() { return new VillagerData(VillagerType.PLAINS, VillagerProfession.CARTOGRAPHER, 3); }
	}
}
