package cn.npu.ride;

import com.rh.common.geo.GeoMath;
import com.rh.common.time.Times;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.*;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

@RestController
@RequestMapping("/api")
public class WorkspaceController {
    private final JdbcTemplate db;
    private final AuthService auth;
    private final Inbox inbox;
    private final ServiceAreas areas;
    private final FinanceRevenue revenue;
    private final Clock clock;
    public WorkspaceController(JdbcTemplate db,AuthService auth,Inbox inbox,ServiceAreas areas,
                               FinanceRevenue revenue, Clock clock) {
        this.db=db;this.auth=auth;this.inbox=inbox;this.areas=areas;
        this.revenue=revenue;
        this.clock=clock;
    }

    @GetMapping("/inbox")
    public Object messages(@RequestHeader("Authorization") String a,@RequestParam(required=false) Long before,
                           @RequestParam(defaultValue="false") boolean unread,@RequestParam(defaultValue="20") int size) {
        return inbox.page(auth.user(a).id(),before,unread,size);
    }
    @PostMapping("/inbox/{id}/read")
    public Object read(@RequestHeader("Authorization") String a,@PathVariable long id,
                       @RequestParam(defaultValue="false") boolean through) {
        return Map.of("count",inbox.read(auth.user(a).id(),id,through));
    }

    public record Guide(Long id,@NotBlank @Size(max=32) String category,@NotBlank @Size(max=90) String title,
                        @NotBlank @Size(max=5000) String content,boolean faq,boolean published,int revision) {}
    @GetMapping("/guides")
    public Object guides(@RequestHeader("Authorization") String a,
                         @RequestParam(defaultValue="") String q,@RequestParam(defaultValue="") String category,
                         @RequestParam(defaultValue="false") boolean faq,@RequestParam(defaultValue="0") int page) {
        boolean admin="ADMIN".equals(auth.user(a).role());
        require(q.length()<=100 && category.length()<=32 && page>=0 && page<=100000,400,"请检查查询条件");
        var where=admin?" WHERE 1=1 ":" WHERE published=TRUE ";
        var categories=db.queryForList("SELECT DISTINCT category FROM ride_guides"+where+"ORDER BY category",String.class);
        var items=db.queryForList("SELECT id,category,title,content,faq,published,revision,updated_at FROM ride_guides"+where+"""
                AND (?='' OR category=?) AND (?=FALSE OR faq=TRUE)
                AND (?='' OR LOCATE(?,title)>0 OR LOCATE(?,content)>0)
                ORDER BY faq DESC,updated_at DESC,id DESC LIMIT 11 OFFSET ?
                """,category,category,faq,q,q,q,page*10);
        return Map.of("categories",categories,"items",items.subList(0,Math.min(10,items.size())),"more",items.size()>10);
    }
    @PostMapping("/guides")
    public Object saveGuide(@RequestHeader("Authorization") String a,@Valid @RequestBody Guide g) {
        var actor=auth.user(a);
        role(actor,"ADMIN");
        if (g.id()==null)
            db.update("INSERT INTO ride_guides(category,title,content,faq,published,editor) VALUES (?,?,?,?,?,?)",
                    g.category().strip(),g.title().strip(),g.content().strip(),g.faq(),g.published(),actor.id());
        else require(db.update("""
                UPDATE ride_guides SET category=?,title=?,content=?,faq=?,published=?,editor=?,
                revision=revision+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND revision=?
                """,g.category().strip(),g.title().strip(),g.content().strip(),g.faq(),g.published(),actor.id(),
                g.id(),g.revision())==1,409,"指南已被修改，请刷新");
        return Map.of("saved",true);
    }
    @DeleteMapping("/guides/{id}")
    public Object removeGuide(@RequestHeader("Authorization") String a,@PathVariable long id,@RequestParam int revision) {
        role(auth.user(a),"ADMIN");
        require(db.update("DELETE FROM ride_guides WHERE id=? AND revision=? AND published=FALSE",id,revision)==1,
                409,"请先下架指南，并确认版本最新");
        return Map.of("deleted",true);
    }

