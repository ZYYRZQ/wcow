# platform-gateway 多阶段构建镜像：构建阶段使用 Gradle 与 JDK 25 编译打包，运行阶段使用 JRE 25。
FROM gradle:9-jdk-25 AS build

# 构建工作目录
WORKDIR /workspace

# 将平台 Java 工程源码复制到构建镜像
COPY . .

# 以单 worker 无守护进程方式构建 platform-gateway 可执行 JAR
RUN chmod +x gradlew && ./gradlew :platform-gateway:bootJar --no-daemon --max-workers=1

# 运行阶段基础镜像：精简 JRE 25
FROM eclipse-temurin:25-jre

# 安装 curl 以便容器健康检查探针使用，并清理包索引缓存
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

# 运行工作目录
WORKDIR /app

# 从构建阶段复制可执行 JAR
COPY --from=build /workspace/platform-gateway/build/libs/*.jar /app/app.jar

# 声明服务监听端口
EXPOSE 8081

# 容器启动命令：以 java -jar 运行应用
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
