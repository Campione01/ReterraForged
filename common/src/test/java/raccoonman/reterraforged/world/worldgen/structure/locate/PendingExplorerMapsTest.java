package raccoonman.reterraforged.world.worldgen.structure.locate;

import static org.junit.jupiter.api.Assertions.*;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.tags.StructureTags;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundMapItemDataPacket;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.MapDecorations;
import net.minecraft.world.item.component.MapItemColor;
import net.minecraft.world.item.component.MapPostProcessing;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.MapCloningRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.saveddata.maps.MapDecorationTypes;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PendingExplorerMapsTest {
	private static final MapId ID = new MapId(71);
	private static final BlockPos TARGET = new BlockPos(414, 36, -216);

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void copiesAndReloadedStacksResolveWithTheOriginalId() {
		var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
		var pending = PendingExplorerMaps.pendingStack(ID);
		var name = Component.literal("A downstream loot name");
		var color = new MapItemColor(0x173245);
		pending.set(DataComponents.CUSTOM_NAME, name);
		pending.set(DataComponents.MAP_COLOR, color);
		assertTrue(ExplorerMapMarker.isPending(pending));
		assertTrue(pending.getOrDefault(DataComponents.MAP_DECORATIONS, MapDecorations.EMPTY).decorations().isEmpty());

		var recipe = new MapCloningRecipe(CraftingBookCategory.MISC);
		var clone = recipe.assemble(CraftingInput.of(2, 1, java.util.List.of(pending, new ItemStack(Items.MAP))), registries);
		assertEquals(2, clone.getCount());
		var reloaded = ItemStack.parse(registries, clone.save(registries)).orElseThrow();
		for (var copy : java.util.List.of(pending, clone, reloaded)) {
			var resolved = PendingExplorerMaps.finishStack(copy, TARGET, MapDecorationTypes.RED_X);
			assertEquals(ID, resolved.get(DataComponents.MAP_ID));
			assertEquals(name, resolved.get(DataComponents.CUSTOM_NAME));
			assertEquals(color, resolved.get(DataComponents.MAP_COLOR));
			assertEquals(copy.getCount(), resolved.getCount());
			assertFalse(ExplorerMapMarker.isPending(resolved));
			var target = resolved.get(DataComponents.MAP_DECORATIONS).decorations().get("+");
			assertEquals(TARGET.getX(), target.x());
			assertEquals(TARGET.getZ(), target.z());
		}
	}

	@Test
	void worldLedgerReloadRetainsTheExactPendingQueryAndOriginalMap() {
		var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
		var maps = new PendingExplorerMaps();
		var original = new ItemStack(Items.MAP, 3);
		original.set(DataComponents.CUSTOM_NAME, Component.literal("Original"));
		var query = new StructureLocateService.Query(StructureTags.ON_TREASURE_MAPS, new BlockPos(-31, 73, 87), 123, true);
		maps.rememberSearch(ID, Level.NETHER, query, (byte) 2, MapDecorationTypes.RED_X, original);
		var saved = maps.save(new CompoundTag(), registries);
		assertEquals(saved, PendingExplorerMaps.load(saved, registries).save(new CompoundTag(), registries));
	}

	@Test
	void exhaustedInputClearsLockAndScaleWithoutSpendingMaterial() {
		for (var operation : MapPostProcessing.values()) {
			var inputs = new SimpleContainer(2);
			var input = new Slot(inputs, 0, 0, 0);
			var output = new Slot(new ResultContainer(), 2, 0, 0);
			var material = operation == MapPostProcessing.LOCK ? Items.GLASS_PANE : Items.PAPER;
			input.set(PendingExplorerMaps.pendingStack(ID));
			inputs.setItem(1, new ItemStack(material));
			var stale = input.getItem().copy();
			stale.set(DataComponents.MAP_POST_PROCESSING, operation);
			output.set(stale);
			var blank = PendingExplorerMaps.restore(input.getItem(), new ItemStack(Items.MAP));
			PendingExplorerMaps.replaceInput(input, output, blank);
			assertTrue(output.getItem().isEmpty());
			assertTrue(input.getItem().is(Items.MAP));
			assertTrue(inputs.getItem(1).is(material));
			assertEquals(1, inputs.getItem(1).getCount());
		}
	}

	@Test
	void compactedLegacyResultsStillResolveStoredCopiesAndDerivedParents() {
		var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
		var maps = new PendingExplorerMaps();
		var query = new StructureLocateService.Query(StructureTags.ON_TREASURE_MAPS, TARGET, 50, false);
		maps.rememberSearch(ID, Level.OVERWORLD, query, (byte) 1, MapDecorationTypes.RED_X, new ItemStack(Items.MAP, 3));
		var saved = maps.save(new CompoundTag(), registries);
		saved.putInt("Version", 1);
		saved.remove("Results");
		var entries = saved.getList("Maps", Tag.TAG_COMPOUND);
		var failed = entries.getCompound(0);
		failed.putString("State", "EXHAUSTED");
		var found = failed.copy();
		found.putInt("Id", 72);
		found.putString("State", "FOUND");
		found.putLong("Target", TARGET.asLong());
		entries.add(found);
		var child = found.copy();
		child.putInt("Id", 73);
		child.putString("State", "DERIVE");
		child.putString("Operation", "LOCK");
		child.putInt("Parent", 72);
		entries.add(child);

		var migrated = PendingExplorerMaps.load(saved, registries);
		assertTrue(migrated.isDirty());
		var compact = migrated.save(new CompoundTag(), registries);
		var work = compact.getList("Maps", Tag.TAG_COMPOUND);
		assertEquals(1, work.size());
		assertEquals(72, work.getCompound(0).getInt("Parent"));
		assertEquals(2, compact.getList("Results", Tag.TAG_COMPOUND).size());
		var loaded = PendingExplorerMaps.load(compact, registries);
		var pending = PendingExplorerMaps.pendingStack(new MapId(73));
		assertSame(pending, loaded.resolveStack(pending, null));
		for (int copy = 0; copy < 2; copy++) {
			var blank = loaded.resolveStack(PendingExplorerMaps.pendingStack(ID), null);
			assertTrue(blank.is(Items.MAP));
			assertEquals(3, blank.getCount());
			var stack = PendingExplorerMaps.pendingStack(new MapId(72));
			var item = loaded.resolveStack(ItemStack.parse(registries, stack.save(registries)).orElseThrow(), null);
			assertFalse(ExplorerMapMarker.isPending(item));
			assertEquals(new MapId(72), item.get(DataComponents.MAP_ID));
			var icon = item.get(DataComponents.MAP_DECORATIONS).decorations().get("+");
			assertEquals(TARGET.getX(), icon.x());
			assertEquals(TARGET.getZ(), icon.z());
			assertEquals(MapDecorationTypes.RED_X, icon.type());
		}
	}

	@Test
	void exhaustionRestoresTheOriginalItemAndDownstreamComponents() {
		var original = new ItemStack(Items.MAP, 3);
		original.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
		var pending = PendingExplorerMaps.pendingStack(ID);
		var downstream = Component.literal("Loot assigned this name");
		pending.set(DataComponents.CUSTOM_NAME, downstream);
		var restored = PendingExplorerMaps.restore(pending, original);
		assertTrue(restored.is(Items.MAP));
		assertEquals(3, restored.getCount());
		assertEquals(downstream, restored.get(DataComponents.CUSTOM_NAME));
		assertTrue(restored.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE));
		assertFalse(restored.has(DataComponents.MAP_ID));
		assertFalse(ExplorerMapMarker.isPending(restored));
	}

	@Test
	void deferredLockAndScaleUseTheVanillaDataOperations() {
		var source = MapItemSavedData.createFresh(TARGET.getX(), TARGET.getZ(), (byte) 1, true, true, Level.OVERWORLD);
		source.setColor(40, 30, (byte) 77);
		var locked = PendingExplorerMaps.applyOperation(source, MapPostProcessing.LOCK);
		assertTrue(locked.locked);
		assertEquals(source.centerX, locked.centerX);
		assertEquals(77, locked.colors[30 * 128 + 40]);
		var scaled = PendingExplorerMaps.applyOperation(source, MapPostProcessing.SCALE);
		assertFalse(scaled.locked);
		assertEquals(2, scaled.scale);
		assertEquals(0, scaled.colors[30 * 128 + 40]);
	}

	@Test
	void vanillaPacketUpdatesThePreviouslyBlankClientMap() {
		var server = MapItemSavedData.createFresh(TARGET.getX(), TARGET.getZ(), (byte) 1, true, true, Level.OVERWORLD);
		var client = MapItemSavedData.createForClient(server.scale, server.locked, Level.OVERWORLD);
		int index = 10 * 128 + 8;
		byte painted = MapColor.COLOR_ORANGE.getPackedId(MapColor.Brightness.NORMAL);
		server.updateColor(8, 10, painted);
		var icons = java.util.List.of(new net.minecraft.world.level.saveddata.maps.MapDecoration(
			MapDecorationTypes.RED_X, (byte) 6, (byte) 7, (byte) 8, java.util.Optional.empty()));
		var packet = new ClientboundMapItemDataPacket(ID, server.scale, server.locked, icons,
			new MapItemSavedData.MapPatch(0, 0, 128, 128, server.colors));
		packet.applyToMap(client);
		assertEquals(painted, client.colors[index]);
		assertEquals(MapDecorationTypes.RED_X, client.getDecorations().iterator().next().type());
	}
}
