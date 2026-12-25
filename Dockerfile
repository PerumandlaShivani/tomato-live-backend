
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace

# Use Google Cloud Storage Maven Central mirror to avoid central rate-limits on Render
RUN mkdir -p /root/.m2 && printf '%s\n' '<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0"><mirrors><mirror><id>google-maven-central</id><name>GCS Maven Central mirror</name><url>https://maven-central.storage-download.googleapis.com/maven2/</url><mirrorOf>central</mirrorOf></mirror></mirrors></settings>' > /root/.m2/settings.xml

COPY pom.xml ./
COPY src ./src
RUN mvn -B -s /root/.m2/settings.xml -Daether.connector.http.retryHandler.count=3 -DskipTests clean package

FROM eclipse-temurin:21-jre-alpine AS runtime
WORKDIR /app
RUN addgroup -S appgroup && adduser -S appuser -G appgroup
COPY --from=build /workspace/target/tomato-live-backend-*.jar /app/app.jar
RUN chown appuser:appgroup /app/app.jar
USER appuser
ENV PORT=8080
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java -Djava.net.preferIPv4Stack=true -Dserver.port=${PORT:-8080} -jar /app/app.jar"]
