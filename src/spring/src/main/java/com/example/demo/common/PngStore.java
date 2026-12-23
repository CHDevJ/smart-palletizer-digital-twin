package com.example.demo.common;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Map;

/**
 * Pictures from Unreal (DT-42, DT-45), kept as files on the backend PC, not in the DB.
 * PNG, plus JPG for the stacking scenes (DT-63); a file served from here gets its type from its extension.
 * Callers build the file name from numbers only, so a path cannot leave the folder.
 */
@Component
public class PngStore {

    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
    private static final byte[] JPEG_SIGNATURE = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final int MAX_BYTES = 20 * 1024 * 1024;

    private final Path dir;

    public PngStore(@Value("${storage.images-dir:storage/images}") String dir) {
        this.dir = Path.of(dir);
    }

    /** Replaces the picture if it exists. 400 INVALID_IMAGE unless a PNG of 20MB or less. */
    public void save(String name, byte[] png) {
        check(png, PNG_SIGNATURE, "PNG");
        write(name, png);
    }

    /** Same as {@link #save} for a JPG (stacking scenes, DT-63). Name it *.jpg so {@link #get} serves it as JPG. */
    public void saveJpeg(String name, byte[] jpg) {
        check(jpg, JPEG_SIGNATURE, "JPG");
        write(name, jpg);
    }

    private static void check(byte[] image, byte[] signature, String format) {
        if (image.length > MAX_BYTES || image.length < signature.length
                || !Arrays.equals(Arrays.copyOf(image, signature.length), signature)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE", "20MB 이하의 " + format + " 파일이어야 합니다.",
                    Map.of("bytes", image.length));
        }
    }

    private void write(String name, byte[] image) {
        try {
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, "upload-", ".tmp");
            Files.write(tmp, image);
            Files.move(tmp, dir.resolve(name), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("saving image " + name + " failed", e);
        }
    }

    /** 404 IMAGE_NOT_FOUND with {@code details} until the picture is uploaded. */
    public ResponseEntity<byte[]> get(String name, Map<String, Object> details) throws IOException {
        Path file = dir.resolve(name);
        if (!Files.exists(file)) {
            throw ApiException.notFound("IMAGE_NOT_FOUND", "아직 올라온 사진이 없습니다.", details);
        }
        MediaType type = name.endsWith(".jpg") ? MediaType.IMAGE_JPEG : MediaType.IMAGE_PNG;
        return ResponseEntity.ok().contentType(type).body(Files.readAllBytes(file));
    }
}
