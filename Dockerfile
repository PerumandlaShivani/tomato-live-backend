# Stage 1: Build with Maven and Eclipse Temurin 21 JDK
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace

# Cache dependencies first for faster incremental builds
COPY pom.xml ./
RUN mvn -B -DskipTests dependency:go-offline

# Copy source and build executable Spring Boot JAR
COPY src ./src
RUN mvn -B -DskipTests clean package

# Stage 2: Minimal Eclipse Temurin 21 JRE runtime
FROM eclipse-temurin:21-jre-alpine AS runtime
WORKDIR /app

# Run as non-root user
RUN addgroup -S appgroup && adduser -S appuser -G appgroup

COPY --from=build /workspace/target/tomato-live-backend-*.jar /app/app.jar
RUN chown appuser:appgroup /app/app.jar

USER appuser

ENV PORT=8080
ENV JAVA_OPTS="-Djava.net.preferIPv4Stack=true"

EXPOSE 8080

# Honor PORT environment variable (POSIX shell default expansion) and prefer IPv4
ENTRYPOINT ["sh", "-c", "exec java -Djava.net.preferIPv4Stack=true -Dserver.port=${PORT:-8080} -jar /app/app.jar"]
