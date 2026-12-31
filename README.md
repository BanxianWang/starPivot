# starPivot（星枢）· 工业跨系统智能查询与 AI 工作台

[简体中文](README.md) | [English](README.en.md)

starPivot（星枢）是面向制造业现场的跨系统只读智能查询 Agent 与管理平台。它以 Java 17 / Spring Boot 3.5 / Spring AI 1.1 构建服务端，以 Vue 3 / Element Plus 构建管理台，把 ERP、MES、WMS、QMS 等业务系统能力封装成只读 MCP 工具，让用户用自然语言发起查询、拿到可追溯、可校验、拒绝编造的结果。

项目面向企业内网可部署场景：不接管业务系统，不替业务系统受理写入，不替代企业数据中台；查询以模板和 MCP 工具为边界，输出经过确定性的数值/来源校验，并保留完整审计轨迹。

> 本仓库是整理后的公开演示版本：不包含任何生产环境凭据，数据库连接、模型密钥、第三方登录/支付/地图等配置均改为环境变量或明确的占位符。首次运行前请按本文说明填写你自己的值。

## 功能特性

- **跨系统只读智能查询**：通过 MES / ERP / WMS / QMS / MDM 五个单系统 MCP 查询包，以及 composite 领域服务层的齐套、批次追溯、工单质量等复合视图，回答跨系统业务问题。
- **可校验、可追溯的输出**：内置 Python Verifier 对答案中的数值、单号、日期、编码与来源字段做确定性比对；未通过时最多重生成一次，仍失败则降级为结构化表格直出，避免未经校验的结论直接呈现。
- **冲突与缺失显式呈现**：对跨系统冲突、缺失字段、推断值按约定标记，不静默补齐或取平均。
- **AI 工作空间**：支持 AI 对话、角色化工具装配、模型/API Key 管理、知识库文档接入与检索、MCP 客户端管理；提供 AI 报表与 AI 图表（自适应结果、列表/看板视图、XLSX/PDF 导出）。
- **企业管理后台**：多租户、用户、角色、菜单、部门、岗位、字典、通知、短信/邮件模板、OAuth2 客户端、文件存储配置、定时任务、操作日志、访问日志与监控端点等。
- **完整演示数据与建表脚本**：提供 MES / ERP / WMS / QMS 四套独立 Mock 数据库、知识文档样例，以及 MySQL / PostgreSQL / Oracle / SQL Server / 达梦 / 人大金仓 / openGauss / 瀚高 等多方言 SQL 脚本。

## 技术栈

| 层次 | 技术 |
| --- | --- |
| 后端 | Java 17、Maven 3.9+、Spring Boot 3.5.15、Spring AI 1.1.5、Spring AI MCP Server/Client、MyBatis-Plus、Druid、Redis（Redisson）、Quartz、Spring Security |
| 数据与接口 | MySQL 8（默认演示配置）、Redis 6+、Knife4j / Springdoc OpenAPI、MCP Streamable HTTP |
| 前端 | Vue 3.5、Vite 8、TypeScript、Element Plus 2.13、Pinia、Vue Router、Vue I18n、UnoCSS、ECharts、Axios、pnpm |
| 校验器 | Python 3（标准库实现）、`unittest` |
| 工程化 | Maven 多模块、Mock 数据集、SQL 多方言脚本、Docker Compose 示例 |

## 目录结构

```text
.
├── README.md                 # 中文说明
├── README.en.md              # English README
├── LICENSE                   # MIT
├── .gitignore
├── backend/                  # 后端工程（Maven 多模块）
│   ├── starPivot-server/     # 启动入口、全局配置
│   ├── starPivot-module-ai/  # AI 对话、模型/密钥、知识库、角色、MCP 客户端、自适应报表
│   ├── starPivot-module-system/ # 用户、角色、权限、租户、字典、OAuth2 等
│   ├── starPivot-module-infra/  # 文件、定时任务、日志、代码生成等
│   ├── starPivot-framework/  # Web / Security / MyBatis / Redis / Job / MQ 等公共 Starter
│   ├── starPivot-dependencies/ # 依赖版本管理
│   ├── starPivot-mcp-{mes,erp,wms,qms,mdm}/ # 单系统只读 MCP 查询包
│   ├── starPivot-mcp-composite/ # 跨系统领域服务层 MCP
│   ├── sql/                  # 多数据库方言的建表与补丁 SQL
│   ├── mock-data/            # MES / ERP / WMS / QMS Mock 数据集与知识文档
│   └── script/               # Docker、HTTP Client、LiveKit、部署与 Jenkins 示例
├── frontend/                 # Vue 3 管理台与 AI 页面
│   ├── src/views/ai/         # 对话、模型、知识库、MCP、报表、图表
│   ├── .env                  # 基础默认配置（无真实凭据）
│   ├── .env.local            # 本地联调默认配置（无真实凭据）
│   └── .env.example          # 可复制修改的环境变量示例
└── verifier/                 # Python 输出校验器（源码 + 单测）
```

