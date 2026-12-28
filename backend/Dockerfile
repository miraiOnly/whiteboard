# ---------- 构建阶段 ----------
FROM eclipse-temurin:25-jdk AS build
WORKDIR /app

COPY . .
# 兼容 Windows 换行 + 无执行权限的情况，使用 sh 调用 Maven Wrapper
RUN sed -i 's/\r$//' mvnw && sh ./mvnw -q -B -DskipTests package

# ---------- 运行阶段 ----------
FROM eclipse-temurin:25-jre
WORKDIR /app

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd -r whiteboard && useradd -r -g whiteboard whiteboard

COPY --from=build /app/target/whiteboard-backend-1.0.0.jar /app/app.jar

USER whiteboard
EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=45s --retries=3 \
  CMD curl -fsS http://localhost:8080/api/test/database || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
