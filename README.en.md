# starPivot · Read-Only Cross-System Industrial Query Agent & AI Workspace

[简体中文](README.md) | [English](README.en.md)

starPivot is a read-only, cross-system intelligent query agent and administration platform for manufacturing operations. The backend is built with Java 17, Spring Boot 3.5 and Spring AI 1.1; the console is built with Vue 3 and Element Plus. ERP, MES, WMS and QMS capabilities are exposed as read-only MCP tools so users can ask natural-language questions and receive answers that are traceable, verifiable and resistant to fabrication.

The project is designed for deployment inside an enterprise intranet. It does not take over business systems, perform write-back transactions, or replace an enterprise data platform. Queries stay within templates and MCP tools; final answers pass a deterministic numeric/source verifier, and audit trails are preserved.

> This repository is a curated public showcase. It contains no production credentials. Database connections, model API keys, third-party login/payment/map settings and similar values are provided through environment variables or explicit placeholders. Fill in your own values before first use.

## Features

- **Read-only cross-system Q&A**: Five single-system MCP query packages (MES, ERP, WMS, QMS, MDM) plus a composite domain-service layer for work-order kitting, batch traceability and work-order quality views.
- **Verifiable, traceable answers**: A deterministic Python Verifier compares numbers, document numbers, dates and codes in model output against source tool results and reference documents. Failed checks trigger at most one regeneration; persistent failures fall back to structured tables rendered directly from tool results.
- **Explicit conflicts and gaps**: Cross-system conflicts and missing fields are surfaced explicitly instead of being averaged, backfilled or silently inferred.
- **AI workspace**: AI chat, role-based tool composition, model/API-key management, knowledge-base ingestion/retrieval, runtime MCP client management, and adaptive AI reports/charts with list/dashboard views and XLSX/PDF export.
- **Admin console**: Multi-tenant support, users, roles, menus, departments, positions, dictionaries, notifications, SMS/mail templates, OAuth2 clients, file-storage settings, scheduled jobs, operation/access logs and monitoring endpoints.
- **Demo data and SQL**: Four independent MES/ERP/WMS/QMS mock datasets, knowledge documents and SQL scripts for MySQL, PostgreSQL, Oracle, SQL Server, DM, KingbaseES, openGauss and HighGo.

## Technology Stack

| Layer | Technologies |
| --- | --- |
| Backend | Java 17, Maven 3.9+, Spring Boot 3.5.15, Spring AI 1.1.5, Spring AI MCP Server/Client, MyBatis-Plus, Druid, Redis (Redisson), Quartz, Spring Security |
| Data & APIs | MySQL 8 (default demo profile), Redis 6+, Knife4j / Springdoc OpenAPI, MCP Streamable HTTP |
| Frontend | Vue 3.5, Vite 8, TypeScript, Element Plus 2.13, Pinia, Vue Router, Vue I18n, UnoCSS, ECharts, Axios, pnpm |
| Verifier | Python 3 (standard library), `unittest` |
| Tooling | Multi-module Maven build, mock datasets, multi-dialect SQL, Docker Compose examples |

## Repository Layout

```text
.
├── README.md                 # Chinese README
├── README.en.md              # English README
├── LICENSE                   # MIT
├── .gitignore
├── backend/                  # Maven multi-module backend
│   ├── starPivot-server/     # bootstrap and global configuration
│   ├── starPivot-module-ai/  # AI chat, models/keys, knowledge, roles, MCP clients, adaptive reports
│   ├── starPivot-module-system/ # users, roles, permissions, tenants, dictionaries, OAuth2, etc.
│   ├── starPivot-module-infra/  # files, scheduled jobs, logs, code generation, etc.
│   ├── starPivot-framework/  # shared web/security/MyBatis/Redis/job/MQ starters
│   ├── starPivot-dependencies/ # dependency version management
│   ├── starPivot-mcp-{mes,erp,wms,qms,mdm}/ # read-only single-system MCP packages
│   ├── starPivot-mcp-composite/ # cross-system domain-service MCP
│   ├── sql/                  # multi-dialect schema and patch scripts
│   ├── mock-data/            # MES/ERP/WMS/QMS mocks and knowledge documents
│   └── script/               # Docker, HTTP client, LiveKit, deployment and Jenkins examples
├── frontend/                 # Vue 3 admin console and AI pages
│   ├── src/views/ai/         # chat, models, knowledge, MCP, reports, charts
│   ├── .env                  # safe base defaults
│   ├── .env.local            # safe local-development defaults
│   └── .env.example          # copy-and-edit environment template
└── verifier/                 # Python output verifier (source + tests)
```

## Quick Start

### 1. Prerequisites

