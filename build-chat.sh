#!/bin/bash
# Builds GATA-CHAT on-prem and its Docker image. Run from the repository root.
#   BUILD=1.4.0 ./build-chat.sh      # version 1.4.0, image <name>:1.4.0
#   ./build-chat.sh -U               # extra arguments go to Maven
set -euo pipefail

BUILD_NUMBER=${BUILD:-latest}
MODULE=gata-chat-onprem
IMAGE=738332019414.dkr.ecr.us-gov-west-1.amazonaws.com/gata/gata-chat-onprem

# -pl builds the application, -am builds what it depends on (gata-core, gata-chat-core) first, from this checkout.
echo "Building $MODULE with revision $BUILD_NUMBER..."
mvn "$@" clean package -pl "$MODULE" -am -Drevision="$BUILD_NUMBER" -DskipTests

# The Spring Boot jar; repackaging leaves the plain jar as *.jar.original, which this glob skips.
JAR_FILE=$(ls "$MODULE"/target/*.jar 2>/dev/null | grep -v -e 'sources.jar' -e 'javadoc.jar' | head -n 1 || true)

if [ -z "$JAR_FILE" ]; then
  echo "Error: No JAR file found in $MODULE/target/!"
  exit 1
fi

echo "Found JAR: $JAR_FILE"

# JAR_FILE is relative to the Docker build context (the repository root).
echo "Building Docker image..."
docker build \
  --build-arg JAR_FILE="$JAR_FILE" \
  -t "$IMAGE:$BUILD_NUMBER" \
  -f "$MODULE/Dockerfile" .

echo "Build successful! Image tagged as $IMAGE:$BUILD_NUMBER"