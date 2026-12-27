package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Packed;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Section;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.*;

/** The stored frame reader has validated the column and compared its place. Compare its fields with the
 * corresponding publication row in place. The byte accessors handle fields split between two pages. */
final class StoredRowMatch {
    private StoredRowMatch() {}

    static boolean same(Packed rows, int index, Column row, boolean promoted) {
        if (rows instanceof PageMerge.Rows merged) return merged.sameFields(index, row);
        if (rows instanceof DressedRows dressed) return dressed.sameFields(index, row, promoted);
        var bytes = rows.bytes(index);
        long at = rows.from(index);
        int flags = octet(bytes, at + FLAGS_OFFSET);
        if (promoted) flags &= ~(SECTION_ONLY | MATERIAL_ONLY);
        int faces = row.faces().size(), layers = row.layers().size();
        if (integer(bytes, at + 8) != row.solidTopY() || integer(bytes, at + 12) != row.waterTopY()
            || octet(bytes, at + 16) != row.wet().code || octet(bytes, at + 17) != row.material().code
            || integer(bytes, at + 18) != row.materialDepth() || wide(bytes, at + 22) != row.materialSource()
            || wide(bytes, at + 30) != row.geometrySource() || ((flags & BARE_BED) != 0) != row.bareBedrock()
            || ((flags & SECTION) != 0) != (row.section() != null) || ((flags & SECTION_ONLY) != 0) != row.sectionOnly()
            || ((flags & MATERIAL_ONLY) != 0) != row.materialOnly()
            || integer(bytes, at + 39) != faces || integer(bytes, at + 43) != layers) return false;
        at += COLUMN_BYTES;
        if (row.section() != null) {
            if (!section(row.section(), wide(bytes, at), wide(bytes, at + 8), wide(bytes, at + 16))) return false;
            at += SECTION_BYTES;
        }
        for (int i = 0; i < faces; i++, at += LAYER_BYTES + 1) {
            var face = row.faces().get(i);
            if (octet(bytes, at) != face.side() || octet(bytes, at + 1) != face.material().code
                || wide(bytes, at + 2) != face.source() || integer(bytes, at + 10) != face.bottomY()
                || integer(bytes, at + 14) != face.topY()) return false;
        }
        for (int i = 0; i < layers; i++, at += LAYER_BYTES) {
            var layer = row.layers().get(i);
            if (octet(bytes, at) != layer.material().code || wide(bytes, at + 1) != layer.source()
                || integer(bytes, at + 9) != layer.bottomY() || integer(bytes, at + 13) != layer.topY()) return false;
        }
        return true;
    }

    static boolean section(Section row, long levels, long left, long right) {
        return (int) (levels >>> 32) == row.bankY() && (int) levels == row.valleyFloorY()
            && left == Double.doubleToRawLongBits(row.leftExtent()) && right == Double.doubleToRawLongBits(row.rightExtent());
    }
}
