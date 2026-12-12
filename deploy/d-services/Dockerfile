# syntax=docker/dockerfile:1.7
FROM eclipse-temurin:17-jre-jammy AS service
ARG SERVICE
WORKDIR /app
COPY services/${SERVICE}/target/${SERVICE}-service.jar /app/service.jar
USER 10001:10001
ENTRYPOINT ["java","-jar","/app/service.jar"]

FROM service AS traced
ADD --checksum=sha256:da44154cea128257779c8a782b9651fd7c0c6aa177cd3810f9a867ac8509555d --chmod=0444 https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v2.34.0/opentelemetry-javaagent.jar /opt/otel/agent.jar
ENV JAVA_TOOL_OPTIONS="-javaagent:/opt/otel/agent.jar"

FROM service AS standard
