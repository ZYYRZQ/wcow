# orchestrator 服务镜像：基于 Python 3.13 精简镜像构建
FROM python:3.13-slim

# 从官方镜像复制 uv 包管理工具
COPY --from=ghcr.io/astral-sh/uv:latest /uv /uvx /bin/

WORKDIR /app

# 复制根工作区配置与各子包清单，保证 uv workspace 依赖解析完整
COPY pyproject.toml uv.lock ./
COPY tools/repo-tools/pyproject.toml tools/repo-tools/pyproject.toml
COPY tools/repo-tools/src tools/repo-tools/src
COPY services/mcp-intel-python/pyproject.toml services/mcp-intel-python/pyproject.toml
COPY services/mcp-intel-python/src services/mcp-intel-python/src
COPY services/orchestrator-python/pyproject.toml services/orchestrator-python/pyproject.toml
COPY services/orchestrator-python/src services/orchestrator-python/src

# 按锁定版本仅安装本服务依赖（不含开发依赖）
RUN uv sync --frozen --no-dev --package wcow-orchestrator

ENV PATH="/app/.venv/bin:$PATH"

# FastAPI 服务监听端口
EXPOSE 8000

# 以模块方式启动 orchestrator 服务
CMD ["python", "-m", "wcow_orchestrator"]
