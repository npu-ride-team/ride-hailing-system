package com.rh.dispatch.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/** 调度服务自身参数（前缀 {@code rh.dispatch}）。所有阈值都必须可配置，禁止硬编码。 */
@ConfigurationProperties(prefix = "rh.dispatch")
public class DispatchProperties {

    /** 未指定半径表时沿用原有首轮半径配置。 */
    private int searchRadiusMeters = 3000;

    /** 每轮搜索半径，默认 3、5、8 公里。 */
    private List<Integer> radiusScheduleMeters = List.of();

    /** 单次派单任务有效期（秒）。 */
    private int taskTtlSeconds = 30;

    /** 最多重派轮次。 */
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
    public int getMissedCooldownSeconds() { return missedCooldownSeconds; }
    public int getMatchingWindowSeconds() { return matchingWindowSeconds; }
    public int getHeartbeatTimeoutSeconds() { return heartbeatTimeoutSeconds; }
    public void setMissedCooldownSeconds(int seconds) { missedCooldownSeconds = Math.max(1, seconds); }
    public void setMatchingWindowSeconds(int seconds) { matchingWindowSeconds = Math.max(1, seconds); }
    public void setHeartbeatTimeoutSeconds(int seconds) { heartbeatTimeoutSeconds = Math.max(30, seconds); }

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
        if (!radiusScheduleMeters.isEmpty()) return radiusScheduleMeters;
        return List.of(searchRadiusMeters, Math.max(searchRadiusMeters, 5000), Math.max(searchRadiusMeters, 8000));
    }

    public void setRadiusScheduleMeters(List<Integer> radii) {
        int previous = 0;
        for (Integer radius : radii) {
            if (radius == null || radius <= 0 || radius < previous) {
                throw new IllegalArgumentException("派单半径须为正数且不能逐轮缩小");
            }
            previous = radius;
        }
        radiusScheduleMeters = List.copyOf(radii);
    }

    public int radiusForRound(int round) {
        var radii = getRadiusScheduleMeters();
        return radii.get(Math.min(Math.max(1, round), radii.size()) - 1);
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
