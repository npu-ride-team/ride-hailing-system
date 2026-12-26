package cn.npu.ride;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.ObjectMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:account_test;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "RIDE_ADMIN_USERNAME=admin", "RIDE_NICKNAME_BLOCKLIST=测试拦截， SampleWord, ,"})
@AutoConfigureMockMvc
class AccountTest {
    @Autowired
    org.springframework.jdbc.core.JdbcTemplate db;
    private static final String PASSWORD = "test-password";
    @Autowired
    MockMvc http;
    @Autowired
    ObjectMapper json;
    @Autowired
    AuthService auth;

    private ResultActions request(MockHttpServletRequestBuilder builder, Map<String, String> body) throws Exception {
        return http.perform(builder.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)));
    }

    private String login(String username, String password) throws Exception {
        byte[] response = request(post("/api/auth/login"), Map.of("username", username, "password", password))
            .andExpect(status().isOk()).andExpect(jsonPath("$.user.nickname").isString())
            .andExpect(jsonPath("$.user.password_hash").doesNotExist()).andReturn().getResponse()
            .getContentAsByteArray();
        return "Bearer " + json.readTree(response).get("token").asText();
    }

    private ResultActions change(String token, String current, String next, String confirm) throws Exception {
        return request(put("/api/auth/password").header("Authorization", token),
            Map.of("currentPassword", current, "newPassword", next, "confirmPassword", confirm));
    }

    @Test
    void driverNeedsAdminReviewAndRevokedBearerCannotFallBackToDevHeaders() throws Exception {
        var driver = auth.register("await_review", PASSWORD, "DRIVER");
        String bearer = login(driver.username(), PASSWORD);
        String approval = "/api/admin/drivers/" + driver.id() + "/approve";
        http.perform(post("/api/integration/demo-driver").header("Authorization", bearer))
            .andExpect(status().isNotFound());
        http.perform(post(approval).header("Authorization", bearer)).andExpect(status().isForbidden());
        http.perform(get("/api/auth/me").header("Authorization", bearer))
            .andExpect(jsonPath("$.approved").value(false));
        auth.bootstrapAdmin("review_admin", PASSWORD);
        http.perform(post(approval).header("Authorization", login("review_admin", PASSWORD)))
            .andExpect(status().isConflict());
        IdentityFixture.submit(db, driver.id(), "陕A18290", "ECONOMY");
        request(post(approval).header("Authorization", login("review_admin", PASSWORD)),
            Map.of("applicationId", DriverDocuments.legacyApplication(driver.id()))).andExpect(status().isOk());
        http.perform(get("/api/auth/me").header("Authorization", bearer)).andExpect(jsonPath("$.approved").value(true));
        http.perform(post("/api/auth/logout").header("Authorization", bearer)).andExpect(status().isOk());
        http.perform(get("/api/order/current").header("Authorization", bearer).header("X-Dev-User-Id", driver.id())
            .header("X-Dev-Role", "DRIVER")).andExpect(status().isUnauthorized());
    }

    @Test
    void adminNameIsReservedBeforeBootstrap() throws Exception {
        http.perform(get("/api/auth/username-available").param("username", "AdMiN")).andExpect(status().isOk())
            .andExpect(jsonPath("$.available").value(false));
        request(post("/api/auth/register"), Map.of("username", "AdMiN", "role", "PASSENGER", "password", PASSWORD))
            .andExpect(status().isConflict());
    }

    @Test
    void legacyRegistrationAndUniqueConstraint() throws Exception {
        String name = "legacy_user";
        Map<String, String> registration = Map.of("username", name, "password", PASSWORD, "role", "DRIVER");
        http.perform(get("/api/auth/username-available").param("username", name)).andExpect(status().isOk())
            .andExpect(jsonPath("$.available").value(true));
        request(post("/api/auth/register"), registration).andExpect(status().isOk())
            .andExpect(jsonPath("$.nickname").value("")).andExpect(jsonPath("$.approved").value(false));
        http.perform(get("/api/auth/username-available").param("username", name)).andExpect(status().isOk())
            .andExpect(jsonPath("$.available").value(false));
        request(post("/api/auth/register"), registration).andExpect(status().isConflict())
            .andExpect(jsonPath("$.message").value("用户名已存在"));
        login(name, PASSWORD);
    }

    @Test
    void invalidRegistrationNeverCreatesAnAccount() throws Exception {
        http.perform(get("/api/auth/username-available").param("username", "a b")).andExpect(status().isBadRequest());
        for (String password : new String[] {"short", "        ", "密".repeat(25)}) {
            request(post("/api/auth/register"),
                Map.of("username", "invalid_user", "password", password, "role", "PASSENGER"))
                .andExpect(status().isBadRequest());
        }
        request(post("/api/auth/register"), Map.of("username", "invalid_user", "password", PASSWORD, "role",
            "PASSENGER", "confirmPassword", "different")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("两次输入的密码不一致"));
        for (String nickname : new String[] {"昵称\n", "a".repeat(13), "会触发测试拦截"}) {
            request(post("/api/auth/register"),
                Map.of("username", "invalid_user", "password", PASSWORD, "role", "PASSENGER", "nickname", nickname))
                .andExpect(status().isBadRequest());
        }
        http.perform(get("/api/auth/username-available").param("username", "invalid_user"))
            .andExpect(jsonPath("$.available").value(true));
    }

    @Test
    void driverNicknameCountsCodePointsAndFiltersTermsOnRegistrationAndUpdate() throws Exception {
        String name = "nickname_driver";
        String twelve = "🚗".repeat(12);
        request(post("/api/auth/register"),
            Map.of("username", name, "password", PASSWORD, "role", "DRIVER", "nickname", "甲ＳａｍｐｌｅＷｏｒｄ"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("nickname"));
        request(post("/api/auth/register"),
            Map.of("username", name, "password", PASSWORD, "role", "DRIVER", "nickname", twelve))
            .andExpect(status().isOk()).andExpect(jsonPath("$.nickname").value(twelve));
        String token = login(name, PASSWORD);
        for (String bad : new String[] {twelve + "车", "测试拦截", "xSAMPLEword", "　"}) {
            request(put("/api/auth/profile").header("Authorization", token), Map.of("nickname", bad))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.details[0].field").value("nickname"));
        }
        http.perform(get("/api/auth/me").header("Authorization", token))
            .andExpect(jsonPath("$.nickname").value(twelve));
        request(put("/api/auth/profile").header("Authorization", token), Map.of("nickname", "  车  "))
            .andExpect(status().isOk()).andExpect(jsonPath("$.nickname").value("车"));
    }

    @Test
    void registrationAndProfileUseOnlyAuthenticatedIdentity() throws Exception {
        request(post("/api/auth/register"), Map.of("username", "profile_user", "password", PASSWORD, "confirmPassword",
            PASSWORD, "role", "PASSENGER", "nickname", "小白")).andExpect(status().isOk())
            .andExpect(jsonPath("$.nickname").value("小白"));
        String token = login("profile_user", PASSWORD);
        request(put("/api/auth/profile"), Map.of("nickname", "新昵称")).andExpect(status().isUnauthorized());
        request(put("/api/auth/profile").header("Authorization", token), Map.of("nickname", "   "))
            .andExpect(status().isBadRequest());
        request(put("/api/auth/profile").header("Authorization", token),
            Map.of("nickname", "  新昵称  ", "role", "ADMIN", "username", "another")).andExpect(status().isOk())
            .andExpect(jsonPath("$.nickname").value("新昵称"));
        http.perform(get("/api/auth/me").header("Authorization", token)).andExpect(status().isOk())
            .andExpect(jsonPath("$.nickname").value("新昵称")).andExpect(jsonPath("$.username").value("profile_user"))
            .andExpect(jsonPath("$.role").value("PASSENGER"));
    }

    @Test
    void passwordChangeRevokesOnlyThatUsersSessionsAfterSuccess() throws Exception {
        auth.register("change_user", PASSWORD, "PASSENGER");
        auth.register("other_user", PASSWORD, "DRIVER");
        String first = login("change_user", PASSWORD);
        String second = login("change_user", PASSWORD);
        String other = login("other_user", PASSWORD);
        String next = "new-password";
        change(first, "incorrect", next, next).andExpect(status().isForbidden());
        change(first, PASSWORD, next, "different").andExpect(status().isBadRequest());
        change(first, PASSWORD, PASSWORD, PASSWORD).andExpect(status().isBadRequest());
        change(first, PASSWORD, next, next).andExpect(status().isOk()).andExpect(jsonPath("$.changed").value(true));
        for (String token : new String[] {first, second}) {
            http.perform(get("/api/auth/me").header("Authorization", token)).andExpect(status().isUnauthorized());
            http.perform(get("/api/orders").header("Authorization", token)).andExpect(status().isUnauthorized());
        }
        http.perform(get("/api/auth/me").header("Authorization", other)).andExpect(status().isOk());
        request(post("/api/auth/login"), Map.of("username", "change_user", "password", PASSWORD))
            .andExpect(status().isUnauthorized());
        login("change_user", next);
    }

    @Test
    void adminHasHigherPasswordMinimumAndCanStillLogInAfterRejection() throws Exception {
        auth.bootstrapAdmin("profile_admin", PASSWORD);
        String token = login("profile_admin", PASSWORD);
        change(token, PASSWORD, "abcdefgh", "abcdefgh").andExpect(status().isBadRequest());
        http.perform(get("/api/auth/me").header("Authorization", token)).andExpect(status().isOk());
    }
}
