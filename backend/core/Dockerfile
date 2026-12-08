# Fortis backend (Spring Boot modular monolith, ARCHITECTURE.md §5) for Railway (ADR 0019).
# Build context: the repository root, because the Flyway migrations live in database/migrations
# and the pom copies them into the jar (classpath:db/migration).
#   docker build -f backend/core/Dockerfile .
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src/backend/core
COPY backend/core/.mvn .mvn
COPY backend/core/mvnw backend/core/pom.xml ./
RUN ./mvnw -q -B dependency:go-offline
COPY backend/core/src src
COPY database/migrations /src/database/migrations
# Tests run in CI (they need Docker for Testcontainers), not in the image build.
RUN ./mvnw -q -B -DskipTests package && cp target/core-*.jar /app.jar

FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 fortis
COPY --from=build /app.jar /app/app.jar
USER fortis
# Railway sets PORT. Every other setting comes from environment variables (application.properties).
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
EXPOSE 8080
CMD ["sh", "-c", "exec java -Dserver.port=${PORT:-8080} -jar /app/app.jar"]