## 快速开始

### 1. 环境要求

- JDK 17+
- Maven 3.9+
- MySQL 8.0+（默认使用 MySQL；其他数据库方言脚本见 `backend/sql/`）
- Redis 6+
- Node.js >= 20.19，pnpm >= 8.6
- Python 3.10+（仅 Verifier 功能需要，建议 Python 3.11+）
- Docker / Docker Compose（可选，用于快速启动 MySQL 与 Redis）

### 2. 启动基础设施（可选）

仓库提供本地 MySQL 8 + Redis 7 的 Compose 示例：

```bash
cd backend/script/docker
cp docker.env.example .env
# 编辑 .env，把 change-me-* 替换为自行生成的强口令
docker compose --env-file .env up -d
```

如果已有可用的 MySQL 与 Redis，可以直接跳到下一步。默认端口：MySQL `3306`、Redis `6379`。

### 3. 初始化数据库

创建数据库与业务账号（将尖括号内容替换为你的实际值）：

```sql
CREATE DATABASE IF NOT EXISTS starpivot_db
  DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER IF NOT EXISTS 'starpivot'@'%' IDENTIFIED BY '<YOUR_DB_PASSWORD>';
GRANT ALL PRIVILEGES ON starpivot_db.* TO 'starpivot'@'%';
FLUSH PRIVILEGES;
```

按顺序导入 MySQL 脚本（其余数据库方言可按需选用 `backend/sql/` 下对应目录）：

```bash
cd backend
mysql -h 127.0.0.1 -P 3306 -u <YOUR_DB_USER> -p starpivot_db < sql/mysql/starPivot.sql
mysql -h 127.0.0.1 -P 3306 -u <YOUR_DB_USER> -p starpivot_db < sql/mysql/starpivot-module-ai.sql
mysql -h 127.0.0.1 -P 3306 -u <YOUR_DB_USER> -p starpivot_db < sql/mysql/starpivot-mcp-client.sql
mysql -h 127.0.0.1 -P 3306 -u <YOUR_DB_USER> -p starpivot_db < sql/mysql/starpivot-fix-ai-message-content.sql

for f in \
  starpivot-t26-audit.sql \
  starpivot-t27-focus.sql \
  starpivot-t52-adaptive-menus.sql \
  starpivot-t53-adaptive-dataset.sql \
  starpivot-t54-adaptive-plan.sql \
  starpivot-t61-adaptive-permissions.sql \
  starpivot-t63-export-audit.sql; do
  mysql -h 127.0.0.1 -P 3306 -u <YOUR_DB_USER> -p starpivot_db < "sql/mysql/$f"
done
```

说明：

- `starPivot.sql` 是基座与后台管理数据；`starpivot-module-ai.sql` 及后续补丁增加 AI、审计、会话焦点、自适应报表等能力；这些补丁为幂等或可重复执行的脚本。
- `quartz.sql` 仅在启用 Quartz JDBC JobStore 时需要；`local` profile 默认关闭了 Quartz 自动配置。
- 如需体验 MCP 查询，继续导入 `backend/mock-data/` 下的四套 Mock 数据并创建只读账号，详见 [Mock 数据说明](backend/mock-data/README.md)。

### 4. 配置并启动后端基座

所有敏感项均通过环境变量或占位符配置，至少需要设置数据库口令：

```bash
cd backend
export STARPIVOT_DB_PASSWORD='<YOUR_DB_PASSWORD>'
# 可选：如 Redis 设置了密码
# export STARPIVOT_REDIS_PASSWORD='<YOUR_REDIS_PASSWORD>'
# 可选：若不使用默认本地 URL，可覆盖 STARPIVOT_DB_URL / STARPIVOT_REDIS_HOST 等

mvn -pl starPivot-server -am clean package -DskipTests
java -jar starPivot-server/target/starPivot-server.jar --spring.profiles.active=local
```