- JDK 17+
- Maven 3.9+
- MySQL 8.0+ (MySQL is the default profile; other dialect scripts are under `backend/sql/`)
- Redis 6+
- Node.js >= 20.19 and pnpm >= 8.6
- Python 3.10+ (optional, required only for the Verifier; Python 3.11+ recommended)
- Docker / Docker Compose (optional, convenient for local MySQL and Redis)

### 2. Start Local Infrastructure (Optional)

A Compose example for MySQL 8 and Redis 7 is included:

```bash
cd backend/script/docker
cp docker.env.example .env
# Edit .env and replace every change-me-* value with strong passwords of your own
docker compose --env-file .env up -d
```

If you already have MySQL and Redis, continue to the next step. Default ports: MySQL `3306`, Redis `6379`.

### 3. Initialize the Database

Create the database and an application account. Replace every `<...>` placeholder with your own value:

```sql
CREATE DATABASE IF NOT EXISTS starpivot_db
  DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER IF NOT EXISTS 'starpivot'@'%' IDENTIFIED BY '<YOUR_DB_PASSWORD>';
GRANT ALL PRIVILEGES ON starpivot_db.* TO 'starpivot'@'%';
FLUSH PRIVILEGES;
```

Import the MySQL scripts in this order (other dialect directories under `backend/sql/` can be used as needed):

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

Notes:

- `starPivot.sql` initializes the core platform and admin data; `starpivot-module-ai.sql` and the patches add AI, audit, conversation-focus, adaptive-report and related features. The patches are idempotent or safe to re-run.
- `quartz.sql` is only required when Quartz JDBC JobStore is enabled; the `local` profile disables Quartz auto-configuration by default.
- To try MCP tools, also import the four mock datasets under `backend/mock-data/` and create a read-only account. See [Mock data](backend/mock-data/README.md).

### 4. Configure and Start the Backend

All secrets are configurable through environment variables or placeholders. At minimum, set your database password:

```bash
cd backend
export STARPIVOT_DB_PASSWORD='<YOUR_DB_PASSWORD>'
# Optional: if Redis requires a password
# export STARPIVOT_REDIS_PASSWORD='<YOUR_REDIS_PASSWORD>'
# Optional: override STARPIVOT_DB_URL / STARPIVOT_REDIS_HOST if not using local defaults

mvn -pl starPivot-server -am clean package -DskipTests
java -jar starPivot-server/target/starPivot-server.jar --spring.profiles.active=local
```

- The server listens on `48080` by default and exposes admin APIs under `/admin-api`. Swagger UI is available at `http://localhost:48080/swagger-ui`.
- Local demo login: username `admin`, placeholder password `change-me`. This is a placeholder-only demo account; change it immediately after first login and disable/reset all sample accounts before deploying.
- The default login tenant is `星枢`; it must match `VITE_APP_DEFAULT_LOGIN_TENANT` in `frontend/.env`.

### 5. Start the Frontend

```bash
cd frontend
pnpm install
pnpm dev
```

Open `http://localhost:5173`. The frontend points to `http://localhost:48080` via `VITE_BASE_URL` and uses the `/admin-api` prefix (`VITE_API_URL`). Safe local defaults are provided; override them with your own values when needed.

Production-style build:

```bash
pnpm build          # alias of pnpm build:local; output goes to VITE_OUT_DIR (default: dist)
```

### 6. Start the MCP Packages (for Cross-System Q&A)

Each package runs as an independent process. Build all modules first (`mvn clean package -DskipTests`), or build a module with `-pl <module> -am`:

| Module | Default port | MCP endpoint | Capability summary |
| --- | --- | --- | --- |
| `starPivot-mcp-mes` | 48090 | `/mcp` | Work orders list/detail, routings, reports, defects (5 tools) |
| `starPivot-mcp-erp` | 48092 | `/mcp` | Sales orders, BOM, materials (3 tools) |
| `starPivot-mcp-wms` | 48094 | `/mcp` | Batch stock, stock history, quality state, material stock (4 tools) |
| `starPivot-mcp-qms` | 48096 | `/mcp` | Incoming inspection, process defects, NCR (3 tools) |
| `starPivot-mcp-mdm` | 48098 | `/mcp` | Master-data source and material/unit/batch/inspection mapping (5 tools) |
| `starPivot-mcp-composite` | 48100 | `/mcp` | Source listing, work-order kitting, batch traceability, work-order quality (4 tools) |

Example:

