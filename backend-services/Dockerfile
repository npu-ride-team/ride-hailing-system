# syntax=docker/dockerfile:1
# 构建上下文必须是 backend/ 目录。
# 一次 Maven 构建产出三个服务的 jar，再由三个 runtime stage 分别取用，
# 避免三个服务各下载一遍依赖。
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY maven-settings.xml /root/.m2/settings.xml
COPY . .
RUN mvn -B -s /root/.m2/settings.xml -DskipTests package

FROM eclipse-temurin:21-jre AS dispatch
WORKDIR /app
COPY --from=build /src/services/dispatch-service/target/dispatch-service-0.1.0-SNAPSHOT.jar app.jar
EXPOSE 8093
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

FROM eclipse-temurin:21-jre AS map
WORKDIR /app
COPY --from=build /src/services/map-service/target/map-service-0.1.0-SNAPSHOT.jar app.jar
EXPOSE 8094
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

FROM eclipse-temurin:21-jre AS notify
WORKDIR /app
COPY --from=build /src/services/notify-service/target/notify-service-0.1.0-SNAPSHOT.jar app.jar
EXPOSE 8095
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

FROM dispatch AS final
