package cn.npu.ride;

import java.math.BigDecimal;
import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import static cn.npu.ride.AuthService.role;
import static cn.npu.ride.ApiError.require;

@RestController
@RequestMapping("/api")
public class RideController {
    private final AuthService auth;private final OrderService orders;private final JdbcTemplate db;
    public RideController(AuthService auth,OrderService orders,JdbcTemplate db){this.auth=auth;this.orders=orders;this.db=db;}
    public record Register(@NotBlank @Pattern(regexp="[a-zA-Z0-9_]{3,40}") String username,@NotBlank @Size(min=8,max=72) String password,@NotBlank String role){}
    public record Login(@NotBlank @Size(max=40) String username,@NotBlank @Size(max=72) String password){}
    public record NewOrder(@NotBlank @Size(max=40) String city,@NotBlank @Size(max=120) String origin,@NotBlank @Size(max=120) String destination,@NotNull @DecimalMin("0.1") @DecimalMax("200") @Digits(integer=3,fraction=2) BigDecimal distanceKm){}
    public record Online(@NotNull Boolean online){}
    public record QuotedOrder(@NotBlank @Size(max=36) String quoteId,@NotBlank @Size(max=120) String origin,@NotBlank @Size(max=120) String destination){}
    @PostMapping("/quoted-orders") public Object quotedOrder(@RequestHeader(value="Authorization",required=false)String a,@Valid @RequestBody QuotedOrder r){return orders.createQuoted(auth.user(a),r.quoteId(),r.origin(),r.destination());}
    @GetMapping("/health") public Object health(){db.queryForObject("SELECT 1",Integer.class);return Map.of("status","UP","mode","local-integration","payment","SIMULATED");}
    @PostMapping("/auth/register") public Object register(@Valid @RequestBody Register r){return auth.register(r.username(),r.password(),r.role());}
    @PostMapping("/auth/login") public Object login(@Valid @RequestBody Login r){return auth.login(r.username(),r.password());}
    @PostMapping("/auth/logout") public void logout(@RequestHeader(value="Authorization",required=false)String a){auth.logout(a);}
    @GetMapping("/auth/me") public Object me(@RequestHeader(value="Authorization",required=false)String a){return auth.user(a);}
    @GetMapping("/fare/estimate") public Object estimate(@RequestHeader(value="Authorization",required=false)String a,@RequestParam BigDecimal distanceKm){auth.user(a);return Map.of("amount",orders.estimate(distanceKm),"simulated",true,"rule","起步10元含3公里，超出每公里2元");}
    @PostMapping("/orders") public Object create(@RequestHeader(value="Authorization",required=false)String a,@Valid @RequestBody NewOrder r){return orders.create(auth.user(a),r.city(),r.origin(),r.destination(),r.distanceKm());}
    @GetMapping("/orders") public Object list(@RequestHeader(value="Authorization",required=false)String a){return orders.list(auth.user(a));}
    @GetMapping("/orders/available") public Object available(@RequestHeader(value="Authorization",required=false)String a){return orders.available(auth.user(a));}
    @GetMapping("/orders/{id}") public Object detail(@RequestHeader(value="Authorization",required=false)String a,@PathVariable long id){return orders.detail(auth.user(a),id);}
    @GetMapping("/orders/{id}/events") public Object events(@RequestHeader(value="Authorization",required=false)String a,@PathVariable long id){return orders.events(auth.user(a),id);}
    @PostMapping("/orders/{id}/{action}") public Object action(@RequestHeader(value="Authorization",required=false)String a,@PathVariable long id,@PathVariable String action){var actor = auth.user(a);
        require(db.queryForList("SELECT order_id FROM ride_booking WHERE order_id=?",id).isEmpty(),409,"请使用统一订单接口操作叫车订单");
        if (!"pay".equals(action)) {
            require(db.queryForList("SELECT id FROM t_dispatch_task WHERE order_id=?",Long.toString(id)).isEmpty(),
                    409,"派单行程请使用统一订单接口");
        }
        return orders.action(actor,id,action);}
    @PutMapping("/driver/online") public Object online(@RequestHeader(value="Authorization",required=false)String a,@Valid @RequestBody Online r){orders.online(auth.user(a),r.online());return auth.user(a);}
    @GetMapping("/admin/drivers") public Object drivers(@RequestHeader(value="Authorization",required=false)String a){role(auth.user(a),"ADMIN");return db.queryForList("SELECT id,username,approved,online FROM ride_users WHERE role='DRIVER' ORDER BY id");}
    @PostMapping("/admin/drivers/{id}/approve") public Object approve(@RequestHeader(value="Authorization",required=false)String a,@PathVariable long id){role(auth.user(a),"ADMIN");require(db.update("UPDATE ride_users SET approved=TRUE WHERE id=? AND role='DRIVER'",id)==1,404,"司机不存在");return Map.of("approved",true);}
}
