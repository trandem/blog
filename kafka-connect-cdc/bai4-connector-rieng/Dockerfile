# Image Kafka Connect cua lab + plugin minicdc. Build bang docker build, khong can mount thu muc.
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY minicdc/pom.xml .
COPY minicdc/src ./src
RUN mvn -q -B package -DskipTests

FROM quay.io/debezium/connect:3.6.3.Final
# Moi plugin mot thu muc con trong plugin.path (/kafka/connect)
COPY --from=build /src/target/minicdc.jar /kafka/connect/minicdc/minicdc.jar