    private long rider(String a) {
        var actor=auth.user(a);
        role(actor,"PASSENGER");
        return actor.id();
    }
    public record Place(@NotBlank @Size(max=18) String label,@NotBlank @Size(max=20) String city,
                        @NotBlank @Size(max=120) String address,@NotNull Double lng,@NotNull Double lat) {}
    @GetMapping("/places")
    public Object places(@RequestHeader("Authorization") String a) {
        return db.queryForList("SELECT id,label,city_code,address,lng,lat FROM ride_places WHERE owner_id=? ORDER BY id",rider(a));
    }
    @PostMapping("/places")
    @Transactional
    public Object savePlace(@RequestHeader("Authorization") String a,@Valid @RequestBody Place p) {
        long id=rider(a);
        var area=areas.one(p.city());
        require(area.open() && GeoMath.distanceMeters(area.lng(),area.lat(),p.lng(),p.lat())<=area.radius(),
                400,"地址不在已开通城市范围内");
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE",Long.class,id);
        String label=p.label().strip();
        if (db.queryForList("SELECT id FROM ride_places WHERE owner_id=? AND label=?",id,label).isEmpty()) {
            require(db.queryForObject("SELECT COUNT(*) FROM ride_places WHERE owner_id=?",Long.class,id)<20,409,"最多保存20个常用地址");
            db.update("INSERT INTO ride_places(owner_id,label,city_code,address,lng,lat) VALUES (?,?,?,?,?,?)",
                    id,label,p.city(),p.address(),p.lng(),p.lat());
        } else db.update("UPDATE ride_places SET city_code=?,address=?,lng=?,lat=? WHERE owner_id=? AND label=?",
                p.city(),p.address(),p.lng(),p.lat(),id,label);
        return Map.of("saved",true);
    }
    @DeleteMapping("/places/{id}")
    public Object removePlace(@RequestHeader("Authorization") String a,@PathVariable long id) {
        require(db.update("DELETE FROM ride_places WHERE id=? AND owner_id=?",id,rider(a))==1,404,"找不到该地址");
        return Map.of("deleted",true);
    }

    @GetMapping("/operations")
    public Object overview(@RequestHeader("Authorization") String a,@RequestParam(defaultValue="0") int page,
                           @RequestParam(defaultValue="0") int issuePage) {
        role(auth.user(a),"ADMIN");
        require(page>=0 && issuePage>=0 && page<100000 && issuePage<100000,400,"无效页码");
        var now=clock.instant();
        var today=now.atZone(Times.ZONE).toLocalDate();
        var from=Timestamp.from(Times.startOfDay(today));
        var end=Timestamp.from(now);
        var stats=db.queryForMap("""
                SELECT COUNT(*) AS total,COALESCE(SUM(CASE WHEN status='CANCELLED' THEN 1 ELSE 0 END),0) AS cancelled
                FROM ride_orders WHERE created_at>=? AND created_at<=?
                """,from,end);
        stats.put("online",db.queryForObject("SELECT COUNT(*) FROM ride_users WHERE role='DRIVER' AND online=TRUE",Long.class));
        // 与资金报表共用入账日和分账口径，成交额包含司机及平台两部分。
        var amounts=revenue.days(null,1,today).get(today);
        stats.put("gross",amounts.paid());
        stats.put("refunded",amounts.refunded());
        stats.put("platform_net",amounts.platform().subtract(amounts.platformRefund()));
        var alerts=db.queryForList("""
                SELECT id,status,origin_name,destination_name,updated_at FROM ride_orders
                WHERE (status='WAITING' AND created_at<=?) OR
                      (status IN ('PAYMENT_REQUESTED','FINISHED') AND updated_at<=?)
                ORDER BY updated_at,id LIMIT 16 OFFSET ?
                """,Timestamp.from(now.minusSeconds(300)),Timestamp.from(now.minusSeconds(1800)),page*15);
        var cases=db.queryForList("""
                SELECT id,order_id,category,note,created_at FROM ride_cases WHERE state='OPEN'
                ORDER BY id LIMIT 16 OFFSET ?
                """,issuePage*15);
        return Map.of("stats",stats,"alerts",alerts,"cases",cases);
    }
}
