# starPivot 前端工程

基于 Vue 3、Vite、Element Plus、TypeScript、Pinia 与 Vue Router 的管理台与 AI 工作空间。完整项目说明、后端启动与数据库初始化步骤见仓库根目录的 [README](../README.md) / [English README](../README.en.md)。

## 开发与构建

要求 Node.js >= 20.19、pnpm >= 8.6。

```bash
pnpm install
pnpm dev        # 本地开发，默认 http://localhost:5173
pnpm build      # 例如本地演示构建；其他模式见 package.json
pnpm ts:check   # 可选：TypeScript 检查
```

本项目保留的构建脚本：

- `pnpm dev`：加载本地配置启动 Vite 开发服务器；
- `pnpm build`（等价 `pnpm build:local`）：本地演示构建，产物输出到 `dist/`；
- `pnpm build:dev` / `build:test` / `build:stage` / `build:prod`：不同环境模式构建。

## 环境配置

- `.env`：基础默认值（标题、端口、租户、验证码、安全占位符等），不含真实凭据。
- `.env.local`：本地联调默认值（后端 `http://localhost:48080`、接口前缀 `/admin-api`、本地演示关闭验证码等），可安全提交。
- `.env.example`：包含全部常用变量的可复制模板；需要自定义时复制为 `.env.local` 或对应模式文件再修改。
- 默认登录账号口令留空，由用户手工输入；不要在公开仓库填写真实凭据。

关键变量：

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `VITE_BASE_URL` | `http://localhost:48080` | 后端服务地址 |
| `VITE_API_URL` | `/admin-api` | 管理端接口前缀 |
| `VITE_PORT` | `5173` | 本地开发端口 |
| `VITE_APP_DEFAULT_LOGIN_TENANT` | `星枢` | 默认租户名，需与数据库租户名称一致 |
| `VITE_APP_DEFAULT_LOGIN_USERNAME` / `VITE_APP_DEFAULT_LOGIN_PASSWORD` | 空 | 登录页预填账号口令（可选；请自行输入） |
| `VITE_APP_CAPTCHA_ENABLE` | 本地 `false` / 基础 `true` | 验证码开关，生产环境请开启 |
| `VITE_APP_API_ENCRYPT_ENABLE` | `false` | API 传输加密开关；启用时需与后端密钥匹配 |
| `VITE_APP_BAIDU_CODE` / `VITE_BAIDU_MAP_KEY` | 空 | 百度统计 / 地图 Key，占位符由部署者填写 |

## 页面结构

- `src/views/Login`：登录、注册、找回密码与第三方登录入口；
- `src/views/ai/chat`：AI 对话；
- `src/views/ai/model`：模型、API 密钥、角色配置；
- `src/views/ai/knowledge`：知识库、文档与分段；
- `src/views/ai/mcp`：MCP 客户端配置；
- `src/views/ai/report`、`src/views/ai/chart`：AI 报表与 AI 图表；
- `src/views/system`、`src/views/infra`：系统管理与基础设施管理页面。

所有第三方地图、统计、OAuth 等配置均为占位符或环境变量；参考 `.env.example` 按需填写。
