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
 * Callers build the file name from numbers only, so a path cannot leave the folder.
 */
@Component
public class PngStore {

    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
    private static final int MAX_BYTES = 20 * 1024 * 1024;

    private final Path dir;

    public PngStore(@Value("${storage.images-dir:storage/images}") String dir) {
        this.dir = Path.of(dir);
    }

    /** Replaces the picture if it exists. 400 INVALID_IMAGE unless a PNG of 20MB or less. */
    public void save(String name, byte[] png) {
        if (png.length > MAX_BYTES || png.length < PNG_SIGNATURE.length
                || !Arrays.equals(Arrays.copyOf(png, PNG_SIGNATURE.length), PNG_SIGNATURE)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IMAGE", "20MB 이하의 PNG 파일이어야 합니다.",
                    Map.of("bytes", png.length));
        }
        try {
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, "upload-", ".tmp");
            Files.write(tmp, png);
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
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(Files.readAllBytes(file));
    }
}
