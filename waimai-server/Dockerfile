# 多模块构建：需以仓库根目录作为构建上下文（docker compose build server 已配置 context: .）
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml .
COPY waimai-ai-tool/pom.xml ./waimai-ai-tool/
COPY waimai-server/pom.xml ./waimai-server/
RUN mvn -pl waimai-ai-tool,waimai-server dependency:go-offline -q || true
COPY waimai-ai-tool/src ./waimai-ai-tool/src
COPY waimai-server/src ./waimai-server/src
RUN mvn -pl waimai-server -am package -DskipTests -q

FROM eclipse-temurin:17-jre
ENV TZ=Asia/Shanghai
WORKDIR /app
COPY --from=build /build/waimai-server/target/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-Duser.timezone=Asia/Shanghai", "-jar", "app.jar"]
