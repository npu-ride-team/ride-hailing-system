# syntax=docker/dockerfile:1.7
FROM eclipse-temurin:17-jre-jammy AS service
ARG SERVICE
WORKDIR /app
RUN mkdir -p /var/log/ride && chown 10001:10001 /var/log/ride
COPY services/${SERVICE}/target/${SERVICE}-service.jar /app/service.jar
USER 10001:10001
ENTRYPOINT ["java","-jar","/app/service.jar"]

FROM service AS traced
ADD --checksum=sha256:da44154cea128257779c8a782b9651fd7c0c6aa177cd3810f9a867ac8509555d --chown=10001:10001 --chmod=0444 https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v2.34.0/opentelemetry-javaagent.jar /app/otel-agent.jar
ENV JAVA_TOOL_OPTIONS="-javaagent:/app/otel-agent.jar"
RUN OTEL_SDK_DISABLED=true java -version

FROM service AS standard
