# Build the jar first: ./gradlew bootJar
FROM eclipse-temurin:25-jre@sha256:daac5882d913911e9e6a8636545b89fa774963a97a2f18f57825d288246ff15a
RUN useradd --system --uid 10001 payments
WORKDIR /app
COPY build/libs/payments.jar app.jar
USER 10001
# One JSON object per log line, with the correlation id as a field.
ENV LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs
EXPOSE 8080
# A role must be named: by default every role starts, with staff decisions beside the public API.
ENTRYPOINT ["sh", "-c", "exec java -XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError -jar app.jar --spring.profiles.active=${PAYMENTS_ROLE:?set PAYMENTS_ROLE to api, callbacks, staff, workers, scheduler or migrate}"]
