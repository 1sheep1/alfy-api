package com.alfy.api.service;

import com.alfy.api.entity.MediaAsset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class MediaThumbnailServiceTests {

    private final MediaThumbnailService service = new MediaThumbnailService();

    @TempDir
    Path storageRoot;

    @BeforeEach
    void configureStorageRoot() {
        ReflectionTestUtils.setField(service, "storageRoot", storageRoot.toString());
    }

    @Test
    void generatesAndReusesBoundedThumbnail() throws Exception {
        Path source = storageRoot.resolve("2026-08/source.jpg");
        Files.createDirectories(source.getParent());
        BufferedImage image = new BufferedImage(1_200, 900, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(Color.CYAN);
        graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
        graphics.dispose();
        ImageIO.write(image, "jpg", source.toFile());

        MediaAsset media = new MediaAsset();
        media.setId(42L);
        media.setMediaType("IMAGE");
        media.setStorageKey("2026-08/source.jpg");
        media.setMimeType("image/jpeg");
        media.setSha256("0123456789abcdef0123456789abcdef");

        var first = service.get(media);
        var second = service.get(media);
        BufferedImage thumbnail = ImageIO.read(first.path().toFile());

        assertThat(first.path()).isEqualTo(second.path());
        assertThat(first.path()).isRegularFile();
        assertThat(first.mimeType()).isEqualTo("image/jpeg");
        assertThat(first.etag()).isEqualTo("\"thumbnail-0123456789abcdef0123\"");
        assertThat(thumbnail.getWidth()).isLessThanOrEqualTo(480);
        assertThat(thumbnail.getHeight()).isLessThanOrEqualTo(360);
        assertThat(first.path()).isNotEqualTo(source);
    }

    @Test
    void convertsOpaqueRgbaPngToCompactJpegForPublicVariant() throws Exception {
        Path source = storageRoot.resolve("2026-08/opaque-photo.png");
        Files.createDirectories(source.getParent());
        BufferedImage image = new BufferedImage(1_600, 1_000, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int r = (x * 7 + y * 3) & 0xff;
                int g = (x * 5 + y * 11) & 0xff;
                int b = (x * 13 + y * 2) & 0xff;
                image.setRGB(x, y, (0xff << 24) | (r << 16) | (g << 8) | b);
            }
        }
        ImageIO.write(image, "png", source.toFile());

        MediaAsset media = new MediaAsset();
        media.setId(99L);
        media.setMediaType("IMAGE");
        media.setStorageKey("2026-08/opaque-photo.png");
        media.setMimeType("image/png");
        media.setSha256("abcdef0123456789abcdef0123456789");

        var variant = service.getPublicVariant(media, 800);
        BufferedImage decoded = ImageIO.read(variant.path().toFile());

        assertThat(variant.mimeType()).isEqualTo("image/jpeg");
        assertThat(variant.etag()).isEqualTo("\"variant-abcdef0123456789abcd-w800\"");
        assertThat(decoded.getWidth()).isEqualTo(800);
        assertThat(Files.size(variant.path())).isLessThan(Files.size(source));
    }

    @Test
    void preservesPngFormatForTrulyTransparentPublicVariant() throws Exception {
        Path source = storageRoot.resolve("2026-08/transparent-logo.png");
        Files.createDirectories(source.getParent());
        BufferedImage image = new BufferedImage(1_200, 600, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(Color.RED);
        graphics.fillRect(100, 100, 400, 200);
        graphics.dispose();
        ImageIO.write(image, "png", source.toFile());

        MediaAsset media = new MediaAsset();
        media.setId(100L);
        media.setMediaType("IMAGE");
        media.setStorageKey("2026-08/transparent-logo.png");
        media.setMimeType("image/png");
        media.setSha256("fedcba9876543210fedcba9876543210");

        var variant = service.getPublicVariant(media, 480);
        BufferedImage decoded = ImageIO.read(variant.path().toFile());

        assertThat(variant.mimeType()).isEqualTo("image/png");
        assertThat(decoded.getWidth()).isEqualTo(480);
    }
}
