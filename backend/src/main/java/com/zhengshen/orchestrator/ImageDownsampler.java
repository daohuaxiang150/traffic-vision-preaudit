package com.zhengshen.orchestrator;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifIFD0Directory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Iterator;
import java.util.Locale;

@Component
public class ImageDownsampler {

    public static final int MAX_LONG_SIDE = 1600;
    public static final long MAX_PIXELS = 36_000_000L;
    public static final float JPEG_QUALITY = 0.85f;

    private static final Logger log = LoggerFactory.getLogger(ImageDownsampler.class);

    public byte[] createPreviewThumbnailJpeg(byte[] rawBytes, int maxLongSide) {
        if (rawBytes == null || rawBytes.length == 0) {
            return rawBytes;
        }
        int bound = Math.max(64, maxLongSide);
        try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(rawBytes))) {
            if (iis == null) {
                return rawBytes;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) {
                return rawBytes;
            }
            ImageReader reader = readers.next();
            BufferedImage source;
            try {
                reader.setInput(iis, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * (long) height > MAX_PIXELS) {
                    return rawBytes;
                }
                source = reader.read(0);
            } finally {
                reader.dispose();
            }
            if (source == null) {
                return rawBytes;
            }
            int srcW = source.getWidth();
            int srcH = source.getHeight();
            int maxSide = Math.max(srcW, srcH);
            double scale = maxSide > bound ? (double) bound / maxSide : 1.0;
            int targetW = Math.max(1, (int) Math.round(srcW * scale));
            int targetH = Math.max(1, (int) Math.round(srcH * scale));
            BufferedImage resized = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB);
            Graphics2D g2d = resized.createGraphics();
            try {
                g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2d.setColor(Color.WHITE);
                g2d.fillRect(0, 0, targetW, targetH);
                g2d.drawImage(source, 0, 0, targetW, targetH, null);
            } finally {
                g2d.dispose();
            }
            Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
            if (!writers.hasNext()) {
                return rawBytes;
            }
            ImageWriter writer = writers.next();
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(rawBytes.length, 64 * 1024));
            try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
                writer.setOutput(ios);
                ImageWriteParam param = writer.getDefaultWriteParam();
                if (param.canWriteCompressed()) {
                    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    param.setCompressionQuality(0.75f);
                }
                writer.write(null, new IIOImage(resized, null, null), param);
            } finally {
                writer.dispose();
            }
            return out.toByteArray();
        } catch (Exception ex) {
            log.warn("Failed to create preview thumbnail JPEG: {}", ex.getMessage());
            return rawBytes;
        }
    }

    public byte[] downsampleIfNeeded(byte[] rawBytes, String mimeType) {
        if (rawBytes == null || rawBytes.length == 0) {
            return rawBytes;
        }
        if (mimeType != null && mimeType.toLowerCase(Locale.ROOT).contains("webp")) {
            return rawBytes;
        }
        try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(rawBytes))) {
            if (iis == null) {
                return rawBytes;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) {
                return rawBytes;
            }
            ImageReader reader = readers.next();
            BufferedImage source;
            int width;
            int height;
            try {
                reader.setInput(iis, true, true);
                width = reader.getWidth(0);
                height = reader.getHeight(0);
                if (width <= 0 || height <= 0) {
                    return rawBytes;
                }
                long totalPixels = (long) width * (long) height;
                if (totalPixels > MAX_PIXELS) {
                    log.warn("Rejected oversized image before pixel decode: {}x{} ({} pixels > {})",
                            width, height, totalPixels, MAX_PIXELS);
                    throw new IllegalArgumentException("图像像素总量超出安全限制: " + width + "x" + height);
                }
                if (Math.max(width, height) <= MAX_LONG_SIDE) {
                    return rawBytes;
                }
                source = reader.read(0);
            } finally {
                reader.dispose();
            }

            if (source == null) {
                return rawBytes;
            }

            int srcW = source.getWidth();
            int srcH = source.getHeight();
            int maxSide = Math.max(srcW, srcH);
            if (maxSide <= MAX_LONG_SIDE) {
                return rawBytes;
            }

            int orientation = readExifOrientation(rawBytes);
            boolean swapAxes = orientation >= 5 && orientation <= 8;
            double scale = (double) MAX_LONG_SIDE / maxSide;
            int scaledSrcW = Math.max(1, (int) Math.round(srcW * scale));
            int scaledSrcH = Math.max(1, (int) Math.round(srcH * scale));
            int targetWidth = swapAxes ? scaledSrcH : scaledSrcW;
            int targetHeight = swapAxes ? scaledSrcW : scaledSrcH;

            AffineTransform transform = buildOrientationTransform(
                    orientation,
                    (double) scaledSrcW / srcW,
                    (double) scaledSrcH / srcH,
                    targetWidth,
                    targetHeight
            );

            BufferedImage resized = new BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_RGB);
            Graphics2D g2d = resized.createGraphics();
            try {
                g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2d.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g2d.setColor(Color.WHITE);
                g2d.fillRect(0, 0, targetWidth, targetHeight);
                g2d.drawImage(source, transform, null);
            } finally {
                g2d.dispose();
            }

            Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
            if (!writers.hasNext()) {
                return rawBytes;
            }
            ImageWriter writer = writers.next();
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(rawBytes.length, 512 * 1024));
            try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
                writer.setOutput(ios);
                ImageWriteParam param = writer.getDefaultWriteParam();
                if (param.canWriteCompressed()) {
                    param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    param.setCompressionQuality(JPEG_QUALITY);
                }
                writer.write(null, new IIOImage(resized, null, null), param);
            } finally {
                writer.dispose();
            }
            return out.toByteArray();
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("Failed to downsample image (mimeType={}), returning raw bytes: {}", mimeType, ex.getMessage());
            return rawBytes;
        }
    }

    private int readExifOrientation(byte[] rawBytes) {
        try {
            Metadata metadata = ImageMetadataReader.readMetadata(new ByteArrayInputStream(rawBytes));
            ExifIFD0Directory ifd0 = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
            if (ifd0 != null && ifd0.containsTag(ExifIFD0Directory.TAG_ORIENTATION)) {
                Integer orientation = ifd0.getInteger(ExifIFD0Directory.TAG_ORIENTATION);
                if (orientation != null && orientation >= 1 && orientation <= 8) {
                    return orientation;
                }
            }
        } catch (Exception ex) {
            log.warn("Failed to read EXIF orientation metadata, defaulting to 1: {}", ex.getMessage());
        }
        return 1;
    }

    private AffineTransform buildOrientationTransform(
            int orientation,
            double sx,
            double sy,
            int targetWidth,
            int targetHeight
    ) {
        return switch (orientation) {
            case 2 -> new AffineTransform(-sx, 0, 0, sy, targetWidth, 0);
            case 3 -> new AffineTransform(-sx, 0, 0, -sy, targetWidth, targetHeight);
            case 4 -> new AffineTransform(sx, 0, 0, -sy, 0, targetHeight);
            case 5 -> new AffineTransform(0, sx, sy, 0, 0, 0);
            case 6 -> new AffineTransform(0, sx, -sy, 0, targetWidth, 0);
            case 7 -> new AffineTransform(0, -sx, -sy, 0, targetWidth, targetHeight);
            case 8 -> new AffineTransform(0, -sx, sy, 0, 0, targetHeight);
            default -> AffineTransform.getScaleInstance(sx, sy);
        };
    }
}
