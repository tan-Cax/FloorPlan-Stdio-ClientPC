package com.example.clientpc.project;

import com.example.clientpc.common.LocalApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.Locale;
import java.util.stream.Stream;

@Component
public class ProjectStorage {

    private static final Logger log = LoggerFactory.getLogger(ProjectStorage.class);
    private static final int THUMBNAIL_MAX_WIDTH = 480;

    private final Path root;

    public ProjectStorage(@Value("${app.storage.root:./data/projects}") String root) {
        this.root = Paths.get(root).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.root);
        } catch (IOException e) {
            throw new IllegalStateException("无法创建项目存储目录: " + this.root, e);
        }
    }

    public StoredImage savePlan(String projectId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw LocalApiException.badRequest("请选择户型图文件");
        }

        String originalName = file.getOriginalFilename() == null ? "plan" : file.getOriginalFilename();
        String contentType = normalizeContentType(file.getContentType(), originalName);
        if (contentType == null) {
            throw LocalApiException.badRequest("仅支持 JPG、PNG 格式的户型图");
        }

        try {
            byte[] bytes = file.getBytes();
            BufferedImage image;
            try (ByteArrayInputStream in = new ByteArrayInputStream(bytes)) {
                image = ImageIO.read(in);
            }
            if (image == null || image.getWidth() < 50 || image.getHeight() < 50) {
                throw LocalApiException.badRequest("图片无法解析或尺寸过小");
            }

            String ext = "image/png".equals(contentType) ? "png" : "jpg";
            String fileName = "original." + ext;
            Path dir = projectDir(projectId);
            Files.createDirectories(dir);
            Files.write(
                    dir.resolve(fileName),
                    bytes,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING
            );

            String thumbnailFile = "thumbnail.png";
            writeThumbnail(image, dir.resolve(thumbnailFile));

            return new StoredImage(
                    fileName,
                    originalName,
                    contentType,
                    image.getWidth(),
                    image.getHeight(),
                    thumbnailFile
            );
        } catch (LocalApiException e) {
            throw e;
        } catch (IOException e) {
            throw new IllegalStateException("保存户型图失败", e);
        }
    }

    public Path resolve(String projectId, String fileName) {
        Path dir = projectDir(projectId);
        Path path = dir.resolve(fileName).normalize();
        if (!path.startsWith(dir)) {
            throw LocalApiException.badRequest("非法文件路径");
        }
        if (!Files.exists(path)) {
            throw LocalApiException.notFound("文件不存在");
        }
        return path;
    }

    public Path projectDirectory(String projectId) {
        return projectDir(projectId);
    }

    public void deleteProject(String projectId) {
        Path dir = projectDir(projectId);
        if (!Files.exists(dir)) {
            return;
        }

        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.warn("Failed to delete {}", path, e);
                }
            });
        } catch (IOException e) {
            log.warn("Failed to delete project directory {}", dir, e);
        }
    }

    private Path projectDir(String projectId) {
        return root.resolve(projectId).normalize();
    }

    private String normalizeContentType(String contentType, String originalName) {
        if (contentType != null) {
            String lower = contentType.toLowerCase(Locale.ROOT);
            if (lower.contains("png")) {
                return "image/png";
            }
            if (lower.contains("jpeg") || lower.contains("jpg")) {
                return "image/jpeg";
            }
        }

        String name = originalName.toLowerCase(Locale.ROOT);
        if (name.endsWith(".png")) {
            return "image/png";
        }
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        return null;
    }

    private void writeThumbnail(BufferedImage source, Path target) throws IOException {
        double scale = Math.min(1.0, (double) THUMBNAIL_MAX_WIDTH / source.getWidth());
        int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(source.getHeight() * scale));

        BufferedImage thumbnail = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = thumbnail.createGraphics();
        try {
            graphics.setRenderingHint(
                    RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR
            );
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }

        ImageIO.write(thumbnail, "png", target.toFile());
    }

    public record StoredImage(
            String fileName,
            String originalName,
            String contentType,
            int width,
            int height,
            String thumbnailFile
    ) {
    }
}
