package cn.npu.ride;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import static cn.npu.ride.ApiError.require;

/** 重新解码、去除 EXIF，原图不落入静态目录。证件内容只由本人及审核端读取。 */
@Service
public class IdentityImages {
    static final List<String> PAGES =
        List.of("identityFront", "identityBack", "licenceMain", "licenceCopy", "registrationMain", "registrationCopy");
    private static final int MAX_SIZE = 2 * 1024 * 1024;
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;
    private final JdbcTemplate db;

    public IdentityImages(JdbcTemplate db, @Value("${RIDE_DOCUMENT_KEY:}") String configured,
        @Value("${spring.datasource.url:}") String database) throws IOException {
        this.db = db;
        byte[] bytes = new byte[32];
        if (!configured.isBlank()) {
            bytes = Base64.getDecoder().decode(configured);
        } else if (database.startsWith("jdbc:h2:mem:")) {
            random.nextBytes(bytes);
        } else if (database.startsWith("jdbc:h2:file:")) {
            Path file = Path.of("data", "private", "documents.key");
            if (!Files.exists(file)) {
                Files.createDirectories(file.getParent());
                random.nextBytes(bytes);
                Files.write(file, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
                    Files.setPosixFilePermissions(file,
                        java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                }
            }
            bytes = Files.readAllBytes(file);
        } else {
            // 外部数据库未配置密钥时仍可运行既有业务，拒绝上传或读取加密证件。
            key = null;
            return;
        }
        if (bytes.length != 32) {
            throw new IllegalStateException("证件密钥需为 32 字节");
        }
        key = new SecretKeySpec(bytes, "AES");
    }

    byte[] encrypt(long owner, String purpose, byte[] bytes) {
        return transform(owner, purpose, bytes, Cipher.ENCRYPT_MODE);
    }

    byte[] decrypt(long owner, String purpose, byte[] bytes) {
        return transform(owner, purpose, bytes, Cipher.DECRYPT_MODE);
    }

    private byte[] transform(long owner, String purpose, byte[] bytes, int mode) {
        require(key != null, 503, "请先在主机配置证件存储密钥");
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] iv = new byte[12];
            if (mode == Cipher.ENCRYPT_MODE) {
                random.nextBytes(iv);
            } else {
                ByteBuffer.wrap(bytes).get(iv);
            }
            cipher.init(mode, key, new GCMParameterSpec(128, iv));
            cipher.updateAAD((owner + "/" + purpose).getBytes(StandardCharsets.UTF_8));
            if (mode == Cipher.DECRYPT_MODE) {
                return cipher.doFinal(bytes, iv.length, bytes.length - iv.length);
            }
            byte[] result = cipher.doFinal(bytes);
            return ByteBuffer.allocate(iv.length + result.length).put(iv).put(result).array();
        } catch (GeneralSecurityException e) {
            throw new ApiError.Failure(503, "证件暂时无法读取，请联系管理员核对主机密钥");
        }
    }

    static byte[] jpeg(String image, boolean avatar) {
        require(image != null && image.length() <= MAX_SIZE * 4 / 3 + 64, 400, "每张图片不得超过 2 MB");
        require(image.startsWith("data:image/jpeg;base64,") || image.startsWith("data:image/png;base64,"), 400,
            "仅接受 JPG 或 PNG 文件");
        try {
            byte[] input = Base64.getDecoder().decode(image.substring(image.indexOf(',') + 1));
            require(input.length <= MAX_SIZE, 400, "每张图片不得超过 2 MB");
            try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(input))) {
                var readers = ImageIO.getImageReaders(stream);
                require(readers.hasNext(), 400, "图片无法识别");
                var reader = readers.next();
                try {
                    reader.setInput(stream, true, true);
                    String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                    require(image.startsWith("data:image/" + format + ";"), 400, "格式与图片不符");
                    int w = reader.getWidth(0), h = reader.getHeight(0);
                    require(w >= 64 && h >= 64 && w <= 6000 && h <= 6000 && (long)w * h <= 14000000L, 400,
                        "图片尺寸不合适，请换用清晰的照片");
                    require(!avatar || w == h, 400, "请将头像裁剪为正方形");
                    var source = reader.read(0);
                    double scale = Math.min(1, (avatar ? 512.0 : 2000.0) / Math.max(w, h));
                    var output = new BufferedImage((int)(w * scale), (int)(h * scale), BufferedImage.TYPE_INT_RGB);
                    var graphics = output.createGraphics();
                    try {
                        graphics.drawImage(source, 0, 0, output.getWidth(), output.getHeight(), null);
                    } finally {
                        graphics.dispose();
                    }
                    var bytes = new ByteArrayOutputStream();
                    ImageIO.write(output, "jpeg", bytes);
                    return bytes.toByteArray();
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new ApiError.Failure(400, "图片无效，请重新选择");
        }
    }

    // The caller holds the user lock. Compare only the current avatar, never a retired image.
    Optional<String> saveChangedAvatar(long userId, String image) {
        byte[] bytes = jpeg(image, true);
        var current = db.queryForList("""
            SELECT x.photo FROM ride_identity i
            JOIN ride_images x ON x.id=i.avatar_id AND x.owner_id=i.user_id AND x.purpose='avatar'
            WHERE i.user_id=? FOR UPDATE
            """, byte[].class, userId);
        if (!current.isEmpty() && Arrays.equals(bytes, current.getFirst())) {
            return Optional.empty();
        }
        return Optional.of(insert(userId, "avatar", bytes));
    }

    String save(long userId, String purpose, String image) {
        boolean avatar = "avatar".equals(purpose);
        byte[] bytes = jpeg(image, avatar);
        if (!avatar) {
            db.update("DELETE FROM ride_images WHERE owner_id=? AND purpose=?", userId, purpose);
            bytes = encrypt(userId, purpose, bytes);
        }
        return insert(userId, purpose, bytes);
    }

    private String insert(long userId, String purpose, byte[] bytes) {
        String id = UUID.randomUUID().toString();
        db.update("INSERT INTO ride_images(id,owner_id,purpose,photo) VALUES(?,?,?,?)", id, userId, purpose, bytes);
        return id;
    }

    byte[] get(String id, AuthService.User viewer, boolean avatar) {
        return db.query("SELECT owner_id,purpose,photo FROM ride_images WHERE id=?", (r, n) -> {
            long owner = r.getLong("owner_id");
            String purpose = r.getString("purpose");
            require("avatar".equals(purpose) == avatar, 404, "图片不存在");
            if (avatar) {
                if (viewer.id() != owner && !"ADMIN".equals(viewer.role())) {
                    require(!db.queryForList("""
                        SELECT i.user_id FROM ride_identity i LEFT JOIN ride_privacy p ON p.user_id=i.user_id
                        WHERE i.user_id=? AND i.avatar_id=? AND COALESCE(p.visible_avatar,TRUE)=TRUE
                        """, owner, id).isEmpty(), 404, "图片不存在");
                }
                return r.getBytes("photo");
            }
            require(viewer.id() == owner || "ADMIN".equals(viewer.role()), 403, "无权查看证件");
            return decrypt(owner, purpose, r.getBytes("photo"));
        }, id).stream().findFirst().orElseThrow(() -> new ApiError.Failure(404, "图片不存在"));
    }
}
