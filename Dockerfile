FROM openjdk:21-jdk-slim

WORKDIR /app

COPY mvnw pom.xml ./
COPY .mvn .mvn

RUN chmod +x ./mvnw

RUN ./mvnw dependency:go-offline -B

COPY src ./src

RUN ./mvnw clean package -DskipTests

CMD ["java", "-jar", "target/ready-check-bot-1.0-SNAPSHOT-jar-with-dependencies.jar"]