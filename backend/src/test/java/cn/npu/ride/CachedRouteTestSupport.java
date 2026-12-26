package cn.npu.ride;

import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 仅给独立 H2 测试库准备地图供应商的路线结果。报价、建单、派单和支付走正常 HTTP 接口。 */
abstract class CachedRouteTestSupport extends CachedRouteFixture {
    @Autowired
    private MockMvc routeHttp;
    @Autowired
    private ObjectMapper routeJson;

    Map<String, String> quoteRoute(String token, String city, String routeId) throws Exception {
        var response =
            routeHttp
                .perform(post("/api/order/quote").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                    .content(routeJson
                        .writeValueAsBytes(Map.of("routeId", routeId, "cityCode", city, "carType", "ECONOMY"))))
                .andExpect(status().isOk()).andReturn().getResponse();
        String id = routeJson.readTree(response.getContentAsByteArray()).path("data").get("quoteId").asText();
        return Map.of("quoteId", id, "routeId", routeId, "carType", "ECONOMY", "originAddress", "甲站", "destAddress",
            "乙站");
    }

    JsonNode placeOrder(String token, Map<String, String> booking) throws Exception {
        var response = routeHttp
            .perform(
                post("/api/order/add").header("Authorization", token).header("Idempotency-Key", booking.get("quoteId"))
                    .contentType(MediaType.APPLICATION_JSON).content(routeJson.writeValueAsBytes(booking)))
            .andExpect(status().isOk()).andReturn().getResponse();
        return routeJson.readTree(response.getContentAsByteArray()).get("data");
    }

    JsonNode placeOrder(String token, String city, double lng, double lat) throws Exception {
        var route = cacheRoute(lng, lat, lng, lat + 0.01, 5000, 600);
        return placeOrder(token, quoteRoute(token, city, route));
    }

    JsonNode bookTrip(String token) throws Exception {
        var route = cacheRoute(108.940174, 34.341568, 108.948874, 34.351068, 5000, 600);
        return placeOrder(token, quoteRoute(token, "XIAN", route));
    }

    JsonNode payOrder(String token, String orderId, int expected) throws Exception {
        var response = routeHttp
            .perform(post("/api/finance/orders/" + orderId + "/payments").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(routeJson.writeValueAsBytes(
                    Map.of("channel", "WECHAT", "outcome", "SUCCESS", "requestKey", "trip-" + orderId))))
            .andExpect(status().is(expected)).andReturn().getResponse();
        return routeJson.readTree(response.getContentAsByteArray());
    }
}
