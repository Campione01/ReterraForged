package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

/** Compact lists survive through both packs. No reader consults a solve switch. */
final class LeveeMarks {
    final BitSet wet;
    final BitSet low, high;
    final long bytes;

    LeveeMarks(int size, boolean quick) {
        wet = new BitSet(size);
        low = quick ? new BitSet(size) : null;
        high = quick ? new BitSet(size) : null;
        bytes = bytes(size, quick);
    }

    static long bytes(int n, boolean quick) {
        return 64 + (quick ? 3 : 1) * (32 + AdaptiveLeaves.arrayBytes(8L * ((n + 63L) >>> 6)));
    }

    void terrace(int key, int level) {
        (level == 1 ? low : high).set(key);
    }

    byte[] details(byte[] flags, byte[] details) {
        if (wet.isEmpty() && low.isEmpty() && high.isEmpty()) return details;
        if (details == null) details = new byte[flags.length];
        for (int i = wet.nextSetBit(0); i >= 0; i = wet.nextSetBit(i + 1)) {
            if ((flags[i] & StoredForm.FLOODPLAIN) != 0) details[i] |= StoredForm.CORRIDOR;
        }
        for (int i = low.nextSetBit(0); i >= 0; i = low.nextSetBit(i + 1)) details[i] |= 1;
        for (int i = high.nextSetBit(0); i >= 0; i = high.nextSetBit(i + 1)) details[i] |= 2;
        return details;
    }
}
