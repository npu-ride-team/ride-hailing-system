package com.rh.dispatch.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/** 调度服务自身参数（前缀 {@code rh.dispatch}）。所有阈值都必须可配置，禁止硬编码。 */
@ConfigurationProperties(prefix = "rh.dispatch")
public class DispatchProperties {

    /** 候选筛选半径（米）。作为未配置轮次半径表时的兜底值。 */
    private int searchRadiusMeters = 3000;

    /** 多轮重派的候选半径（米），按轮次取：3km → 5km → 8km。 */
    private List<Integer> radiusScheduleMeters = new ArrayList<>(List.of(3000, 5000, 8000));

    /** 单次派单任务有效期（秒）。 */
    private int taskTtlSeconds = 30;

    /** 最多重派轮次。 */
    private int maxRounds = 3;

    /** 位置过期阈值（秒），超过即丢弃。 */
    private int locationMaxAgeSeconds = 60;

    /** 轨迹最多返回点数（抽稀后）。 */
    private int trackMaxPoints = 500;

    /** 同一订单 DRIVER_LOCATION 推送节流（毫秒）。 */
    private long locationPushThrottleMs = 3000L;

    /** 今日统计聚合依赖的超时（毫秒）。 */
    private int statisticsDependencyTimeoutMs = 2000;

    /** 候选人上限（防止单城市司机过多导致一次算太久）。 */
    private int candidateLimit = 20;

    public int getSearchRadiusMeters() {
        return searchRadiusMeters;
    }

    public void setSearchRadiusMeters(int searchRadiusMeters) {
        this.searchRadiusMeters = searchRadiusMeters;
    }

    public List<Integer> getRadiusScheduleMeters() {
        return radiusScheduleMeters;
    }

    public void setRadiusScheduleMeters(List<Integer> radiusScheduleMeters) {
        this.radiusScheduleMeters = radiusScheduleMeters;
    }

    /** 第 {@code round} 轮（从 1 开始）的候选半径；超出轮次表时取最后一档。 */
    public int radiusForRound(int round) {
        if (radiusScheduleMeters == null || radiusScheduleMeters.isEmpty()) {
            return searchRadiusMeters;
        }
        int index = Math.max(0, Math.min(Math.max(round, 1) - 1, radiusScheduleMeters.size() - 1));
        Integer value = radiusScheduleMeters.get(index);
        return value == null || value <= 0 ? searchRadiusMeters : value;
    }

    public int getTaskTtlSeconds() {
        return taskTtlSeconds;
    }

    public void setTaskTtlSeconds(int taskTtlSeconds) {
        this.taskTtlSeconds = taskTtlSeconds;
    }

    public int getMaxRounds() {
        return maxRounds;
    }

    public void setMaxRounds(int maxRounds) {
        this.maxRounds = maxRounds;
    }

    public int getLocationMaxAgeSeconds() {
        return locationMaxAgeSeconds;
    }

    public void setLocationMaxAgeSeconds(int locationMaxAgeSeconds) {
        this.locationMaxAgeSeconds = locationMaxAgeSeconds;
    }

    public int getTrackMaxPoints() {
        return trackMaxPoints;
    }

    public void setTrackMaxPoints(int trackMaxPoints) {
        this.trackMaxPoints = trackMaxPoints;
    }

    public long getLocationPushThrottleMs() {
        return locationPushThrottleMs;
    }

    public void setLocationPushThrottleMs(long locationPushThrottleMs) {
        this.locationPushThrottleMs = locationPushThrottleMs;
    }

    public int getStatisticsDependencyTimeoutMs() {
        return statisticsDependencyTimeoutMs;
    }

    public void setStatisticsDependencyTimeoutMs(int statisticsDependencyTimeoutMs) {
        this.statisticsDependencyTimeoutMs = statisticsDependencyTimeoutMs;
    }

    public int getCandidateLimit() {
        return candidateLimit;
    }

    public void setCandidateLimit(int candidateLimit) {
        this.candidateLimit = candidateLimit;
    }
}
