package com.alfy.api.service;

import com.alfy.api.entity.MediaAsset;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Generates small, disk-cached previews so the admin never downloads every original image. */
@Service
public class MediaThumbnailService {

    private static final int MAX_WIDTH = 480;
    private static final int MAX_HEIGHT = 360;
    private static final int[] PUBLIC_WIDTH_BUCKETS = {480, 800, 1200, 1600};
    private static final float PUBLIC_JPEG_QUALITY = 0.80f;
    private static final long MIN_REENCODE_JPEG_BYTES = 120L * 1024;
    private final Map<String, Object> generationLocks = new ConcurrentHashMap<>();

    @Value("${alfy.content-import.storage-root:./data/alfy/uploads}")
    private String storageRoot;

    /**
     * 为官网前台按需生成并落盘缓存指定宽度的展示图（不修改原图）。
     * - 仅接受预设宽度档位（480/800/1200/1600），避免任意尺寸参数撑爆磁盘；
     * - 实质不透明的 PNG（含 RGBA 假透明大图）会自动转为高质量 JPEG，通常可压缩 80%~95%；
     * - 非图片、GIF 动图、WebP 或压缩后未变小的图片直接回退返回原文件。
     */
    public ThumbnailResource getPublicVariant(MediaAsset media, Integer requestedWidth) throws IOException {
        Path source = resolveSource(media);
        if (requestedWidth == null || requestedWidth <= 0 || !"IMAGE".equals(media.getMediaType())) {
            return original(source, media);
        }
        String mime = media.getMimeType() == null ? "" : media.getMimeType().toLowerCase();
        if (!mime.equals("image/jpeg") && !mime.equals("image/png")) {
            return original(source, media);
        }

        int bucket = snapWidthBucket(requestedWidth);
        String fingerprint = fingerprintOf(media);
        Path root = Path.of(storageRoot).toAbsolutePath().normalize();
        Path variantDir = root.resolve(".variants").normalize();
        if (!variantDir.startsWith(root)) {
            throw new IOException("变体缓存路径不合法");
        }
        Path jpgVariant = variantDir.resolve(media.getId() + "-" + fingerprint + "-w" + bucket + ".jpg").normalize();
        Path pngVariant = variantDir.resolve(media.getId() + "-" + fingerprint + "-w" + bucket + ".png").normalize();
        if (Files.isRegularFile(jpgVariant)) {
            return variant(jpgVariant, "image/jpeg", fingerprint, bucket);
        }
        if (Files.isRegularFile(pngVariant)) {
            return variant(pngVariant, "image/png", fingerprint, bucket);
        }

        String lockKey = "pub-" + media.getId() + "-" + fingerprint + "-w" + bucket;
        Object lock = generationLocks.computeIfAbsent(lockKey, ignored -> new Object());
        try {
            synchronized (lock) {
                if (Files.isRegularFile(jpgVariant)) {
                    return variant(jpgVariant, "image/jpeg", fingerprint, bucket);
                }
                if (Files.isRegularFile(pngVariant)) {
                    return variant(pngVariant, "image/png", fingerprint, bucket);
                }
                BufferedImage input = ImageIO.read(source.toFile());
                if (input == null) {
                    return original(source, media);
                }
                long sourceSize = Files.size(source);
                boolean opaque = ImageOptimizationService.isEffectivelyOpaque(input);
                boolean alreadyCompactJpeg = mime.equals("image/jpeg")
                        && input.getWidth() <= bucket
                        && sourceSize <= MIN_REENCODE_JPEG_BYTES;
                if (alreadyCompactJpeg) {
                    return original(source, media);
                }

                BufferedImage scaled = scaleByWidth(input, bucket, !opaque);
                Files.createDirectories(variantDir);
                Path target = opaque ? jpgVariant : pngVariant;
                String targetMime = opaque ? "image/jpeg" : "image/png";
                Path temporary = Files.createTempFile(variantDir, "var-", opaque ? ".jpg" : ".png");
                try {
                    if (opaque) {
                        ImageOptimizationService.writeJpeg(scaled, temporary, PUBLIC_JPEG_QUALITY);
                    } else if (!ImageIO.write(scaled, "png", temporary.toFile())) {
                        return original(source, media);
                    }
                    if (Files.size(temporary) >= sourceSize) {
                        return original(source, media);
                    }
                    moveAtomically(temporary, target);
                } finally {
                    Files.deleteIfExists(temporary);
                }
                return variant(target, targetMime, fingerprint, bucket);
            }
        } finally {
            generationLocks.remove(lockKey, lock);
        }
    }

    private static int snapWidthBucket(int width) {
        for (int bucket : PUBLIC_WIDTH_BUCKETS) {
            if (width <= bucket) {
                return bucket;
            }
        }
        return PUBLIC_WIDTH_BUCKETS[PUBLIC_WIDTH_BUCKETS.length - 1];
    }

