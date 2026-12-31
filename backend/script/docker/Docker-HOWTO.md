# Docker 本地基础设施（MySQL + Redis）

该目录提供本地开发所需的 MySQL 8 与 Redis 7 示例编排；应用仍可按根目录 README 使用 Maven / pnpm 在宿主机运行。

## 1. 准备环境变量

```bash
cp docker.env.example .env
# 编辑 .env，把 change-me-* 替换为自行生成的强口令
```

## 2. 启动 / 停止

```bash
docker compose --env-file .env up -d
docker compose --env-file .env ps
docker compose --env-file .env down
```

## 3. 端口与变量

| 组件 | 端口 | 变量 |
| --- | --- | --- |
| MySQL | 3306 | `MYSQL_DATABASE`、`MYSQL_APP_USER`、`MYSQL_APP_PASSWORD`、`MYSQL_ROOT_PASSWORD` |
| Redis | 6379 | 默认无密码，仅用于本地开发 |

容器只负责提供空数据库。请按根目录 README 的步骤使用 `backend/sql/mysql/` 下的脚本初始化表结构与示例数据。
