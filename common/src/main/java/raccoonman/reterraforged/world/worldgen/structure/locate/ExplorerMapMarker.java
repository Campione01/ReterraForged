package raccoonman.reterraforged.world.worldgen.structure.locate;

import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.saveddata.maps.MapId;

public final class ExplorerMapMarker {
	static final String KEY = "reterraforged:locating";

	private ExplorerMapMarker() { }

	public static boolean isPending(ItemStack stack) {
		return stack.is(Items.FILLED_MAP) && stack.has(DataComponents.MAP_ID)
			&& stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).contains(KEY);
	}

	static void mark(ItemStack stack, MapId id) {
		stack.set(DataComponents.MAP_ID, id);
		CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putBoolean(KEY, true));
	}

	static void clear(ItemStack stack) {
		CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.remove(KEY));
	}
}
