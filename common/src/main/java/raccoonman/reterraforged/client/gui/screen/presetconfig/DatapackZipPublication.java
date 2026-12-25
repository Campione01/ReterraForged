package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

import raccoonman.reterraforged.RTFCommon;

public final class DatapackZipPublication {
    private DatapackZipPublication() {
    }

    public static Path stagedPath(Path output) {
        return output.resolveSibling("." + output.getFileName() + ".staged-" + UUID.randomUUID());
    }

    public static Installation install(Path stagedZip, Path output) throws IOException {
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
        if (hadPrevious) {
            moveReplacing(normalizedOutput, backup);
        }
        try {
            moveReplacing(normalizedStaged, normalizedOutput);
            return new Installation(normalizedOutput, backup, hadPrevious);
        } catch (IOException failure) {
            if (hadPrevious && Files.exists(backup)) {
                try {
                    Files.deleteIfExists(normalizedOutput);
                    moveReplacing(backup, normalizedOutput);
                } catch (IOException restoreFailure) {
                    failure.addSuppressed(restoreFailure);
                }
            }
            throw failure;
        }
    }

    public static void commit(Installation installation) throws IOException {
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

    private static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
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

        private synchronized void commit() throws IOException {
            if (this.state == State.COMMITTED) {
                return;
            }
            requireInstalled();
            Files.deleteIfExists(this.backup);
            this.state = State.COMMITTED;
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
                Files.deleteIfExists(this.output);
                moveReplacing(this.backup, this.output);
            } else {
                Files.deleteIfExists(this.output);
                Files.deleteIfExists(this.backup);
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