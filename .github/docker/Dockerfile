# Multi-stage Dockerfile for Spring Boot Kotlin application

# Stage 1: Build stage
FROM gradle:9.6-jdk21 AS build

# Set working directory
WORKDIR /app

# Copy gradle configuration files
# gradle.properties is required, not incidental: the root build script resolves the project version
# from the APP_VERSION property declared there, and configuration fails outright without it.
COPY build.gradle.kts settings.gradle.kts gradle.properties gradlew ./
COPY gradle gradle/
COPY build-logic build-logic/

# Make gradlew executable
RUN chmod +x gradlew

# Copy all module build files first for better caching
COPY app/build.gradle.kts app/
COPY common/build.gradle.kts common/
COPY notification/build.gradle.kts notification/
COPY tabgroup/build.gradle.kts tabgroup/
COPY user/build.gradle.kts user/

# Copy all source code
# We copy the entire module structure to handle this
COPY app/src app/src
COPY common/src common/src
COPY notification/src notification/src
COPY tabgroup/src tabgroup/src
COPY user/src user/src

# Build the application
RUN ./gradlew :app:bootJar --no-daemon -x test

# Stage 2: Runtime stage
FROM eclipse-temurin:21-jre-alpine

# Install required packages for better security, debugging, and health checks
RUN apk add --no-cache \
    tzdata \
    wget

# Create a non-root user to run the application
RUN addgroup -S spring && adduser -S spring -G spring

# Set working directory
WORKDIR /app

# Copy the JAR file from build stage
COPY --from=build /app/app/build/libs/*.jar app.jar

# Change ownership to non-root user
RUN chown -R spring:spring /app

# Switch to non-root user
USER spring

# Expose the application port
EXPOSE 8080

# Set JVM options for containerized environment
ENV JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -XX:InitialRAMPercentage=50.0"

# Health check using the Spring Boot Actuator liveness endpoint
# Uses /actuator/health/liveness which only checks the ping indicator (always UP if app is running)
# This avoids failures caused by slow or unavailable external dependencies (DB, Redis, RabbitMQ)
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
    CMD wget -qO- http://localhost:8080/actuator/health/liveness || exit 1

# Run the application
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]

