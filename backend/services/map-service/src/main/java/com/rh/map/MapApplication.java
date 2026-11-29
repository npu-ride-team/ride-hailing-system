package com.rh.map;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 地图服务（SVC-08，端口 8094）。
 *
 * <p>高德适配层：行政区/城市、地址搜索、地理编码、路线规划、距离时长。统一 GCJ-02 坐标系，
 * 外部调用失败一律显式报错降级，<b>不得返回 0 距离</b>（service-catalog §6.7）。</p>
 */
@SpringBootApplication
public class MapApplication {

    public static void main(String[] args) {
        SpringApplication.run(MapApplication.class, args);
    }
}
