package club.heiqi.qz_architect.client.capture;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;

import club.heiqi.qz_architect.blueprint.io.QzbpCodec;
import club.heiqi.qz_architect.blueprint.io.QzbpBinaryCodec;
import club.heiqi.qz_architect.blueprint.model.BlueprintHeader;

/** Persists one QZBP file without exposing a partial final file. */
public final class AtomicBlueprintStore {

    private final Path directory;

    public AtomicBlueprintStore(File gameDirectory) {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        directory = gameDirectory.toPath().resolve("qz_architect").resolve("blueprints").toAbsolutePath().normalize();
    }

    public Path save(BlueprintHeader header, QzbpBinaryCodec.CubicCellSource source, String fileStem) throws IOException {
        Objects.requireNonNull(header, "header");
        Objects.requireNonNull(source, "source");
        return saveFile(fileStem, new ContentWriter() {

            @Override
            public void write(OutputStream output) throws IOException {
                QzbpCodec.write(header, source, output);
            }
        });
    }

    public Path saveBytes(byte[] qzbp, String fileStem) throws IOException {
        Objects.requireNonNull(qzbp, "qzbp");
        if (qzbp.length == 0) {
            throw new IllegalArgumentException("QZBP bytes must not be empty");
        }
        final byte[] bytes = qzbp.clone();
        return saveFile(fileStem, new ContentWriter() {

            @Override
            public void write(OutputStream output) throws IOException {
                output.write(bytes);
            }
        });
    }

    private Path saveFile(String fileStem, ContentWriter writer) throws IOException {
        requireFileStem(fileStem);

        Files.createDirectories(directory);
        Path target = directory.resolve(fileStem + ".qzbp");
        if (Files.exists(target)) {
            throw new FileAlreadyExistsException(target.toString());
        }
        Path temporary = Files.createTempFile(directory, ".qzbp-", ".tmp");
        boolean moved = false;
        try {
            try (FileOutputStream fileOutput = new FileOutputStream(temporary.toFile());
                OutputStream output = new BufferedOutputStream(fileOutput)) {
                writer.write(output);
                output.flush();
                fileOutput.getFD().sync();
            }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            moved = true;
            return target;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException | RuntimeException ignored) {
                    // The original capture failure remains authoritative.
                }
            }
        }
    }

    public Path getDirectory() {
        return directory;
    }

    private static void requireFileStem(String fileStem) {
        Objects.requireNonNull(fileStem, "fileStem");
        if (fileStem.isEmpty() || fileStem.length() > 128) {
            throw new IllegalArgumentException("Blueprint file stem length must be between 1 and 128");
        }
        for (int index = 0; index < fileStem.length(); index++) {
            char character = fileStem.charAt(index);
            boolean accepted = character >= 'A' && character <= 'Z'
                || character >= 'a' && character <= 'z'
                || character >= '0' && character <= '9'
                || character == '_'
                || character == '-';
            if (!accepted) {
                throw new IllegalArgumentException("Blueprint file stem contains an unsafe character");
            }
        }
    }

    private interface ContentWriter {

        void write(OutputStream output) throws IOException;
    }
}
