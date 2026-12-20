FROM node:24-alpine AS console
WORKDIR /console
COPY console/package.json console/package-lock.json ./
RUN npm ci --no-fund --no-audit
COPY console/ ./
RUN npm run build

FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
COPY --from=console /console/dist ./console/dist
# Tests need Docker, so they run in CI, not inside the image build.
RUN mvn -q -B package -DskipTests

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /app/target/tollgate.jar .
USER 1000
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "tollgate.jar"]
