package cn.npu.ride;

import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class IdentityController {
    private final AuthService auth;
    private final PhoneCodes codes;
    private final IdentityImages images;
    private final IdentityProfileService profiles;

    public IdentityController(AuthService auth, PhoneCodes codes, IdentityImages images,
        IdentityProfileService profiles) {
        this.auth = auth;
        this.codes = codes;
        this.images = images;
        this.profiles = profiles;
    }

    public record Phone(String phone, String code, String role) {
    }

    public record Photo(String image) {
    }

    public record Contact(@NotBlank @Size(max = 40) String name, @NotBlank @Email @Size(max = 120) String email) {
    }

    public record Profile(String phone, String name, String email, String avatarId, boolean hasPassword) {
    }

    @PostMapping("/auth/sms/send")
    public Map<String, Integer> send(@RequestBody Phone request) {
        codes.send(request.phone(), "LOGIN");
        return Map.of("retrySeconds", 60, "expiresIn", 300);
    }

    @PostMapping("/auth/sms/login")
    public Object login(@RequestBody Phone request) {
        codes.consume(request.phone(), "LOGIN", request.code());
        return auth.loginByPhone(request.phone(), request.role());
    }

    @GetMapping("/identity")
    public Profile profile(@RequestHeader(value = "Authorization", required = false) String bearer) {
        return profiles.profile(bearer);
    }

    static void ensure(JdbcTemplate db, long id) {
        IdentityProfileService.ensure(db, id);
    }

    @PostMapping("/identity/phone/send")
    public Object sendBinding(@RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestBody Phone request) {
        return profiles.sendBinding(bearer, request);
    }

    @PutMapping("/identity/phone")
    public Object bind(@RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestBody Phone request) {
        return profiles.bind(bearer, request);
    }

    @PutMapping("/identity/admin-contact")
    public Profile contact(@RequestHeader(value = "Authorization", required = false) String bearer,
        @Valid @RequestBody Contact request) {
        return profiles.contact(bearer, request);
    }

    @PutMapping("/identity/avatar")
    public Profile avatar(@RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestBody Photo request) {
        return profiles.avatar(bearer, request);
    }

    @GetMapping("/identity/{kind:avatars|documents}/{id}")
    public ResponseEntity<byte[]> image(@RequestHeader(value = "Authorization", required = false) String bearer,
        @PathVariable String kind, @PathVariable String id) {
        var viewer = auth.user(bearer);
        byte[] data = images.get(id, viewer, kind.equals("avatars"));
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options", "nosniff").body(data);
    }

    public record Enable(@jakarta.validation.constraints.NotNull Boolean enabled) {
    }

    @PutMapping("/admin/passengers/{id}/access")
    public Object access(@RequestHeader(value = "Authorization", required = false) String bearer, @PathVariable long id,
        @Valid @RequestBody Enable request) {
        return profiles.access(bearer, id, request);
    }
}
