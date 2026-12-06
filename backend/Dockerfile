# syntax=docker/dockerfile:1
# 构建上下文必须是 backend/；一次构建产出唯一后端 jar。
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY maven-settings.xml /root/.m2/settings.xml
COPY pom.xml .
RUN mvn -B -s /root/.m2/settings.xml -DskipTests dependency:go-offline
COPY src ./src
RUN mvn -B -s /root/.m2/settings.xml -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/target/ride-backend-0.1.0.jar app.jar
EXPOSE 8080
ENV TZ=Asia/Shanghai
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
