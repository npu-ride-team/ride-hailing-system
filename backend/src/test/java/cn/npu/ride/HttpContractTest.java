package cn.npu.ride;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.http.MediaType;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:http_test;MODE=MySQL;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
class HttpContractTest {
    @Autowired MockMvc http;
    @Test void healthAndAnonymousProtection()throws Exception{
        http.perform(get("/api/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        http.perform(get("/api/orders")).andExpect(status().isUnauthorized());
        http.perform(get("/")).andExpect(status().isOk());
    }
    @Test void registrationRejectsPrivilegeEscalationAndBadInput()throws Exception{
        http.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"eviladmin\",\"password\":\"long-password\",\"role\":\"ADMIN\"}")).andExpect(status().isBadRequest());
        http.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"a\",\"password\":\"x\",\"role\":\"DRIVER\"}")).andExpect(status().isBadRequest());
        http.perform(post("/api/orders").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
    }
}
