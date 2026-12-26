package cn.npu.ride;

import java.util.HashSet;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
    properties = {"spring.datasource.url=jdbc:h2:mem:guide_search;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.data.redis.port=1"})
@Transactional
class GuideSearchTest {
    @Autowired
    GuideService guides;
    @Autowired
    ObjectMapper json;

    private void add(String category, String title, String content, boolean faq, boolean published) {
        guides.save(1L, new WorkspaceController.Guide(null, category, title, content, faq, published, 0));
    }

    private JsonNode search(boolean admin, String keyword, String category, boolean faq, int page) {
        return json.valueToTree(guides.list(admin, keyword, category, faq, page));
    }

    @Test
    void searchesAllFieldsWithoutTreatingUserTextAsPatterns() {
        add("GuideLab地图", "TripRoute 查询", "检查 GPSFix 和 100%_A\\B", true, true);
        add("GuideLab地图", "预约用车", "检查 100XXA\\B", false, true);
        for (String query : List.of("  TRIProute ", "  gpsFIX  ", "%_", "100%_a\\b")) {
            var result = search(false, query, "  guidelab地图 ", false, 0);
            assertEquals(1, result.get("total").asInt(), query);
            assertEquals("TripRoute 查询", result.at("/items/0/title").asText());
        }
        assertEquals(2, search(false, " LAB地图 ", "", false, 0).get("total").asInt());
        assertEquals(2, search(false, "  ", "GuideLab地图", false, 0).get("total").asInt());
        assertEquals(1, search(false, "GuideLab", "", true, 0).get("total").asInt());
    }

    @Test
    void draftOnlyCategoryIsHiddenFromReaderResultsCountsAndChoices() {
        add("DraftLab草稿", "待确认", "DraftLab 分类", true, false);
        add("GuideLab公开", "DraftLab 提示", "已发布", true, true);
        var reader = search(false, "draftLAB", "", true, 0);
        assertEquals(1, reader.get("total").asInt());
        assertEquals(1, reader.get("items").size());
        assertTrue(reader.at("/items/0/published").asBoolean());
        assertFalse(reader.get("categories").toString().contains("DraftLab草稿"));
        assertEquals(0, search(false, "draftlab", "DraftLab草稿", false, 0).get("total").asInt());
        var admin = search(true, "draftLAB", "", true, 0);
        assertEquals(2, admin.get("total").asInt());
        assertEquals(2, admin.get("items").size());
        assertTrue(admin.get("categories").toString().contains("DraftLab草稿"));
    }

    @Test
    void countUsesSameFiltersOnEveryPageIncludingBeyondTheLastOne() {
        for (int i = 0; i < 11; i++) {
            add("GuideLab分页", "常见问题 " + i, "FareRule 核对", true, true);
        }
        add("GuideLab分页", "常规说明", "FareRule 核对", false, true);
        add("GuideLab分页", "未发布", "FareRule 核对", true, false);
        add("GuideLab分页", "其他问题", "行程回放", true, true);
        add("GuideLab其他", "常见问题", "FareRule 核对", true, true);
        var seen = new HashSet<Long>();
        for (int page = 0; page < 3; page++) {
            var result = search(false, "farerule", "GuideLab分页", true, page);
            assertEquals(11, result.get("total").asInt());
            assertEquals(page == 0, result.get("more").asBoolean());
            assertEquals(List.of(10, 1, 0).get(page).intValue(), result.get("items").size());
            for (var item : result.get("items")) {
                assertTrue(seen.add(item.get("id").asLong()));
                assertTrue(item.get("faq").asBoolean());
                assertTrue(item.get("published").asBoolean());
            }
        }
        assertEquals(11, seen.size());
        var last = search(false, "farerule", "GuideLab分页", false, 1);
        assertEquals(12, last.get("total").asInt());
        assertFalse(last.at("/items/1/faq").asBoolean());
    }
}
