package tools.mk8.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Local filesystem storage fallback for development and testing.
 */
public class LocalStorageService implements StorageService {

    private final Path root;

    public LocalStorageService(Path root) {
        this.root = root.toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.root);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create storage directory: " + this.root, e);
        }
    }

    @Override
    public void put(String key, byte[] data) {
        Path target = resolveSafe(key);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, data);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to write bundle to local storage: " + key, e);
        }
    }

    @Override
    public Optional<byte[]> get(String key) {
        Path target = resolveSafe(key);
        if (!Files.isRegularFile(target)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Files.readAllBytes(target));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read bundle from local storage: " + key, e);
        }
    }

    @Override
    public void delete(String key) {
        if (key == null || key.isBlank()) {
            return;
        }
        try {
            Files.deleteIfExists(resolveSafe(key));
        } catch (IOException ignored) {
            // best-effort cleanup
        }
    }

    @Override
    public String type() {
        return "local";
    }

    private Path resolveSafe(String key) {
        if (key == null || key.isBlank() || key.contains("..")) {
            throw new IllegalArgumentException("Invalid storage key");
        }
        Path resolved = root.resolve(key).normalize();
        if (!resolved.startsWith(root)) {
            throw new IllegalArgumentException("Storage key escapes root directory");
        }
        return resolved;
    }
}
