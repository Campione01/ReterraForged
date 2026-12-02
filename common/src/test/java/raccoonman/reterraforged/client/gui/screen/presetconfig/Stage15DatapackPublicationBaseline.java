package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

public final class Stage15DatapackPublicationBaseline {
    private Stage15DatapackPublicationBaseline() {
    }

    public static void main(String[] args) throws Exception {
        checkStaleRejection();
        checkExportFailure();
        checkPackSelectionFailure();
        checkApplicationFailure();
        checkSuccessClosesOnlyAfterApplication();
        checkZipRollbackRestoresPrevious();
        checkZipCommitKeepsReplacement();
        checkZipRollbackRemovesFirstPublication();
        System.out.println("K15 datapack publication baseline passed");
    }

    private static void checkStaleRejection() {
        DatapackPublicationTransaction transaction = new DatapackPublicationTransaction();
        require(!transaction.begin(false), "K15 stale preview entered datapack export");
        require(transaction.state() == DatapackPublicationTransaction.State.FAILED, "K15 stale preview did not expose a failed publication state");
        require(!transaction.canClose(), "K15 stale preview can close the configuration screen");
        require(transaction.error().contains("READY"), "K15 stale rejection did not explain the READY requirement");
    }

    private static void checkExportFailure() {
        DatapackPublicationTransaction transaction = readyTransaction();
        transaction.exportFailed(new IllegalStateException("fixture bundle failure"));
        require(transaction.state() == DatapackPublicationTransaction.State.FAILED, "K15 bundle export failure did not stop publication");
        require(transaction.error().contains("fixture bundle failure"), "K15 bundle export failure lost its original reason");
        require(!transaction.canClose(), "K15 bundle export failure can close the configuration screen");
    }

    private static void checkPackSelectionFailure() {
        DatapackPublicationTransaction transaction = readyTransaction();
        transaction.packSelectionRejected("file/reterraforged-preset.zip");
        require(transaction.state() == DatapackPublicationTransaction.State.FAILED, "K15 addPack=false did not stop publication");
        require(transaction.error().contains("could not be selected"), "K15 addPack=false did not expose a visible reason");
        require(!transaction.canClose(), "K15 addPack=false can close the configuration screen");
    }

    private static void checkApplicationFailure() {
        DatapackPublicationTransaction transaction = readyTransaction();
        transaction.applying();
        require(transaction.busy() && !transaction.canClose(), "K15 APPLYING state did not lock screen closure");
        transaction.completeApplication(new IllegalStateException("fixture reload failure"));
        require(transaction.state() == DatapackPublicationTransaction.State.FAILED, "K15 datapack reload failure did not stop publication");
        require(transaction.error().contains("fixture reload failure"), "K15 datapack reload failure lost its original reason");
        require(!transaction.canClose(), "K15 datapack reload failure can close the configuration screen");
    }

    private static void checkSuccessClosesOnlyAfterApplication() {
        DatapackPublicationTransaction transaction = readyTransaction();
        require(transaction.state() == DatapackPublicationTransaction.State.EXPORTING && transaction.busy(),
            "K15 READY publication did not begin in EXPORTING");
        transaction.applying();
        require(!transaction.canClose(), "K15 configuration screen can close before datapack reload completes");
        transaction.completeApplication(null);
        require(transaction.state() == DatapackPublicationTransaction.State.SUCCEEDED, "K15 successful reload did not commit publication");
        require(transaction.canClose(), "K15 successful reload did not release screen closure");
    }

    private static void checkZipRollbackRestoresPrevious() throws IOException {
        Path directory = Files.createTempDirectory("k15-publication-rollback-");
        try {
            Path output = directory.resolve("reterraforged-preset.zip");
            Path staged = directory.resolve("staged.zip");
            Files.writeString(output, "previous-zip");
            Files.writeString(staged, "replacement-zip");

            DatapackZipPublication.Installation installation = DatapackZipPublication.install(staged, output);
            require(Files.readString(output).equals("replacement-zip"), "K15 ZIP install did not expose the staged replacement");
            require(Files.readString(installation.backup()).equals("previous-zip"), "K15 ZIP install did not preserve the previous pack");
            require(!Files.exists(staged), "K15 ZIP install left the staged file behind");

            DatapackZipPublication.rollback(installation);
            DatapackZipPublication.rollback(installation);
            require(Files.readString(output).equals("previous-zip"), "K15 ZIP rollback did not restore the previous pack");
            require(!Files.exists(installation.backup()), "K15 ZIP rollback left its backup behind");
        } finally {
            deleteTree(directory);
        }
    }

    private static void checkZipCommitKeepsReplacement() throws IOException {
        Path directory = Files.createTempDirectory("k15-publication-commit-");
        try {
            Path output = directory.resolve("reterraforged-preset.zip");
            Path staged = directory.resolve("staged.zip");
            Files.writeString(output, "previous-zip");
            Files.writeString(staged, "replacement-zip");

            DatapackZipPublication.Installation installation = DatapackZipPublication.install(staged, output);
            DatapackZipPublication.commit(installation);
            DatapackZipPublication.commit(installation);
            require(Files.readString(output).equals("replacement-zip"), "K15 ZIP commit did not keep the replacement pack");
            require(!Files.exists(installation.backup()), "K15 ZIP commit left its backup behind");

            boolean rejectedRollback = false;
            try {
                DatapackZipPublication.rollback(installation);
            } catch (IllegalStateException expected) {
                rejectedRollback = true;
            }
            require(rejectedRollback, "K15 committed ZIP could be rolled back a second time");
        } finally {
            deleteTree(directory);
        }
    }

    private static void checkZipRollbackRemovesFirstPublication() throws IOException {
        Path directory = Files.createTempDirectory("k15-publication-first-");
        try {
            Path output = directory.resolve("reterraforged-preset.zip");
            Path staged = directory.resolve("staged.zip");
            Files.writeString(staged, "replacement-zip");

            DatapackZipPublication.Installation installation = DatapackZipPublication.install(staged, output);
            require(!installation.hadPrevious(), "K15 first publication unexpectedly created a previous-pack state");
            DatapackZipPublication.rollback(installation);
            require(!Files.exists(output), "K15 first-publication rollback left a selected replacement ZIP");
            require(!Files.exists(installation.backup()), "K15 first-publication rollback left an unused backup");
        } finally {
            deleteTree(directory);
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static DatapackPublicationTransaction readyTransaction() {
        DatapackPublicationTransaction transaction = new DatapackPublicationTransaction();
        require(transaction.begin(true), "K15 READY publication did not start");
        return transaction;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}