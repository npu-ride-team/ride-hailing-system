FROM maven:3.9.9-eclipse-temurin-17 AS builder
WORKDIR /src
COPY pom.xml .
COPY src src
RUN mvn -B package
FROM eclipse-temurin:17-jre
COPY --from=builder /src/target/d-lab.jar /app/d-lab.jar
ENV HOME=/tmp
USER 10001
ENTRYPOINT ["java","-Duser.home=/tmp","-XX:ActiveProcessorCount=2","-jar","/app/d-lab.jar"]
