# starPivot 后端工程

工业跨系统只读智能查询 Agent 的服务端，基于 Java 17、Spring Boot 3.5、Spring AI 1.1 与 MyBatis-Plus 构建。完整介绍、数据库初始化和环境变量说明请先阅读仓库根目录的 [README](../README.md) / [English README](../README.en.md)。

## 模块

| 模块 | 职责 |
| --- | --- |
| `starPivot-server` | 启动入口、全局配置（默认端口 `48080`，接口前缀 `/admin-api`） |
| `starPivot-framework` | Web、Security、MyBatis、Redis、Job、MQ、监控等公共 Starter |
| `starPivot-dependencies` | 依赖版本管理 |
| `starPivot-module-system` | 用户、角色、菜单、权限、租户、字典、OAuth2、通知等 |
| `starPivot-module-infra` | 文件配置、代码生成、定时任务、日志与监控 |
| `starPivot-module-ai` | AI 对话、模型与 API Key、知识库、角色、MCP 客户端、自适应报表/图表与 Verifier 接入 |
| `starPivot-mcp-mes` | MES 只读 MCP 查询包（`48090`，5 个工具） |
| `starPivot-mcp-erp` | ERP 只读 MCP 查询包（`48092`，3 个工具） |
| `starPivot-mcp-wms` | WMS 只读 MCP 查询包（`48094`，4 个工具） |
| `starPivot-mcp-qms` | QMS 只读 MCP 查询包（`48096`，3 个工具） |
| `starPivot-mcp-mdm` | 主数据映射 MCP 查询包（`48098`，5 个工具） |
| `starPivot-mcp-composite` | 领域服务层 MCP（`48100`，4 个工具；不直连数据源，调用下游 MCP） |

## 快速构建

```bash
# 在 backend 目录内执行
mvn -pl starPivot-server -am clean package -DskipTests
mvn clean package -DskipTests   # 同时构建六个 MCP 包

# 启动基座
export STARPIVOT_DB_PASSWORD='<YOUR_DB_PASSWORD>'
java -jar starPivot-server/target/starPivot-server.jar --spring.profiles.active=local

# 启动单个 MCP 包（需先配置数据库并导入 mock-data）
export STARPIVOT_MCP_DB_USERNAME=starpivot_mock_ro
export STARPIVOT_MCP_DB_PASSWORD='<YOUR_READONLY_PASSWORD>'
java -jar starPivot-mcp-mes/target/starPivot-mcp-mes.jar
```

所有 MCP 包均使用 Streamable HTTP，端点为 `/mcp`，同时提供健康检查端点（例如 `GET /health`）。`local` / `dev` profile 下 MCP 客户端改为由「AI 大模型 → MCP 客户端」在运行期管理。

## 配置

- `starPivot-server/src/main/resources/application.yaml`：公共配置，模型密钥、第三方渠道、加密开关等均为环境变量或占位符。
- `application-local.yaml` / `application-dev.yaml`：开发示例配置，数据库、Redis、第三方登录等均改为环境变量读取；默认值仅用于本机演示。
- 各 `starPivot-mcp-*/src/main/resources/application.yml`：MCP 端口、日志与只读数据源；数据源 URL/账号/口令通过 `STARPIVOT_MCP_*_DB_URL`、`STARPIVOT_MCP_DB_USERNAME`、`STARPIVOT_MCP_DB_PASSWORD` 配置。
- 本地 mock 登录默认关闭；即使误开，也必须显式配置非空的 `STARPIVOT_SECURITY_MOCK_SECRET`。

## SQL 与演示数据

- 基座建表与初始化数据：`sql/mysql/starPivot.sql`；AI 模块与增量补丁按根目录 README 的顺序导入。
- 其他数据库方言脚本位于 `sql/dm`、`sql/highgo`、`sql/kingbase`、`sql/opengauss`、`sql/oracle`、`sql/postgresql`、`sql/sqlserver`。
- MES/ERP/WMS/QMS 四套 Mock 数据集位于 `mock-data/`，导入方法与只读账号授权见 [mock-data/README.md](mock-data/README.md)。
- `sql/tools` 与 `script/` 提供数据库转换、本地 Docker 基础设施、HTTP Client、Jenkins、部署脚本和 LiveKit PoC 示例；其中口令均使用占位符或环境变量，按需替换后使用。

## 约定与边界

- 查询域坚持只读：MCP 工具只执行查询，不提供业务写入；请为 MCP 配置仅含 `SELECT` 权限的数据库账号。
- 审计只记录调用元数据与必要摘要，不把完整业务明细写入审计表。
- 不提交真实密码、API Key、私钥、Token 或账号凭据；请使用环境变量或部署平台的密钥管理能力。
