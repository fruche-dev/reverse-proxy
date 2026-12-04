# ---- Build stage: compile and package with the Maven wrapper -------------
FROM eclipse-temurin:25-jdk AS build
WORKDIR /build

# Resolve dependencies first so they are cached until pom.xml changes.
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -B -q dependency:go-offline

COPY src src
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -B -q package -DskipTests

# ---- Runtime stage: JRE only, non-root -----------------------------------
FROM eclipse-temurin:25-jre
WORKDIR /app

# Quarkus "fast-jar" layout: dependencies change less often than the app.
COPY --from=build --chown=1000:1000 /build/target/quarkus-app/lib/ ./lib/
COPY --from=build --chown=1000:1000 /build/target/quarkus-app/*.jar ./
COPY --from=build --chown=1000:1000 /build/target/quarkus-app/app/ ./app/
COPY --from=build --chown=1000:1000 /build/target/quarkus-app/quarkus/ ./quarkus/

USER 1000

# 8080: proxy traffic, 9000: health and metrics (management interface)
EXPOSE 8080 9000

# Extra JVM flags can be passed with the JAVA_TOOL_OPTIONS environment variable.
ENTRYPOINT ["java", \
    "-XX:MaxRAMPercentage=75", \
    "-Djava.util.logging.manager=org.jboss.logmanager.LogManager", \
    "-jar", "/app/quarkus-run.jar"]
