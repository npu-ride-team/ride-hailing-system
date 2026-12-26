package cn.npu.ride;

import java.time.Clock;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import com.rh.common.geo.GeoMath;
import com.rh.dispatch.config.DispatchProperties;
import com.rh.dispatch.domain.port.OrderBrief;
import com.rh.dispatch.domain.port.OrderPort;
import com.rh.dispatch.domain.service.TrackService;
import com.rh.dispatch.infra.persistence.LocationRepository;
import com.rh.web3.AuthContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LongTrackTest {
    @Test
    void samplesEntireJourneyAndIncludesLatestFix() {
        var db = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:long_track;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", ""));
        db.execute("""
            CREATE TABLE t_driver_location AS
            SELECT '2' driver_id, 'ride' order_id, 'XIAN' city_code, x seq,
                   108.0+x*0.00001 lng, 34.0 lat, CASE WHEN x=10002 THEN 999 ELSE 8 END accuracy_m,
                   DATEADD('SECOND',x,TIMESTAMP '2026-12-01 00:00:00') collected_at
            FROM SYSTEM_RANGE(1,10002) AS samples(x)
            """);
        var orders = mock(OrderPort.class);
        when(orders.findById("ride")).thenReturn(Optional.of(new OrderBrief("ride", 5, "IN_PROGRESS", "行程中", 3, "1",
            "2", "XIAN", null, null, null, null, null, null, null)));
        var settings = new DispatchProperties();
        var service = new TrackService(new LocationRepository(db, Clock.systemUTC()), orders, settings);
        var user = new AuthContext("1", "PASSENGER", "passenger");
        var view = service.track(user, "ride");
        assertTrue(view.sampled());
        assertEquals(10001, view.totalPoints());
        assertEquals(500, view.points().size());
        assertEquals("108.000010", view.points().getFirst().lng());
        assertEquals("108.100010", view.points().getLast().lng());
        assertEquals(10000, view.durationSeconds());
        assertEquals(Math.round(10000 * GeoMath.distanceMeters(108, 34, 108.00001, 34)), view.distanceMeters());
        var measurement = service.measurement("ride");
        assertEquals("ride:10001:10001", measurement.measurementRef());
        assertEquals(view.distanceMeters(), measurement.distanceMeters());
        assertFalse(service.measurement("none").available());
        settings.setTrackMaxPoints(1);
        assertEquals(view.points().getLast(), service.track(user, "ride").points().getFirst());
    }
}