- 基座默认监听 `48080`，管理接口前缀 `/admin-api`；Swagger 默认位于 `http://localhost:48080/swagger-ui`。
- 首次本地演示账号：用户名 `admin`，口令 `change-me`（仅占位演示用途，请登录后立即修改；生产部署前请禁用或重置示例账号）。
- 登录租户默认为 `星枢`，需与 `frontend/.env` 的 `VITE_APP_DEFAULT_LOGIN_TENANT` 一致。

### 5. 启动前端

```bash
cd frontend
pnpm install
pnpm dev
```

默认访问 `http://localhost:5173`。前端通过 `VITE_BASE_URL` 指向 `http://localhost:48080`，接口前缀为 `VITE_API_URL=/admin-api`；本地环境文件已提供联调默认值，可按需覆盖。

生产构建：

```bash
pnpm build          # 等价于 pnpm build:local；产物输出到 VITE_OUT_DIR（默认 dist）
```

### 6. 启动 MCP 查询包（使用跨系统查询时）

六个包均为独立进程，建议先完成 `mvn clean package -DskipTests`（或分别 `-pl <module> -am package`）：

| 模块 | 默认端口 | MCP 端点 | 能力摘要 |
| --- | --- | --- | --- |
| `starPivot-mcp-mes` | 48090 | `/mcp` | 工单列表、工单、工艺路线、报工、不良（5 个工具） |
| `starPivot-mcp-erp` | 48092 | `/mcp` | 销售订单、BOM、物料（3 个工具） |
| `starPivot-mcp-wms` | 48094 | `/mcp` | 批次库存、出入库履历、质量状态、物料库存（4 个工具） |
| `starPivot-mcp-qms` | 48096 | `/mcp` | 来料检验、制程不良、不合格品 NCR（3 个工具） |
| `starPivot-mcp-mdm` | 48098 | `/mcp` | 主数据来源、物料/单位/批次号/检验单映射（5 个工具） |
| `starPivot-mcp-composite` | 48100 | `/mcp` | 依赖自述、工单齐套、批次追溯、工单质量（4 个工具） |

示例：

```bash
cd backend
# 先导入 Mock 数据并设置只读账号环境变量（详见 backend/mock-data/README.md）
export STARPIVOT_MCP_DB_USERNAME=starpivot_mock_ro
export STARPIVOT_MCP_DB_PASSWORD='<YOUR_READONLY_PASSWORD>'

java -jar starPivot-mcp-mes/target/starPivot-mcp-mes.jar
java -jar starPivot-mcp-erp/target/starPivot-mcp-erp.jar
java -jar starPivot-mcp-wms/target/starPivot-mcp-wms.jar
java -jar starPivot-mcp-qms/target/starPivot-mcp-qms.jar
java -jar starPivot-mcp-mdm/target/starPivot-mcp-mdm.jar
java -jar starPivot-mcp-composite/target/starPivot-mcp-composite.jar
```

- `composite` 不直连数据库，默认调用 `48090/48092/48094/48096/48098` 的 `/mcp` 端点；如需改地址，请编辑 `backend/starPivot-mcp-composite/src/main/resources/application.yml` 的 `starpivot.composite.sources`。
- 基座侧 MCP 客户端采用运行时管理（关闭了启动期静态连接）；登录后台在「AI 大模型 → MCP 客户端」中维护连接配置，并关联到 AI 角色即可为模型装配工具。
- 模型 API Key 可以在后台「AI 大模型 → API 密钥」中配置，也可以通过对应环境变量（`OPENAI_API_KEY`、`ANTHROPIC_API_KEY`、`DASHSCOPE_API_KEY`、`DEEPSEEK_API_KEY` 等）提供；仓库 SQL 中仅保留 `change-me-ai-api-key-*` 占位符。

### 7. 校验器（可选）

```bash
cd verifier
python -m unittest discover -s tests -v
```

基座 `local` profile 默认启用 Verifier（`starpivot.verifier.enable: true`），默认从后端工作目录解析 `../verifier`。`dev` profile 如需启用，请在配置中打开 `starpivot.verifier.enable`；目录不同时可通过 `STARPIVOT_VERIFIER_HOME` 覆盖。

## 配置说明

### 后端主要环境变量

