package com.rh.dispatch.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** 调度服务自身参数（前缀 {@code rh.dispatch}）。所有阈值都必须可配置，禁止硬编码。 */
@ConfigurationProperties(prefix = "rh.dispatch")
public class DispatchProperties {

    /** 仅用于 Redis GEO 近邻预查，同城派单不设距离上限。 */
    private int searchRadiusMeters = 3000;

    /** 单次派单任务有效期（秒）。 */
    private int taskTtlSeconds = 30;

    /** 每次匹配最多实际发出的邀请数，含首轮。 */
    private int maxRounds = 3;

    /** 位置过期阈值（秒），超过即丢弃。 */
    private int locationMaxAgeSeconds = 60;

    /** 上车、到达目的地的定位容差，单位米。 */
    private int arrivalRadiusMeters = 200;

    public int getArrivalRadiusMeters() {
        return arrivalRadiusMeters;
    }

    public void setArrivalRadiusMeters(int arrivalRadiusMeters) {
        this.arrivalRadiusMeters = arrivalRadiusMeters;
    }

    /** 漏接司机冷却、自动补派窗口和司机心跳失效时限。 */
    private int missedCooldownSeconds = 60;
    private int matchingWindowSeconds = 300;
    private int heartbeatTimeoutSeconds = 90;

    public int getMissedCooldownSeconds() {
        return missedCooldownSeconds;
    }

    public int getMatchingWindowSeconds() {
        return matchingWindowSeconds;
    }

    public int getHeartbeatTimeoutSeconds() {
        return heartbeatTimeoutSeconds;
    }

    public void setMissedCooldownSeconds(int seconds) {
        missedCooldownSeconds = Math.max(1, seconds);
    }

    public void setMatchingWindowSeconds(int seconds) {
        matchingWindowSeconds = Math.max(1, seconds);
    }

    public void setHeartbeatTimeoutSeconds(int seconds) {
        heartbeatTimeoutSeconds = Math.max(30, seconds);
    }

    /** 轨迹最多返回点数（抽稀后）。 */
    private int trackMaxPoints = 500;

    /** 同一订单 DRIVER_LOCATION 推送节流（毫秒）。 */
    private long locationPushThrottleMs = 3000L;

    /** 今日统计聚合依赖的超时（毫秒）。 */
    private int statisticsDependencyTimeoutMs = 2000;

    /** 每批复核的合格候选人数，整批被占用时继续查下一批。 */
    private int candidateLimit = 20;

    public int getSearchRadiusMeters() {
        return searchRadiusMeters;
    }

    public void setSearchRadiusMeters(int searchRadiusMeters) {
        this.searchRadiusMeters = searchRadiusMeters;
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
        this.candidateLimit = Math.max(1, candidateLimit);
    }
}
