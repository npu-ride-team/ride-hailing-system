FROM eclipse-temurin:17-jre-jammy
ARG SERVICE
WORKDIR /app
COPY services/${SERVICE}/target/${SERVICE}-service.jar /app/service.jar
USER 10001:10001
ENTRYPOINT ["java","-jar","/app/service.jar"]
