FROM maven:3.9-eclipse-temurin-17
WORKDIR /lab
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src src
RUN mvn -q -B package
CMD ["sleep", "infinity"]
