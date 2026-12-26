package cn.npu.payment;

import java.sql.Timestamp;
import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WalletHistoryTest extends FundsTestSupport {
    private static final String LEDGER = "/api/finance/ledger/page";
    private static final String WITHDRAWALS = "/api/finance/withdrawals/page";
    private static final Instant MIDNIGHT = Instant.parse("2026-12-12T16:00:00Z");
    private static final String DATE = "2026-12-13";
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void setUp() {
        when(peers.identity("admin")).thenReturn(admin);
        when(peers.identity("driver")).thenReturn(new Peers.Actor(driver, "DRIVER"));
        when(peers.identity("other")).thenReturn(new Peers.Actor(driver + 1, "DRIVER"));
        when(peers.identity("passenger")).thenReturn(passenger);
        wallets.wallet(driver);
        wallets.wallet(driver + 1);
    }

    private JsonNode page(MockHttpServletRequestBuilder request, String role) throws Exception {
        return json.readTree(api.perform(request.header("Authorization", role)).andExpect(status().isOk()).andReturn()
            .getResponse().getContentAsByteArray());
    }

    private void entry(long owner, String kind, String ref, long fen, Instant time) {
        store.db.update("INSERT INTO entries(owner_id,kind,reference_id,delta_fen,created_at) VALUES(?,?,?,?,?)", owner,
            kind, ref, fen, Timestamp.from(time));
    }

    private void addWithdrawal(long owner, String id, String status, Instant createdAt) {
        store.db.update("""
            INSERT INTO withdrawals(id,owner_id,amount_fen,account_label,status,request_key,created_at)
            VALUES(?,?,100,'private',?,?,?)
            """, id, owner, status, id, Timestamp.from(createdAt));
    }

    @Test
    void shanghaiDayAndKindApplyBeforePaginationButChangeIncludesHolds() throws Exception {
        entry(driver, "INCOME", "before", 100, MIDNIGHT.minusMillis(1));
        for (int i = 0; i < 101; i++) {
            entry(driver, "INCOME", "row-" + i, 10, MIDNIGHT);
        }
        entry(driver, "WITHDRAW_HOLD", "last", -500, MIDNIGHT.plusSeconds(86400).minusMillis(1));
        entry(driver, "INCOME", "after", 100, MIDNIGHT.plusSeconds(86400));
        entry(driver + 1, "INCOME", "private", 1000, MIDNIGHT);
        var first = page(get(LEDGER).param("date", DATE).param("kind", "INCOME").param("size", "100"), "driver");
        assertThat(first.path("items").size()).isEqualTo(100);
        assertThat(first.at("/items/0/referenceId").asText()).isEqualTo("row-100");
        assertThat(first.path("balanceChangeFen").asLong()).isEqualTo(510);
        assertThat(first.path("date").asText()).isEqualTo(DATE);
        assertThat(page(get("/api/finance/summary").param("date", DATE), "driver").path("netIncomeFen").asLong())
            .isEqualTo(1010);
        entry(driver, "INCOME", "new", 50, MIDNIGHT);
        var last = page(
            get(LEDGER).param("date", DATE).param("kind", "INCOME").param("cursor", first.path("nextCursor").asText()),
            "driver");
        assertThat(last.path("items").size()).isOne();
        assertThat(last.at("/items/0/referenceId").asText()).isEqualTo("row-0");
        assertThat(last.path("nextCursor").isNull()).isTrue();
        var other = page(get(LEDGER).param("date", DATE).param("ownerId", Long.toString(driver)), "other");
        assertThat(other.path("items").size()).isOne();
        assertThat(other.at("/items/0/referenceId").asText()).isEqualTo("private");
        assertThat(page(get("/api/finance/ledger"), "driver").isArray()).isTrue();
    }

    @Test
    void olderPendingAndStuckPayoutStayVisibleRegardlessOfSearch() throws Exception {
        var now = Instant.now();
        var old = now.minusSeconds(7200);
        for (int i = 0; i < 101; i++) {
            addWithdrawal(driver, "w-" + i, "PAID", now);
        }
        addWithdrawal(driver, "old", "PENDING", old);
        addWithdrawal(driver + 1, "other", "PENDING", now);
        addWithdrawal(driver, "late", "PROCESSING", old);
        addWithdrawal(driver, "newly-approved", "PROCESSING", old);
        for (String id : new String[] {"late", "newly-approved"}) {
            store.db.update("""
                INSERT INTO fund_audit(operation,reference_id,source,to_status,created_at)
                VALUES('WITHDRAWAL',?,'ADMIN','PROCESSING',?)
                """, id, Timestamp.from(id.equals("late") ? old : now));
        }
        var adminRows = page(get(WITHDRAWALS).param("status", "PAID").param("size", "100"), "admin");
        assertThat(adminRows.path("items").size()).isEqualTo(100);
        assertThat(adminRows.at("/alerts/pending").asInt()).isOne();
        assertThat(adminRows.at("/alerts/processing").asInt()).isOne();
        assertThat(adminRows.at("/alerts/minutes").asInt()).isEqualTo(30);
        var pending = page(get(WITHDRAWALS).param("status", "PENDING").param("overdue", "true"), "admin");
        assertThat(pending.path("items").size()).isOne();
        assertThat(pending.at("/items/0/id").asText()).isEqualTo("old");
        var payouts = page(get(WITHDRAWALS).param("status", "PROCESSING").param("overdue", "true"), "admin");
        assertThat(payouts.path("items").size()).isOne();
        assertThat(payouts.at("/items/0/id").asText()).isEqualTo("late");
        var first = page(get(WITHDRAWALS).param("status", "PAID").param("size", "100"), "driver");
        assertThat(first.path("alerts").isNull()).isTrue();
        assertThat(first.at("/items/0").has("accountLabel")).isFalse();
        assertThat(first.at("/items/0").has("requestKey")).isFalse();
        var next =
            page(get(WITHDRAWALS).param("status", "PAID").param("cursor", first.path("nextCursor").asText()), "driver");
        assertThat(next.path("items").size()).isOne();
        assertThat(next.at("/items/0/id").asText()).isEqualTo("w-0");
        assertThat(next.path("nextCursor").isNull()).isTrue();
        assertThat(page(get(WITHDRAWALS).param("id", "other"), "driver").path("items").size()).isZero();
        assertThat(page(get(WITHDRAWALS).param("id", "other"), "admin").path("items").size()).isOne();
        assertThat(page(get("/api/finance/withdrawals"), "driver").isArray()).isTrue();
    }

    @Test
    void invalidAccessAndFiltersAreRejected() throws Exception {
        for (String path : new String[] {LEDGER, WITHDRAWALS}) {
            api.perform(get(path).header("Authorization", "passenger")).andExpect(status().isForbidden());
            for (String size : new String[] {"0", "101"}) {
                api.perform(get(path).header("Authorization", "driver").param("size", size))
                    .andExpect(status().isBadRequest());
            }
            api.perform(get(path).header("Authorization", "driver").param("cursor", "abc"))
                .andExpect(status().isBadRequest());
        }
        api.perform(get(LEDGER).header("Authorization", "admin")).andExpect(status().isForbidden());
        api.perform(get(LEDGER).header("Authorization", "driver").param("kind", "INVALID"))
            .andExpect(status().isBadRequest());
        api.perform(get(LEDGER).header("Authorization", "driver").param("date", "bad"))
            .andExpect(status().isBadRequest());
        api.perform(get(WITHDRAWALS).header("Authorization", "driver").param("overdue", "true"))
            .andExpect(status().isForbidden());
        api.perform(get(WITHDRAWALS).header("Authorization", "admin").param("status", "INVALID"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void migrationResumesAfterPartialIndexCreation() throws Exception {
        store.db.update("DELETE FROM fund_schema_versions WHERE version_id=9");
        store.db.execute("DROP INDEX ix_entries_owner_time ON entries");
        migrations.migrate();
        assertThat(store.count("SELECT COUNT(*) FROM fund_schema_versions WHERE version_id=9")).isOne();
    }
}