| 变量 | 默认值 / 示例 | 说明 |
| --- | --- | --- |
| `STARPIVOT_DB_URL` | `jdbc:mysql://127.0.0.1:3306/starpivot_db?...` | 基座主/从数据源 JDBC 地址 |
| `STARPIVOT_DB_USERNAME` | `starpivot` | 基座数据库账号 |
| `STARPIVOT_DB_PASSWORD` | `change-me` | **必须改为自己的强口令** |
| `STARPIVOT_REDIS_HOST` / `STARPIVOT_REDIS_PORT` / `STARPIVOT_REDIS_DATABASE` | `127.0.0.1` / `6379` / `0` | Redis 连接 |
| `STARPIVOT_REDIS_PASSWORD` | 空 | Redis 口令（如启用） |
| `STARPIVOT_ENCRYPTOR_PASSWORD` | `change-me-16char` | MyBatis-Plus 字段加解密密钥，请替换为 16/24/32 位随机值 |
| `STARPIVOT_LOG_DIR` | `./logs` | 后端与 MCP 日志目录 |
| `STARPIVOT_VERIFIER_HOME` | `../verifier` | Verifier 包所在目录（相对后端工作目录） |
| `STARPIVOT_SECURITY_MOCK_ENABLE` | `false` | 开发调试用 mock 登录开关；默认关闭 |
| `STARPIVOT_SECURITY_MOCK_SECRET` | 空 | mock 登录密钥；关闭或留空时 mock 登录不会生效 |
| `STARPIVOT_API_ENCRYPT_REQUEST_KEY` / `STARPIVOT_API_ENCRYPT_RESPONSE_KEY` | 占位符 | 启用 API 传输加密时与前端保持一致的 16/24/32 位 AES 密钥 |
| `STARPIVOT_RABBITMQ_USERNAME` / `STARPIVOT_RABBITMQ_PASSWORD` | `guest` / `change-me` | 仅在启用 RabbitMQ 时使用 |
| `STARPIVOT_ADMIN_CLIENT_USERNAME` / `STARPIVOT_ADMIN_CLIENT_PASSWORD` | `admin` / `change-me` | Spring Boot Admin 客户端凭据 |
| `STARPIVOT_MCP_DB_USERNAME` / `STARPIVOT_MCP_DB_PASSWORD` | `starpivot_mock_ro` / `change-me` | 五个单系统 MCP 共用的只读数据库账号；口令需自行设置 |
| `STARPIVOT_MCP_MES_DB_URL`、`STARPIVOT_MCP_ERP_DB_URL`、`STARPIVOT_MCP_WMS_DB_URL`、`STARPIVOT_MCP_QMS_DB_URL`、`STARPIVOT_MCP_MDM_DB_URL` | 各 Mock 库本地 JDBC URL | 各 MCP 独立覆盖数据源地址 |
| `OPENAI_API_KEY` 等模型密钥 | `your-api-key` | 由管理员通过环境变量或后台「API 密钥」配置；不要提交真实 Key |
| 第三方登录/地图/快递等变量 | 占位符或空 | `JUSTAUTH_ENABLED`（默认 `false`）、`WX_*`、`DINGTALK_*`、`WECOM_*`、`ALIPAY_*`、`TENCENT_LBS_KEY`、`KUAIDI_*` 等，按需填写 |

其他可选的第三方能力（邮件、短信、云存储、支付回调、微信公众号/小程序、企业微信、钉钉、支付宝、腾讯位置服务、快递查询、LiveKit 等）在配置中均以占位符或空值提供，未填写时对应页面/功能保持可配置状态而不会复用任何旧凭据。`application-local.yaml` 与 `application-dev.yaml` 是示例 profile；请按你的部署方式通过环境变量覆盖。

### 前端主要环境变量

前端基础默认值见 `frontend/.env`，本地联调默认值见 `frontend/.env.local`，完整可复制模板见 `frontend/.env.example`：

