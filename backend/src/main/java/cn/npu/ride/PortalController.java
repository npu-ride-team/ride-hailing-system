package cn.npu.ride;

import java.util.List;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

/** 只转发已注册的前端路由。未知 API 和静态资源继续返回正常的 404。 */
@Controller
public class PortalController {
    private final boolean integrated = List.of("passenger", "driver", "admin", "funds")
            .stream().allMatch(name -> new ClassPathResource("static/" + name + "/index.html").exists());

    @GetMapping("/api/ui/manifest")
    @ResponseBody
    public Map<String, Boolean> manifest() {
        return Map.of("integrated", integrated, "tangDesk", true);
    }

    @GetMapping({"/passenger", "/passenger/", "/passenger/track/{id:[0-9]+}"})
    public String passenger() {
        return "forward:/passenger/index.html";
    }

    @GetMapping({"/driver", "/driver/", "/driver/workbench", "/driver/cities",
            "/driver/realtime", "/driver/trip/pickup", "/driver/trip/onboard"})
    public String driver() {
        return "forward:/driver/index.html";
    }

    @GetMapping({"/admin", "/admin/", "/admin/drivers/review", "/admin/dispatch/monitor"})
    public String admin() {
        return "forward:/admin/index.html";
    }

    @GetMapping({"/funds", "/funds/"})
    public String funds() {
        return "forward:/funds/index.html";
    }
}