    private static BufferedImage scaleByWidth(BufferedImage input, int maxWidth, boolean preserveAlpha) {
        int width = input.getWidth();
        int height = input.getHeight();
        if (width <= maxWidth) {
            return input;
        }
        double scale = (double) maxWidth / width;
        int targetWidth = maxWidth;
        int targetHeight = Math.max(1, (int) Math.round(height * scale));
        int type = preserveAlpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
        BufferedImage output = new BufferedImage(targetWidth, targetHeight, type);
        Graphics2D graphics = output.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.drawImage(input, 0, 0, targetWidth, targetHeight, null);
        } finally {
            graphics.dispose();
        }
        return output;
    }

    private static void moveAtomically(Path temporary, Path target) throws IOException {
        try {
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String fingerprintOf(MediaAsset media) {
        return media.getSha256() == null || media.getSha256().isBlank()
                ? String.valueOf(media.getId())
                : media.getSha256().substring(0, Math.min(20, media.getSha256().length()));
    }

    private static ThumbnailResource variant(Path path, String mimeType, String fingerprint, int bucket) {
        return new ThumbnailResource(path, mimeType, "\"variant-" + fingerprint + "-w" + bucket + "\"");
    }

    public ThumbnailResource get(MediaAsset media) throws IOException {
        Path source = resolveSource(media);
        if (!"IMAGE".equals(media.getMediaType())) {
            return original(source, media);
        }

        String fingerprint = media.getSha256() == null || media.getSha256().isBlank()
                ? String.valueOf(media.getId())
                : media.getSha256().substring(0, Math.min(20, media.getSha256().length()));
        Path root = Path.of(storageRoot).toAbsolutePath().normalize();
        Path thumbnail = root.resolve(".thumbnails")
                .resolve(media.getId() + "-" + fingerprint + ".jpg")
                .normalize();
        if (!thumbnail.startsWith(root)) {
            throw new IOException("缩略图路径不合法");
        }
        if (Files.isRegularFile(thumbnail)) {
            return thumbnail(thumbnail, fingerprint);
        }

        Object lock = generationLocks.computeIfAbsent(fingerprint, ignored -> new Object());
        try {
            synchronized (lock) {
                if (Files.isRegularFile(thumbnail)) {
                    return thumbnail(thumbnail, fingerprint);
                }
                BufferedImage input = ImageIO.read(source.toFile());
                if (input == null) {
                    // Standard ImageIO may not decode WebP. The original remains a safe fallback.
                    return original(source, media);
                }
                double scale = Math.min(
                        1D,
                        Math.min((double) MAX_WIDTH / input.getWidth(), (double) MAX_HEIGHT / input.getHeight())
                );
                int width = Math.max(1, (int) Math.round(input.getWidth() * scale));
                int height = Math.max(1, (int) Math.round(input.getHeight() * scale));
                BufferedImage output = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                Graphics2D graphics = output.createGraphics();
                try {
                    graphics.setColor(Color.WHITE);
                    graphics.fillRect(0, 0, width, height);
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                    graphics.drawImage(input, 0, 0, width, height, null);
                } finally {
                    graphics.dispose();
                }

                Files.createDirectories(thumbnail.getParent());
                Path temporary = Files.createTempFile(thumbnail.getParent(), "thumb-", ".jpg");
                try {
                    if (!ImageIO.write(output, "jpg", temporary.toFile())) {
                        throw new IOException("无法生成图片缩略图");
                    }
                    try {
                        Files.move(temporary, thumbnail, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException exception) {
                        Files.move(temporary, thumbnail, StandardCopyOption.REPLACE_EXISTING);
                    }
                } finally {
                    Files.deleteIfExists(temporary);
                }
                return thumbnail(thumbnail, fingerprint);
            }
        } finally {
            generationLocks.remove(fingerprint, lock);
        }
    }

    private Path resolveSource(MediaAsset media) throws IOException {
        Path root = Path.of(storageRoot).toAbsolutePath().normalize();
        Path source = root.resolve(media.getStorageKey()).normalize();
        if (!source.startsWith(root) || !Files.isRegularFile(source)) {
            throw new IOException("媒体文件不存在");
        }
        return source;
    }

    private static ThumbnailResource original(Path source, MediaAsset media) throws IOException {
        return new ThumbnailResource(
                source,
                media.getMimeType() == null ? "application/octet-stream" : media.getMimeType(),
                "\"media-" + media.getId() + "-" + Files.getLastModifiedTime(source).toMillis() + "\""
        );
    }

    private static ThumbnailResource thumbnail(Path path, String fingerprint) {
        return new ThumbnailResource(path, "image/jpeg", "\"thumbnail-" + fingerprint + "\"");
    }

    public record ThumbnailResource(Path path, String mimeType, String etag) { }
}
