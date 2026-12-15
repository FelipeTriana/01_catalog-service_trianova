# Etapa 1: compilar (JDK completo; no llega a la imagen final)
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
# Las claves de desarrollo no deben viajar en la imagen
RUN rm applications/app-service/src/main/resources/application-local.yml
RUN bash gradlew :applications-app-service:bootJar --no-daemon

# Etapa 2: ejecutar (solo el JRE y el jar)
FROM eclipse-temurin:21-jre
RUN useradd --system app
USER app
COPY --from=build /src/applications/app-service/build/libs/*.jar /app/app.jar
EXPOSE 8080 8090
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
