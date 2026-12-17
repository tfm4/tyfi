FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -B -ntp dependency:go-offline
COPY src src
RUN mvn -B -ntp package
FROM eclipse-temurin:25-jre-alpine
RUN apk add --no-cache curl && addgroup -S finance && adduser -S finance -G finance
WORKDIR /app
COPY --from=build /app/target/finance-0.1.0.jar app.jar
USER finance
ENTRYPOINT ["java","-XX:MaxRAMPercentage=70","-jar","app.jar"]
