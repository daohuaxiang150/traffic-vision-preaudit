package com.zhengshen.storage;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

public interface MediaStorageService {

    void store(String storageKey, byte[] content, String contentType);

    byte[] readAll(String storageKey);

    byte[] readRange(String storageKey, long startInclusive, long endInclusive);

    long getSize(String storageKey);

    boolean exists(String storageKey);

    default void deleteQuietly(String storageKey) {
    }

    default InputStream openRange(String storageKey, long startInclusive, long endInclusive) {
        return new ByteArrayInputStream(readRange(storageKey, startInclusive, endInclusive));
    }
}
