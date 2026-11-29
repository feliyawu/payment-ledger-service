# Multi-stage build: the JDK and Maven cache stay in the build stage; the runtime image only
# carries a JRE and the application jar.

FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace

# Resolve dependencies first so this layer is cached until pom.xml changes.
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN ./mvnw -B -q dependency:go-offline

COPY ui ui
COPY src src
RUN ./mvnw -B -q package -DskipTests \
    && cp target/payment-ledger-service-*.jar app.jar

FROM eclipse-temurin:21-jre
WORKDIR /app

# Never run the service as root.
RUN groupadd --system ledger && useradd --system --gid ledger ledger
USER ledger

COPY --from=build /workspace/app.jar app.jar

EXPOSE 8080
# Container-aware heap sizing instead of a fixed -Xmx.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
