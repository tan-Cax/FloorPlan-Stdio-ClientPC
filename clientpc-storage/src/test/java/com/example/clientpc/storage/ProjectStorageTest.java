package com.example.clientpc.storage;

import com.example.clientpc.common.LocalApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProjectStorageTest {

    @TempDir
    Path tempDir;

    private ProjectStorage storage;

    @BeforeEach
    void setUp() {
        storage = new ProjectStorage(tempDir.resolve("projects").toString());
    }

    @Test
    void savePlanStoresOriginalAndDownscaledThumbnail() throws IOException {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "floor-plan.png",
                "image/png",
                pngBytes(1000, 600)
        );

        ProjectStorage.StoredImage stored = storage.savePlan("project-1", file);

        assertThat(stored.fileName()).isEqualTo("original.png");
        assertThat(stored.originalName()).isEqualTo("floor-plan.png");
        assertThat(stored.contentType()).isEqualTo("image/png");
        assertThat(stored.width()).isEqualTo(1000);
        assertThat(stored.height()).isEqualTo(600);
        assertThat(stored.thumbnailFile()).isEqualTo("thumbnail.png");

        Path projectDir = tempDir.resolve("projects").resolve("project-1");
        assertThat(projectDir.resolve("original.png")).exists();
        BufferedImage thumbnail = ImageIO.read(projectDir.resolve("thumbnail.png").toFile());
        assertThat(thumbnail.getWidth()).isEqualTo(480);
        assertThat(thumbnail.getHeight()).isEqualTo(288);
    }

    @Test
    void savePlanKeepsJpegExtensionAndContentType() throws IOException {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "PHOTO.JPG",
                "image/jpeg",
                jpegBytes(800, 600)
        );

        ProjectStorage.StoredImage stored = storage.savePlan("project-2", file);

        assertThat(stored.fileName()).isEqualTo("original.jpg");
        assertThat(stored.contentType()).isEqualTo("image/jpeg");
        assertThat(tempDir.resolve("projects").resolve("project-2").resolve("original.jpg")).exists();
    }

    @Test
    void savePlanInfersContentTypeFromFileNameWhenRequestTypeIsGeneric() throws IOException {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "plan.PNG",
                "application/octet-stream",
                pngBytes(200, 200)
        );

        ProjectStorage.StoredImage stored = storage.savePlan("project-3", file);

        assertThat(stored.contentType()).isEqualTo("image/png");
        assertThat(stored.fileName()).isEqualTo("original.png");
    }

    @Test
    void savePlanDoesNotUpscaleSmallImages() throws IOException {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "small.png",
                "image/png",
                pngBytes(300, 150)
        );

        ProjectStorage.StoredImage stored = storage.savePlan("project-4", file);

        BufferedImage thumbnail = ImageIO.read(
                tempDir.resolve("projects").resolve("project-4").resolve("thumbnail.png").toFile()
        );
        assertThat(stored.width()).isEqualTo(300);
        assertThat(thumbnail.getWidth()).isEqualTo(300);
        assertThat(thumbnail.getHeight()).isEqualTo(150);
    }

    @Test
    void savePlanRejectsEmptyFile() {
        MockMultipartFile file = new MockMultipartFile("file", "empty.png", "image/png", new byte[0]);

        assertThatThrownBy(() -> storage.savePlan("project-1", file))
                .isInstanceOfSatisfying(LocalApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getMessage()).isEqualTo("请选择户型图文件");
                });
    }

    @Test
    void savePlanRejectsUnsupportedImageType() {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "plan.gif",
                "image/gif",
                new byte[]{1, 2, 3}
        );

        assertThatThrownBy(() -> storage.savePlan("project-1", file))
                .isInstanceOfSatisfying(LocalApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getMessage()).isEqualTo("仅支持 JPG、PNG 格式的户型图");
                });
    }

    @Test
    void savePlanRejectsUnreadableImage() {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "plan.png",
                "image/png",
                "not-an-image".getBytes()
        );

        assertThatThrownBy(() -> storage.savePlan("project-1", file))
                .isInstanceOfSatisfying(LocalApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getMessage()).isEqualTo("图片无法解析或尺寸过小");
                });
    }

    @Test
    void savePlanRejectsImageSmallerThanFiftyPixels() throws IOException {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "tiny.png",
                "image/png",
                pngBytes(49, 100)
        );

        assertThatThrownBy(() -> storage.savePlan("project-1", file))
                .isInstanceOfSatisfying(LocalApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getMessage()).isEqualTo("图片无法解析或尺寸过小");
                });
    }

    @Test
    void resolveReturnsExistingPlanFile() throws IOException {
        storage.savePlan("project-1", new MockMultipartFile(
                "file", "plan.png", "image/png", pngBytes(100, 100)
        ));

        Path resolved = storage.resolve("project-1", "original.png");

        assertThat(resolved).exists();
        assertThat(resolved.getParent().getFileName().toString()).isEqualTo("project-1");
    }

    @Test
    void resolveRejectsPathTraversal() {
        assertThatThrownBy(() -> storage.resolve("project-1", "../secret.png"))
                .isInstanceOfSatisfying(LocalApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getMessage()).isEqualTo("非法文件路径");
                });
    }

    @Test
    void resolveRejectsMissingFile() {
        assertThatThrownBy(() -> storage.resolve("project-1", "missing.png"))
                .isInstanceOfSatisfying(LocalApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(ex.getMessage()).isEqualTo("文件不存在");
                });
    }

    @Test
    void deleteProjectRemovesDirectoryAndContents() throws IOException {
        storage.savePlan("project-1", new MockMultipartFile(
                "file", "plan.png", "image/png", pngBytes(100, 100)
        ));
        Path projectDir = tempDir.resolve("projects").resolve("project-1");
        assertThat(projectDir).exists();

        storage.deleteProject("project-1");

        assertThat(projectDir).doesNotExist();
    }

    @Test
    void deleteMissingProjectIsNoOp() {
        storage.deleteProject("does-not-exist");

        assertThat(tempDir.resolve("projects")).exists();
    }

    private static byte[] pngBytes(int width, int height) throws IOException {
        return imageBytes("png", width, height);
    }

    private static byte[] jpegBytes(int width, int height) throws IOException {
        return imageBytes("jpg", width, height);
    }

    private static byte[] imageBytes(String format, int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.setColor(Color.BLUE);
            graphics.fillRect(0, 0, Math.max(1, width / 2), Math.max(1, height / 2));
        } finally {
            graphics.dispose();
        }
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, format, out);
            return out.toByteArray();
        }
    }
}
