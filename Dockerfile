FROM eclipse-temurin:21-jdk AS build
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY src src
RUN sh mvnw -B -ntp verify && cp target/upi-offline-mesh-*.jar /demo.jar

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /demo.jar demo.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "demo.jar"]
