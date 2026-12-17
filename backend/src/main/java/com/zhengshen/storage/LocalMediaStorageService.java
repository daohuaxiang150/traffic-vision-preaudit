package com.zhengshen.storage;

import com.zhengshen.common.api.ErrorCode;
import com.zhengshen.common.exception.BusinessException;
import com.zhengshen.config.ZhengshenProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

@Service
@ConditionalOnProperty(prefix = "zhengshen.storage", name = "type", havingValue = "local", matchIfMissing = true)
public class LocalMediaStorageService implements MediaStorageService {

    private static final Logger log = LoggerFactory.getLogger(LocalMediaStorageService.class);

    private final Path rootPath;

    public LocalMediaStorageService(ZhengshenProperties properties) {
        this.rootPath = Path.of(properties.getStorage().getLocalRoot()).toAbsolutePath().normalize();
    }

    @Override
    public void store(String storageKey, byte[] content, String contentType) {
        Path target = resolveSafePath(storageKey);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (IOException ex) {
            log.warn("Failed to store media object for key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "写入媒体存储失败");
        }
    }

    @Override
    public byte[] readAll(String storageKey) {
        Path target = resolveSafePath(storageKey);
        if (!Files.isRegularFile(target)) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "媒体文件不存在");
        }
        try {
            return Files.readAllBytes(target);
        } catch (IOException ex) {
            log.warn("Failed to read media object for key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "读取媒体文件失败");
        }
    }

    @Override
    public byte[] readRange(String storageKey, long startInclusive, long endInclusive) {
        Path target = resolveSafePath(storageKey);
        if (!Files.isRegularFile(target)) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "媒体文件不存在");
        }
        if (startInclusive < 0 || endInclusive < startInclusive) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法的字节范围请求");
        }
        long length = endInclusive - startInclusive + 1;
        if (length <= 0 || length > Integer.MAX_VALUE) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法的字节范围请求");
        }
        try (RandomAccessFile raf = new RandomAccessFile(target.toFile(), "r")) {
            long fileLength = raf.length();
            if (endInclusive >= fileLength) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "非法的字节范围请求");
            }
            byte[] buffer = new byte[(int) length];
            raf.seek(startInclusive);
            raf.readFully(buffer);
            return buffer;
        } catch (BusinessException ex) {
            throw ex;
        } catch (IOException ex) {
            log.warn("Failed to read media range for key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "分段读取媒体文件失败");
        }
    }

    @Override
    public InputStream openRange(String storageKey, long startInclusive, long endInclusive) {
        Path target = resolveSafePath(storageKey);
        if (!Files.isRegularFile(target)) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "媒体文件不存在");
        }
        if (startInclusive < 0 || endInclusive < startInclusive) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法的字节范围请求");
        }
        FileChannel channel = null;
        try {
            channel = FileChannel.open(target, StandardOpenOption.READ);
            long fileSize = channel.size();
            if (endInclusive >= fileSize) {
                closeQuietly(channel);
                throw new BusinessException(ErrorCode.BAD_REQUEST, "非法的字节范围请求");
            }
            channel.position(startInclusive);
            long length = endInclusive - startInclusive + 1;
            return new BoundedChannelInputStream(channel, length);
        } catch (BusinessException ex) {
            throw ex;
        } catch (IOException ex) {
            closeQuietly(channel);
            log.warn("Failed to open media range stream for key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "分段读取媒体文件失败");
        } catch (RuntimeException ex) {
            closeQuietly(channel);
            throw ex;
        }
    }

    @Override
    public long getSize(String storageKey) {
        Path target = resolveSafePath(storageKey);
        if (!Files.isRegularFile(target)) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "媒体文件不存在");
        }
        try {
            return Files.size(target);
        } catch (IOException ex) {
            log.warn("Failed to get media size for key {}", storageKey, ex);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "获取媒体文件大小失败");
        }
    }

    @Override
    public boolean exists(String storageKey) {
        Path target = resolveSafePath(storageKey);
        return Files.isRegularFile(target);
    }

    @Override
    public void deleteQuietly(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            return;
        }
        try {
            Path target = resolveSafePath(storageKey);
            Files.deleteIfExists(target);
        } catch (Exception ex) {
            log.debug("Failed to delete local media file for key {}", storageKey, ex);
        }
    }

    private Path resolveSafePath(String storageKey) {
        if (storageKey == null
                || storageKey.isBlank()
                || storageKey.indexOf('\0') >= 0
                || storageKey.contains("..")
                || storageKey.startsWith("/")
                || storageKey.startsWith("\\")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "非法存储路径");
        }
        Path resolved = rootPath.resolve(storageKey).normalize();
        if (!resolved.startsWith(rootPath) || resolved.equals(rootPath)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "检测到越界存储路径");
        }
        return resolved;
    }

    private void closeQuietly(FileChannel channel) {
        if (channel != null) {
            try {
                channel.close();
            } catch (IOException ex) {
                log.debug("Failed to close file channel", ex);
            }
        }
    }

    private static final class BoundedChannelInputStream extends InputStream {

        private final FileChannel channel;
        private long remaining;

        private BoundedChannelInputStream(FileChannel channel, long remaining) {
            this.channel = channel;
            this.remaining = remaining;
        }

        @Override
        public int read() throws IOException {
            byte[] single = new byte[1];
            int n = read(single, 0, 1);
            return n <= 0 ? -1 : (single[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            Objects.checkFromIndexSize(off, len, b.length);
            if (len == 0) {
                return 0;
            }
            if (remaining <= 0) {
                return -1;
            }
            int toRead = (int) Math.min(len, remaining);
            int read = channel.read(ByteBuffer.wrap(b, off, toRead));
            if (read > 0) {
                remaining -= read;
            }
            return read;
        }

        @Override
        public void close() throws IOException {
            channel.close();
        }
    }
}
