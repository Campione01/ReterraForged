package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.UUID;

import raccoonman.reterraforged.RTFCommon;

public final class DatapackZipPublication {
    /** The end record of a zip without entries. */
    private static final byte[] EMPTY_ZIP = Arrays.copyOf(new byte[] { 'P', 'K', 5, 6 }, 22);

    private DatapackZipPublication() {
    }

    public static Path stagedPath(Path output) {
        return output.resolveSibling("." + output.getFileName() + ".staged-" + UUID.randomUUID());
    }

    public static Installation install(Path stagedZip, Path output) throws IOException {
        return install(stagedZip, output, Opener.FILE);
    }

    static Installation install(Path stagedZip, Path output, Opener opener) throws IOException {
        Path normalizedStaged = stagedZip.toAbsolutePath().normalize();
        Path normalizedOutput = output.toAbsolutePath().normalize();
        if (normalizedStaged.equals(normalizedOutput)) {
            throw new IllegalArgumentException("Staged and published datapack paths must differ");
        }
        Path parent = normalizedOutput.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path backup = normalizedOutput.resolveSibling("." + normalizedOutput.getFileName() + ".backup-" + UUID.randomUUID());
        boolean hadPrevious = Files.exists(normalizedOutput);
        try {
            if (hadPrevious) {
                // Copy only the bytes so a read-only target does not make its temporary backup undeletable.
                try (var previous = Files.newInputStream(normalizedOutput)) {
                    Files.copy(previous, backup);
                }
            }
            replace(normalizedStaged, normalizedOutput, opener);
            return new Installation(normalizedOutput, backup, hadPrevious);
        } catch (HalfWritten failure) {
            try {
                overwrite(backup, normalizedOutput, opener);
                deleteIfExists(backup);
            } catch (IOException restoreFailure) {
                // The backup is the last whole copy, so it stays.
                failure.addSuppressed(restoreFailure);
            }
            throw failure;
        } catch (IOException failure) {
            deleteIfExists(backup);
            throw failure;
        }
    }

    /** The new zip is the one that counts from now on. A backup that cannot be deleted is only logged; the game takes no file for a pack that does not end in .zip. */
    public static void commit(Installation installation) {
        installation.commit();
    }

    public static void rollback(Installation installation) throws IOException {
        installation.rollback();
    }

    public static void deleteIfExists(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException failure) {
            RTFCommon.LOGGER.warn("Failed to delete temporary datapack path {}", path, failure);
        }
    }

    // After a load that failed the game leaves the zip open until the garbage collector finds it (WorldLoader.load closes nothing when a
    // registry cannot be read). Windows replaces or deletes no open file, but it can be written to.
    private static void replace(Path source, Path target, Opener opener) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            throw unsupported;
        } catch (FileSystemException refused) {
            try {
                overwrite(source, target, opener);
            } catch (HalfWritten failure) {
                failure.addSuppressed(refused);
                throw failure;
            } catch (IOException failure) {
                refused.addSuppressed(failure);
                throw refused;
            }
            deleteIfExists(source);
        }
    }

    /** Leaves the target as it was unless it throws {@link HalfWritten}. Does not make a new file. */
    private static void overwrite(Path source, Path target, Opener opener) throws IOException {
        var in = Files.newInputStream(source);
        OutputStream out;
        try {
            out = opener.open(target);
        } catch (IOException refused) {
            in.close();
            throw refused;
        }
        // The target is empty from here on. What it holds can still be lost when it is closed.
        try (in; out) {
            in.transferTo(out);
        } catch (IOException failure) {
            throw new HalfWritten(failure);
        }
    }

    /** Opens a file that is there and empties it. */
    @FunctionalInterface
    interface Opener {
        Opener FILE = target -> Files.newOutputStream(target, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);

        OutputStream open(Path target) throws IOException;
    }

    private static final class HalfWritten extends IOException {
        HalfWritten(IOException cause) {
            super(cause.getMessage(), cause);
        }
    }

    public static final class Installation {
        private final Path output;
        private final Path backup;
        private final boolean hadPrevious;
        private State state = State.INSTALLED;

        private Installation(Path output, Path backup, boolean hadPrevious) {
            if (output == null || backup == null || output.equals(backup)) {
                throw new IllegalArgumentException("Datapack installation paths are invalid");
            }
            this.output = output;
            this.backup = backup;
            this.hadPrevious = hadPrevious;
        }

        public Path output() {
            return this.output;
        }

        public Path backup() {
            return this.backup;
        }

        public boolean hadPrevious() {
            return this.hadPrevious;
        }

        private synchronized void commit() {
            if (this.state == State.COMMITTED) {
                return;
            }
            requireInstalled();
            this.state = State.COMMITTED;
            deleteIfExists(this.backup);
        }

        private synchronized void rollback() throws IOException {
            if (this.state == State.ROLLED_BACK) {
                return;
            }
            requireInstalled();
            if (this.hadPrevious) {
                if (!Files.exists(this.backup)) {
                    throw new IOException("Previous datapack backup is missing: " + this.backup);
                }
                replace(this.backup, this.output, Opener.FILE);
            } else {
                try {
                    Files.deleteIfExists(this.output);
                } catch (FileSystemException open) {
                    // Create World copies the folder into the world, which switches on every pack that it does not know. An empty zip is none.
                    Files.write(this.output, EMPTY_ZIP, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
                }
            }
            this.state = State.ROLLED_BACK;
        }

        private void requireInstalled() {
            if (this.state != State.INSTALLED) {
                throw new IllegalStateException("Datapack installation was already " + this.state.description);
            }
        }
    }

    private enum State {
        INSTALLED("installed"),
        COMMITTED("committed"),
        ROLLED_BACK("rolled back");

        private final String description;

        State(String description) {
            this.description = description;
        }
    }
}
