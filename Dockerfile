FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
COPY .mvn .mvn
RUN mvn -B -s .mvn/settings.xml dependency:resolve
COPY src src
RUN mvn -B -s .mvn/settings.xml package -DskipTests
FROM eclipse-temurin:21-jre-jammy
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/* && useradd --system --uid 10001 app && mkdir -p /data/uploads && chown app /data/uploads
WORKDIR /app
COPY --from=build /app/target/basket-twin-0.1.0.jar app.jar
USER app
EXPOSE 8080
ENTRYPOINT ["java","-jar","app.jar"]
