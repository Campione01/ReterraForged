package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverGrowth;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SandBand;

/** A borrowed bed has four places and three grain bits. Only dry banks need the other five growth marks. */
public final class WetBed {
	private static final int WET_GROWTH = RiverGrowth.BELT | RiverGrowth.ROCKS | RiverGrowth.GORGE;
	private static final int BED = 0xff ^ WET_GROWTH;
	private static final int KIND_SHIFT = 5;
	private static final int KIND = 7 << KIND_SHIFT;
	// Code 5 is a borrowed wadi bed on water. Dry guest banks have no bed donor.
	private static final int LOCAL_SOIL = 5;

	private WetBed() {}

	/** High three bits hold the local bed (0), a wet donor (1–5), or a dry bank decision (6–7). */
	public static void apply(Cell cell, long layers, boolean channel) {
		cell.fluvialReach = (short) layers;
		cell.fluvialGrowth = (byte) (layers >>> 16);
		cell.fluvialFlags &= ~KIND;
		int bed = (int) (layers >>> 32);
		if (!channel) {
			if (bed == SandBand.SOIL || bed == SandBand.BEACH) cell.fluvialFlags |= bed << KIND_SHIFT;
			return;
		}
		if (bed == 0) return;
		int kind = switch (bed & ~63) {
			case RiverDeposit.KARST -> 2;
			case RiverDeposit.SWAMP -> 3;
			case RiverDeposit.DESERT -> 4;
			case RiverDeposit.DESERT | RiverDeposit.DRY -> 5;
			default -> 1;
		};
		cell.fluvialFlags |= kind << KIND_SHIFT;
		// BedBoundary uses places BED through STEP (1..4), followed by the three low bits of grain.
		cell.fluvialGrowth |= Integer.expand((bed & 63) - 8, BED);
	}

	public static short cover(Cell cell) {
		int kind = (cell.fluvialFlags & KIND) >>> KIND_SHIFT;
		if (kind == 0 || kind >= SandBand.SOIL || local(cell)) return 0;
		int marks = switch (kind) {
			case 2 -> RiverDeposit.KARST;
			case 3 -> RiverDeposit.SWAMP;
			case 4 -> RiverDeposit.DESERT;
			case 5 -> RiverDeposit.DESERT | RiverDeposit.DRY;
			default -> 0;
		};
		return (short) (marks | (8 + Integer.compress(cell.fluvialGrowth, BED)));
	}

	public static int bank(Cell cell) {
		int kind = (cell.fluvialFlags & KIND) >>> KIND_SHIFT;
		if (local(cell)) return SandBand.SOIL;
		return kind >= SandBand.SOIL ? kind : 0;
	}

	static boolean local(Cell cell) {
		return (cell.fluvialFlags & KIND) == LOCAL_SOIL << KIND_SHIFT && RiverDeposit.guest(cell.fluvialReach) && !RiverCover.wet(cell);
	}

	static void localSoil(Cell cell) {
		cell.fluvialFlags = (byte) ((cell.fluvialFlags & ~KIND) | LOCAL_SOIL << KIND_SHIFT);
	}

	static void keepSoil(Cell cell) {
		cell.fluvialFlags = (byte) ((cell.fluvialFlags & ~KIND) | SandBand.SOIL << KIND_SHIFT);
	}

	public static byte growth(Cell cell) {
		int kind = (cell.fluvialFlags & KIND) >>> KIND_SHIFT;
		return kind == 0 || kind >= SandBand.SOIL || local(cell) ? cell.fluvialGrowth : (byte) (cell.fluvialGrowth & WET_GROWTH);
	}
}
