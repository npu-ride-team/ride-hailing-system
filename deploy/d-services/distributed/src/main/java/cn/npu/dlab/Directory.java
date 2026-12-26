package cn.npu.dlab;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.annotation.PreDestroy;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.alibaba.nacos.api.NacosFactory;
import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.config.listener.AbstractListener;
import com.alibaba.nacos.api.naming.NamingService;

/** Register only DNS-resolved instances from this isolated project. Never forward a token to foreign registrations. */
@Component
class Directory {
    enum Target {
        PRICING("pricing", 8091), PAYMENT("payment", 8092), PEER("peer", 8099);

        final String host;
        final int port;

        Target(String host, int port) {
            this.host = host;
            this.port = port;
        }

        String nameInLab() {
            return "ride-d-" + host;
        }
    }

    private static final String DATA = "d.window.limit", GROUP = "D_LAB";
    private final NamingService naming;
    private final ConfigService config;
    private volatile int limit = 30;

    Directory(@Value("${D_NACOS}") String address) throws Exception {
        naming = NacosFactory.createNamingService(address);
        config = NacosFactory.createConfigService(address);
        for (Target target : Target.values()) {
            for (String ip : resolve(target)) {
                naming.registerInstance(target.nameInLab(), ip, target.port);
            }
        }
        config.addListener(DATA, GROUP, new AbstractListener() {
            @Override
            public void receiveConfigInfo(String value) {
                update(value);
            }
        });
        update(config.getConfig(DATA, GROUP, 3000));
    }

    private static Set<String> resolve(Target target) throws Exception {
        return Arrays.stream(InetAddress.getAllByName(target.host)).map(InetAddress::getHostAddress)
            .filter(ip -> !ip.contains(":")).collect(Collectors.toSet());
    }

    int limit() {
        return limit;
    }

    static int parsedLimit(String text, int lastGood) {
        if (text == null) {
            return 30;
        }
        try {
            int value = Integer.parseInt(text.trim());
            if (value >= 1 && value <= 1000) {
                return value;
            }
        } catch (NumberFormatException ignored) {
        }
        LoggerFactory.getLogger(Directory.class).warn("Rejected invalid d.window.limit");
        return lastGood;
    }

    private void update(String value) {
        limit = parsedLimit(value, limit);
    }

    String endpoint(Target target) throws Exception {
        var discovery = naming.selectOneHealthyInstance(target.nameInLab());
        if (discovery == null || discovery.getPort() != target.port || !resolve(target).contains(discovery.getIp())) {
            throw new IllegalStateException("No trusted healthy instance for " + target.nameInLab());
        }
        return "http://" + discovery.getIp() + ":" + target.port;
    }

    @PreDestroy
    void close() throws Exception {
        try {
            naming.shutDown();
        } finally {
            config.shutDown();
        }
    }
}
