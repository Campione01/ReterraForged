package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Canonical rows on their way to one output, gathered so that many short runs make one write. One thread. */
final class RowStream {
    private static final int BYTES = 8192;

    private final DataOutputStream out;
    private final ByteBuffer room = ByteBuffer.allocate(BYTES);

    RowStream(DataOutputStream out) { this.out = out; }

    /** Room for the next bytes, no more than BYTES, all of which the caller puts before any other call. */
    ByteBuffer next(int bytes) throws IOException {
        if (room.remaining() < bytes) flush();
        return room;
    }

    void bytes(byte[] source, int offset, int length) throws IOException {
        if (length <= BYTES) {
            next(length).put(source, offset, length);
            return;
        }
        flush();
        out.write(source, offset, length);
    }

    /** Needed once behind the last row. */
    void flush() throws IOException {
        out.write(room.array(), 0, room.position());
        room.clear();
    }
}
