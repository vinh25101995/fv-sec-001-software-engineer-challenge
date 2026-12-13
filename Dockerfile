# Build stage: compile, run the tests and package the jar.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -q dependency:go-offline
COPY src ./src
RUN mvn -q package

# Runtime stage: JRE only.
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/target/ad-aggregator.jar ./ad-aggregator.jar
# The live data set is a few MB: cap the heap and use Serial GC, which needs far less native
# memory than G1 for a heap this small and is no slower for this batch job. Set via env so it can
# be overridden: docker run -e JDK_JAVA_OPTIONS="-Xmx64m -XX:+UseG1GC" ...
# Input with many distinct campaigns needs a larger heap (about 190 bytes per campaign).
ENV JDK_JAVA_OPTIONS="-Xmx16m -XX:+UseSerialGC"
ENTRYPOINT ["java", "-jar", "/app/ad-aggregator.jar"]
CMD ["--input", "/data/ad_data.csv", "--output", "/data/results"]
