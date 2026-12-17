# GATA-CHAT on-prem. build-chat.ps1 / build-chat.sh build it, with the repository root as context.
FROM registry.access.redhat.com/ubi9/openjdk-25-runtime:latest

# The Spring Boot jar, relative to the build context
ARG JAR_FILE
COPY ${JAR_FILE} /app.jar

# The base image's non-root user; the app writes only to /tmp, a copy of the package it loads
USER 185

EXPOSE 8918

# exec makes java the main process, so it gets the stop signal and shuts down cleanly
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app.jar"]
