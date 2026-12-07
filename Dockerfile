# syntax=docker/dockerfile:1
# Runtime image for any RailFlow service. Build jars first:  mvn -DskipTests package
#   docker build --build-arg MODULE=booking-service -t railflow/booking-service .
FROM eclipse-temurin:21-jre-alpine AS layers
ARG MODULE
WORKDIR /build
COPY ${MODULE}/target/app.jar app.jar
RUN java -Djarmode=layertools -jar app.jar extract

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S railflow && adduser -S railflow -G railflow
WORKDIR /app
# Least-volatile layers first so dependency layers are cached across builds
COPY --from=layers /build/dependencies/ ./
COPY --from=layers /build/spring-boot-loader/ ./
COPY --from=layers /build/snapshot-dependencies/ ./
COPY --from=layers /build/application/ ./
USER railflow
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+UseG1GC -XX:+ExitOnOutOfMemoryError"
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS org.springframework.boot.loader.launch.JarLauncher"]