```bash
cd backend
# Import mock data and set the read-only account env vars first; see backend/mock-data/README.md
export STARPIVOT_MCP_DB_USERNAME=starpivot_mock_ro
export STARPIVOT_MCP_DB_PASSWORD='<YOUR_READONLY_PASSWORD>'

java -jar starPivot-mcp-mes/target/starPivot-mcp-mes.jar
java -jar starPivot-mcp-erp/target/starPivot-mcp-erp.jar
java -jar starPivot-mcp-wms/target/starPivot-mcp-wms.jar
java -jar starPivot-mcp-qms/target/starPivot-mcp-qms.jar
java -jar starPivot-mcp-mdm/target/starPivot-mcp-mdm.jar
java -jar starPivot-mcp-composite/target/starPivot-mcp-composite.jar
```

- `composite` connects to no database directly; by default it calls the MCP endpoints at `48090/48092/48094/48096/48098`. Edit `starpivot.composite.sources` in `backend/starPivot-mcp-composite/src/main/resources/application.yml` if you change those addresses.
- MCP clients on the main server are managed at runtime (startup-time static connections are disabled). After logging in, manage connections under “AI Models → MCP Clients” and associate them with an AI role to expose their tools to the model.
- Model API keys can be configured under “AI Models → API Keys” or supplied through provider environment variables (`OPENAI_API_KEY`, `ANTHROPIC_API_KEY`, `DASHSCOPE_API_KEY`, `DEEPSEEK_API_KEY`, etc.). Seed rows in the SQL use only `change-me-ai-api-key-*` placeholders.

### 7. Verifier (Optional)

```bash
cd verifier
python -m unittest discover -s tests -v
```

The `local` profile enables the Verifier (`starpivot.verifier.enable: true`) and resolves `../verifier` relative to the backend working directory. To use it with the `dev` profile, enable `starpivot.verifier.enable` in that profile and override `STARPIVOT_VERIFIER_HOME` if the directory differs.

## Configuration Reference

### Main Backend Environment Variables

| Variable | Default / example | Description |
| --- | --- | --- |
| `STARPIVOT_DB_URL` | `jdbc:mysql://127.0.0.1:3306/starpivot_db?...` | Primary/replica JDBC URL for the platform database |
| `STARPIVOT_DB_USERNAME` | `starpivot` | Platform database user |
| `STARPIVOT_DB_PASSWORD` | `change-me` | **Must be replaced with your own strong password** |
| `STARPIVOT_REDIS_HOST` / `STARPIVOT_REDIS_PORT` / `STARPIVOT_REDIS_DATABASE` | `127.0.0.1` / `6379` / `0` | Redis connection |
| `STARPIVOT_REDIS_PASSWORD` | empty | Redis password, if enabled |
| `STARPIVOT_ENCRYPTOR_PASSWORD` | `change-me-16char` | MyBatis-Plus field encryption key; use a random 16/24/32-character value |
| `STARPIVOT_LOG_DIR` | `./logs` | Log directory for backend and MCP services |
| `STARPIVOT_VERIFIER_HOME` | `../verifier` | Location of the Verifier package relative to the backend working directory |
| `STARPIVOT_SECURITY_MOCK_ENABLE` | `false` | Development-only mock-login switch; off by default |
| `STARPIVOT_SECURITY_MOCK_SECRET` | empty | Mock-login secret; mock login is rejected when empty even if enabled |
| `STARPIVOT_API_ENCRYPT_REQUEST_KEY` / `STARPIVOT_API_ENCRYPT_RESPONSE_KEY` | placeholders | Matching AES/RSA keys when API transport encryption is enabled |
| `STARPIVOT_RABBITMQ_USERNAME` / `STARPIVOT_RABBITMQ_PASSWORD` | `guest` / `change-me` | Only needed when RabbitMQ is used |
| `STARPIVOT_ADMIN_CLIENT_USERNAME` / `STARPIVOT_ADMIN_CLIENT_PASSWORD` | `admin` / `change-me` | Spring Boot Admin client credentials |
| `STARPIVOT_MCP_DB_USERNAME` / `STARPIVOT_MCP_DB_PASSWORD` | `starpivot_mock_ro` / `change-me` | Shared read-only database account for the five single-system MCP packages; set your own password |
| `STARPIVOT_MCP_MES_DB_URL`, `STARPIVOT_MCP_ERP_DB_URL`, `STARPIVOT_MCP_WMS_DB_URL`, `STARPIVOT_MCP_QMS_DB_URL`, `STARPIVOT_MCP_MDM_DB_URL` | local JDBC URLs for each mock database | Per-package database URL overrides |
| `OPENAI_API_KEY` and other model keys | `your-api-key` | Supply via environment or the Admin UI “API Keys” page; never commit real keys |
| Third-party login/map/express variables | placeholders or empty | `JUSTAUTH_ENABLED` (default `false`), `WX_*`, `DINGTALK_*`, `WECOM_*`, `ALIPAY_*`, `TENCENT_LBS_KEY`, `KUAIDI_*`, etc.; fill in only what you use |

