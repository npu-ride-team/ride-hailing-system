package cn.npu.ride;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:ride_test;MODE=MySQL;DB_CLOSE_DELAY=-1"})
class OrderFlowTest {
    @Autowired AuthService auth; @Autowired OrderService orders; @Autowired JdbcTemplate db;
    AuthService.User passenger,driver,other;
    @BeforeEach void setup(){db.update("DELETE FROM ride_events");db.update("DELETE FROM ride_orders");db.update("DELETE FROM ride_users");passenger=auth.register("passenger","test-password","PASSENGER");driver=auth.register("driverone","test-password","DRIVER");other=auth.register("drivertwo","test-password","DRIVER");db.update("UPDATE ride_users SET approved=TRUE,online=TRUE WHERE role='DRIVER'");driver=auth.find(driver.id());other=auth.find(other.id());}
    long create(){return ((Number)orders.create(passenger,"西安","学校","地铁站",new BigDecimal("5")).get("id")).longValue();}
    @Test void fullFlowAndPaymentIdempotency(){long id=create();assertEquals(new BigDecimal("14.00"),orders.detail(passenger,id).get("amount"));orders.action(driver,id,"accept");assertThrows(ApiError.Failure.class,()->orders.action(passenger,id,"pay"));for(String action:List.of("arrive","start","finish","request-payment"))orders.action(driver,id,action);assertEquals("PAID",orders.action(passenger,id,"pay").get("status"));orders.action(passenger,id,"pay");assertEquals(7,orders.events(passenger,id).size());}
    @Test void competingDriversOnlyOneWins()throws Exception{long id=create();ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch start=new CountDownLatch(1);try{var fs=new ArrayList<Future<Boolean>>();for(var d:List.of(driver,other))fs.add(pool.submit(()->{start.await();try{orders.action(d,id,"accept");return true;}catch(ApiError.Failure e){assertEquals(409,e.status);return false;}}));start.countDown();int wins=0;for(var f:fs)if(f.get(10,TimeUnit.SECONDS))wins++;assertEquals(1,wins);}finally{pool.shutdownNow();}}
    @Test void ownershipApprovalAndActiveOrderGuards(){long id=create();assertThrows(ApiError.Failure.class,()->orders.detail(other,id));assertThrows(ApiError.Failure.class,()->create());db.update("UPDATE ride_users SET approved=FALSE WHERE id=?",driver.id());assertThrows(ApiError.Failure.class,()->orders.action(auth.find(driver.id()),id,"accept"));orders.action(passenger,id,"cancel");assertThrows(ApiError.Failure.class,()->orders.action(other,id,"accept"));assertTrue(create()>id);}
    @Test void driverCannotTakeTwoActiveOrders(){long first=create();orders.action(driver,first,"accept");var p=auth.register("passengertwo","test-password","PASSENGER");long second=((Number)orders.create(p,"西安","学校","车站",new BigDecimal("6")).get("id")).longValue();assertThrows(ApiError.Failure.class,()->orders.action(driver,second,"accept"));assertThrows(ApiError.Failure.class,()->orders.online(driver,false));}
}
