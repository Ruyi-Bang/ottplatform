# syntax=docker/dockerfile:1

# ----- build stage -----
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app

ARG GPR_USER
ARG GPR_TOKEN
ENV GPR_USER=${GPR_USER}
ENV GPR_TOKEN=${GPR_TOKEN}
# 1) Copy wrapper & gradle metadata first (better caching)
COPY gradlew gradlew
COPY gradle gradle
COPY settings.gradle* build.gradle* ./

# 2) Make wrapper executable and warm up (downloads Gradle)
RUN chmod +x ./gradlew && ./gradlew --version

# 3) Copy the rest of the sources
COPY src src

# 4) Gate releases on the focused offline StarCloset unit tests. No provider or database calls.
RUN ./gradlew --no-daemon clean starClosetRegression bootJar

# ----- run stage -----
FROM eclipse-temurin:21-jre
RUN useradd -m -s /bin/bash appuser
WORKDIR /app
VOLUME ["/data"]

# copy the built jar (adjust the glob if needed)
COPY --from=build /app/build/libs/*-SNAPSHOT.jar /app/app.jar

ENV SPRING_PROFILES_ACTIVE=render
# Render free instances have a 512 MiB total memory budget, not a 512 MiB heap.
# Reserve headroom for native memory, class metadata, threads and image processing.
# Larger instances can override JAVA_OPTS without rebuilding this image.
# Bound native allocator arenas and JIT footprint in addition to the Java heap.
# C1 compilation is sufficient for the small shared CPU; avoid large C2 compiler
# allocations during bursts of image processing and static catalog refreshes.
ENV MALLOC_ARENA_MAX=2
ENV JAVA_OPTS="-Xms96m -Xmx208m -Xss768k -XX:+UseSerialGC -XX:ActiveProcessorCount=1 -XX:TieredStopAtLevel=1 -XX:ReservedCodeCacheSize=48m -XX:MaxDirectMemorySize=32m -XX:MinHeapFreeRatio=15 -XX:MaxHeapFreeRatio=30 -XX:+ExitOnOutOfMemoryError -Djava.awt.headless=true -Xlog:gc=info"
USER appuser
CMD ["sh","-c","exec java $JAVA_OPTS -Dserver.port=${PORT:-8081} -jar /app/app.jar"]