Optional capabilities (mail, SMS, cloud file storage, payment callbacks, WeChat MP/mini-program, WeCom, DingTalk, Alipay, Tencent Location Service, express tracking, LiveKit, etc.) are represented by placeholders or empty values and can be configured in the Admin UI or through environment variables. `application-local.yaml` and `application-dev.yaml` are example profiles; override them through environment variables for your deployment.

### Main Frontend Environment Variables

Base defaults are in `frontend/.env`, local-development defaults in `frontend/.env.local`, and a fully commented template in `frontend/.env.example`:

| Variable | Description |
| --- | --- |
| `VITE_BASE_URL` / `VITE_API_URL` | Backend origin and API prefix; defaults `http://localhost:48080` / `/admin-api` |
| `VITE_PORT` / `VITE_OPEN` | Dev server port and auto-open browser; defaults `5173` / `true` |
| `VITE_APP_DEFAULT_LOGIN_TENANT` | Default tenant name; must match `system_tenant.name` in the database |
| `VITE_APP_DEFAULT_LOGIN_USERNAME` / `VITE_APP_DEFAULT_LOGIN_PASSWORD` | Optional login prefill; left empty in this repo so users enter their own credentials |
| `VITE_APP_CAPTCHA_ENABLE` | Captcha switch; disabled by default for local demo, enable it in production |
| `VITE_APP_API_ENCRYPT_ENABLE` | API transport encryption switch; defaults to `false`; when enabled, keys must match the backend |
| `VITE_APP_API_ENCRYPT_REQUEST_KEY` / `VITE_APP_API_ENCRYPT_RESPONSE_KEY` | Encryption key placeholders to be filled by the deployer if needed |
| `VITE_APP_BAIDU_CODE` / `VITE_BAIDU_MAP_KEY` | Baidu Analytics / Baidu Map key placeholders; leave empty if unused |

## Security and Deployment Notes

- **No real credentials are shipped.** Database passwords, model API keys, third-party OAuth/SMS/mail/cloud-storage secrets, default login passwords and API-encryption keys were removed and replaced with environment variables or placeholders. Do not commit the `.env.local`/`.env` files or environment values you fill in with real secrets.
- **Demo accounts are for local use only.** The password hashes for `system_users` in the SQL seed correspond to the placeholder password `change-me`. Change them after first login, and reset or disable sample accounts before any public deployment. The seed `system.user.init-password` value is empty; configure your own policy before importing users.
- **Do not enable mock login by default.** `STARPIVOT_SECURITY_MOCK_ENABLE` is `false`; when `STARPIVOT_SECURITY_MOCK_SECRET` is empty, mock authentication is rejected even if the switch is turned on. Enable both only in an isolated local debugging environment.
- **API encryption is off by default.** If enabled, configure matching backend/frontend keys via environment variables or your deployment secret manager.
- **Third-party services are opt-in.** Social login, mail, SMS, cloud storage, payments, express tracking and LiveKit use placeholders or disabled defaults. Before enabling them, provide your own settings and tighten callback URLs, CORS rules and public exposure.
- **Read-only data boundary.** MCP packages should use a read-only database account (SELECT only). Never grant write permissions to MCP services in production. `composite` fetches data through downstream MCP services rather than connecting to databases directly.
- **Sanitized demo SQL.** AI chat messages, knowledge documents, mail accounts and third-party social client rows were removed or sanitized in the public SQL dumps. Seeded AI key rows contain `change-me-*` placeholders only; replace or remove them in the Admin UI as appropriate.

## Troubleshooting

- **Frontend loads but login fails**: verify that the SQL scripts were imported in order, the backend is listening on `48080`, and the default tenant `星枢` in `.env` matches `system_tenant.name`; inspect backend logs and browser network requests.
- **AI page reports unavailable models**: add your own API keys in the Admin UI (replace the placeholder rows), and for cross-system queries make sure the relevant MCP packages are running, registered under “MCP Clients”, and linked to the AI role.
- **Database connection errors**: check `STARPIVOT_DB_PASSWORD` and other environment variables, confirm the database exists and the account has privileges, or override `STARPIVOT_DB_URL`.
- **Port conflicts**: backend defaults to `48080`, frontend to `5173`, MCP packages to `48090/48092/48094/48096/48098/48100`; override through launch arguments or environment variables.
- **Verifier unavailable**: ensure Python is on `PATH` and `STARPIVOT_VERIFIER_HOME` points to the directory containing the `verifier/` package (default `../verifier` relative to the backend working directory), or disable `starpivot.verifier.enable`.

## License

MIT. See [LICENSE](LICENSE). The original MIT notices from upstream projects are retained in the `backend/` and `frontend/` directories.
