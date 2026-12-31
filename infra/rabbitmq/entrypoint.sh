#!/bin/sh
# RabbitMQ 容器入口脚本：保留官方镜像行为，并在节点就绪后导入预声明拓扑
# 背景：使用 management.load_definitions 会在启动时跳过默认用户与 vhost 初始化，
#       导致 RABBITMQ_DEFAULT_USER / RABBITMQ_DEFAULT_PASS 环境变量失效，
#       因此改为启动完成后用 rabbitmqctl import_definitions 幂等导入 definitions.json
set -eu

# 以 root 启动时对齐官方镜像行为：修正数据目录属主并降权到 rabbitmq 用户
if [ "$(id -u)" = "0" ]; then
  find /var/lib/rabbitmq \! -user rabbitmq -exec chown rabbitmq '{}' +
  exec gosu rabbitmq /bin/sh "$0" "$@"
fi

# 后台启动 broker，脚本负责等待就绪、导入拓扑与转发停止信号
rabbitmq-server &
broker_pid=$!

# 把容器停止信号转发给 broker，保证 mnesia 正常落盘退出
trap 'kill -TERM "$broker_pid" 2>/dev/null || true' TERM INT

# 等待 broker 应用启动完成；启动过程中 await_startup 会失败，循环重试
until rabbitmqctl await_startup >/dev/null 2>&1; do
  # broker 意外退出时直接返回其退出码，避免脚本空转
  if ! kill -0 "$broker_pid" 2>/dev/null; then
    wait "$broker_pid"
    exit $?
  fi
  sleep 1
done

# 导入交换机、队列与绑定定义（幂等合并，已存在对象保持不变）
rabbitmqctl import_definitions /etc/rabbitmq/definitions.json

# 等待 broker 进程退出；被信号中断时继续等待，直到 broker 真正结束
status=0
while kill -0 "$broker_pid" 2>/dev/null; do
  wait "$broker_pid" || status=$?
done
exit "$status"
