FROM eclipse-temurin:17-jre-alpine
RUN addgroup -g 10001 app && adduser -D -u 10001 -G app app
WORKDIR /app
ARG JAR_FILE=backend/target/ride-backend-0.1.0.jar
COPY --chown=app:app ${JAR_FILE} /app/backend.jar
RUN mkdir /app/data && chown app:app /app/data
USER 10001:10001
ENV SERVER_ADDRESS=0.0.0.0 SERVER_PORT=8080
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=40s CMD wget -q -O /dev/null http://127.0.0.1:8080/api/health || exit 1
ENTRYPOINT ["java","-jar","/app/backend.jar"]
