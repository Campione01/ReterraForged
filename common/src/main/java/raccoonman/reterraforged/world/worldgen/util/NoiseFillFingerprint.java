package raccoonman.reterraforged.world.worldgen.util;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import raccoonman.reterraforged.RTFCommon;

/** Opt-in parity probe for identical mod/registry sets. Exclude these runs from performance comparisons. */
public final class NoiseFillFingerprint {
    public static final boolean ENABLED = Boolean.getBoolean("rtf.worldgen.verifyNoise");
    private NoiseFillFingerprint() {}

    public static void log(ChunkAccess chunk, boolean batch) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            ByteBuffer section = ByteBuffer.allocate(4096 * Integer.BYTES);
            for (var part : chunk.getSections()) {
                section.clear();
                for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    section.putInt(Block.getId(part.getBlockState(x, y, z)));
                }
                digest.update(section.array());
            }
            for (var type : new Heightmap.Types[]{Heightmap.Types.OCEAN_FLOOR_WG, Heightmap.Types.WORLD_SURFACE_WG}) {
                section.clear();
                for (long bits : chunk.getOrCreateHeightmapUnprimed(type).getRawData()) section.putLong(bits);
                digest.update(section.flip());
            }
            RTFCommon.LOGGER.info("RTF noise check batch={} pos={} sha256={}", batch, chunk.getPos(), HexFormat.of().formatHex(digest.digest()));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
