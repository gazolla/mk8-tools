package tools.mk8.storage;

import java.util.Optional;

/**
 * Abstraction for plugin bundle (.zip) object storage.
 */
public interface StorageService {

    void put(String key, byte[] data);

    Optional<byte[]> get(String key);

    default void delete(String key) {}

    String type();
}
