FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN mkdir /data && chown 10001:10001 /data
COPY --chown=10001:10001 target/*.jar /app/service.jar
USER 10001:10001
EXPOSE 8081
ENTRYPOINT ["java","-jar","/app/service.jar"]
