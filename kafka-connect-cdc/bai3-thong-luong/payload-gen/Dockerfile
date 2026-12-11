# Build va chay payload-gen ma khong can Maven hay JDK tren may, khong mount thu muc:
#   docker build -t payload-gen:1.0 bai3-thong-luong/payload-gen
#   docker run --rm payload-gen:1.0 sizes
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml .
COPY src ./src
RUN mvn -q -B package -DskipTests

FROM eclipse-temurin:17-jre
COPY --from=build /src/target/payload-gen.jar /app/payload-gen.jar
ENTRYPOINT ["java", "-jar", "/app/payload-gen.jar"]
