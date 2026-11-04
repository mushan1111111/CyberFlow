# Stage 1: Build
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml .
# RUN mvn dependency:go-offline -q
COPY src/ src/
# Reuse downloaded artifacts and retry transient repository/TLS failures.
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    for attempt in 1 2 3; do \
        if mvn -B -ntp -U package -DskipTests; then exit 0; fi; \
        if [ "$attempt" -eq 3 ]; then exit 1; fi; \
        echo "Maven build attempt $attempt failed; retrying in 5 seconds"; \
        sleep 5; \
    done

# Stage 2: Run
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/target/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