| 变量 | 说明 |
| --- | --- |
| `VITE_BASE_URL` / `VITE_API_URL` | 后端地址与接口前缀，默认 `http://localhost:48080` / `/admin-api` |
| `VITE_PORT` / `VITE_OPEN` | 开发端口与自动打开浏览器，默认 `5173` / `true` |
| `VITE_APP_DEFAULT_LOGIN_TENANT` | 默认登录租户名，需与数据库 `system_tenant.name` 一致 |
| `VITE_APP_DEFAULT_LOGIN_USERNAME` / `VITE_APP_DEFAULT_LOGIN_PASSWORD` | 默认登录账号口令；仓库中留空，由用户手工输入（不要在公开仓库填写真实凭据） |
| `VITE_APP_CAPTCHA_ENABLE` | 验证码开关；本地默认关闭便于演示，生产请开启 |
| `VITE_APP_API_ENCRYPT_ENABLE` | API 传输加密开关，默认 `false`；开启时需与后端算法和密钥保持一致 |
| `VITE_APP_API_ENCRYPT_REQUEST_KEY` / `VITE_APP_API_ENCRYPT_RESPONSE_KEY` | 传输加密密钥占位符，按需由部署者填入自己的密钥 |
| `VITE_APP_BAIDU_CODE` / `VITE_BAIDU_MAP_KEY` | 百度统计 / 百度地图 Key 占位符，按需申请填写 |

## 安全与部署注意事项

- **仓库不包含真实凭据**：数据库口令、模型 API Key、第三方 OAuth/短信/邮件/云存储密钥、默认登录口令、API 加密密钥等均已移除，改为环境变量或占位符；请勿把自己填好的 `.env.local`、`.env` 或环境变量值再提交回仓库。
- **示例账号仅用于本地演示**：SQL 中 `system_users` 的密码字段是占位口令 `change-me` 的 BCrypt 哈希。首次登录后请立即修改口令；公开部署前请重置/禁用所有示例账号，并设置你自己的初始密码策略（`infra_config` 中的 `system.user.init-password` 已置空，导入用户前请在后台配置）。
- **不要开启默认 mock 登录**：`STARPIVOT_SECURITY_MOCK_ENABLE` 默认为 `false`；`STARPIVOT_SECURITY_MOCK_SECRET` 为空时即使开关被打开也拒绝 mock 认证。仅应在隔离的本地调试环境显式设置两者。
- **API 传输加密默认关闭**：如需启用，请在后端与前端同时设置 `enable` 以及匹配的 16/24/32 位 AES 密钥或 RSA 密钥对，密钥通过环境变量/部署平台注入。
- **第三方能力**：社交登录、邮件、短信、云存储、支付、快递、LiveKit 等默认使用占位符或关闭状态；实际启用前请在后台或部署环境中填写自己的配置，并按最小权限原则收紧回调地址、CORS 与公网暴露面。
- **只读数据边界**：MCP 查询包只应使用只读数据库账号（仅 `SELECT`），生产环境不要给 MCP 配置写权限；`composite` 通过下游 MCP 取数，不直接访问业务库。
- **SQL 演示数据**：AI 聊天记录、知识库文档、邮件账号、第三方社交客户端等样例数据已从公开 SQL 中移除或脱敏；初始化 SQL 中的 AI Key 行均为 `change-me-*` 占位符，请在后台替换为你自己的密钥或删除不需要的行。

## 常见问题

- **前端能打开但登录失败**：确认 MySQL 已按顺序导入 SQL、后端 `48080` 正常启动、`.env` 中默认租户名 `星枢` 与 `system_tenant.name` 一致；查看后端日志与浏览器网络请求。
- **AI 页面提示模型不可用**：在后台配置 API Key（并把占位符替换为你自己的 Key）；如需跨系统查询，确认相关 MCP 进程已启动并在「MCP 客户端」中建立连接、在 AI 角色中关联对应 MCP 客户端。
- **启动报数据库连接失败**：检查 `STARPIVOT_DB_PASSWORD` 等环境变量，确保 `starpivot_db` 已创建且账号有权限；如果使用非默认地址，覆盖 `STARPIVOT_DB_URL`。
- **端口被占用**：后端默认 `48080`，前端 `5173`，MCP 为 `48090/48092/48094/48096/48098/48100`；可通过启动参数或环境变量调整。
- **Verifier 不工作**：确认 Python 在 `PATH` 中，且 `STARPIVOT_VERIFIER_HOME` 指向包含 `verifier/` 包的目录（默认 `../verifier`，相对于后端启动目录）；或在配置中关闭 `starpivot.verifier.enable`。

## 许可证

本项目遵循 MIT 许可证，详见 [LICENSE](LICENSE)。后端与前端目录分别保留了上游项目的原始 MIT 许可声明。
"# starPivot" 
