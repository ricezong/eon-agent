# 构建：本机 mvn -B package 生成 target/eon-agent-1.0.0.jar，
# 上传到服务器 deploy/ 后，再 docker compose -f deploy/docker-compose.yml build eon-agent。
# 镜像只负责运行；构建机需要 JDK 17，且两个引擎已 mvn install 到本地仓库。
FROM eclipse-temurin:17-jre-alpine

RUN apk add --no-cache curl \
    && addgroup -S eon \
    && adduser -S -G eon eon

WORKDIR /app
# 版本升级时可用 --build-arg JAR_FILE=deploy/eon-agent-<version>.jar 覆盖
ARG JAR_FILE=deploy/eon-agent-1.0.0.jar
COPY ${JAR_FILE} /app/app.jar
RUN mkdir -p /app/home && chown -R eon:eon /app

USER eon
VOLUME ["/app/home"]
EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8080/api/v1/health >/dev/null || exit 1

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
