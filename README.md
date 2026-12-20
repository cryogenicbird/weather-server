# weather-server 天气与课表服务

[bubu 课表 App](https://github.com/cryogenicbird/tt-timetable) 的自建后端：天气代理、用户账号、多格式课表导入和 AI 调课助手，已部署腾讯云轻量（公网可访问）。

## 架构

```
客户端 ──→ nginx :8080 ──轮询──→ 后端实例 #1 :8082
                        └──────→ 后端实例 #2 :8081
                                    ↓
                            MySQL（用户数据，唯一真相）
                            Redis（限流、日配额、全局 Token 预算，跨实例共享）
                                    ↓
                           和风天气 API / DeepSeek / 可选 VLM
```

- **应用无状态**：身份在 JWT 里，限流、配额和 token 预算在 Redis 里，应用实例可水平扩展
- **反向代理**：nginx 轮询分流；`X-Forwarded-For` + `server.forward-headers-strategy=native` 还原真实客户端 IP，保证限流按 IP 生效
- **成本保护 fail-closed**：Redis 不可用时，付费 LLM 接口返回 503 / `code=4007`，不会继续放行请求

## 接口

| 接口 | 说明 | 鉴权 |
|---|---|---|
| `POST /register` | 注册（BCrypt 哈希入库，用户名唯一） | 无 |
| `POST /login` | 登录，返回一年期 JWT（Ed25519 签名） | 无 |
| `GET /weather/hourly/{lat}/{lon}` | 240 小时逐小时预报（响应裁剪，仅下发 App 所需字段） | Bearer token |
| `POST /timetable/convert` | 课表文件导入：按内容识别 xlsx/xls/ICS/PDF/png/jpg，提取后交给 LLM 归一化；图片/扫描版走可选 VLM | Bearer token |
| `POST /agent/chat` | AI 调课助手：查询/新增/移动/删除课程，服务端校验冲突并返回提案，用户确认后保存 | Bearer token |

接口文档（Swagger UI）：`http://124.223.162.5:8080/swagger-ui/index.html`

### 课表导入

- 文件类型按魔数和文本内容识别，不信任前端 MIME / 后缀
- xlsx/xls、ICS、文本型 PDF 走确定或 LLM 归一化；图片/扫描版 PDF 预留 OpenAI 兼容 VLM（默认关闭）
- PDF 使用坐标恢复星期列，避免整篇课表被压成纯文本后全部归到周一；无法恢复时返回 warning，仍由前端人工核对
- 导入结果先进入预览，**不自动保存**；`needsReview` / `warnings` 会随响应返回
- 支持大小限制（默认 10MB）和 zip bomb / MIME 伪装防护
- 图片/扫描版需要配置 `VLM_API_URL`、`VLM_API_KEY`、`VLM_MODEL` 后才可用；未配置时返回 `code=4104`

### AI 助手与成本保护

- 用户每日调用 `/agent/chat` 默认上限 20 次（429 / `code=4006`）
- 全局每日 LLM Token 预算默认 200000，每次调用前 Lua 预扣、调用后按实际 usage 结算（429 / `code=4005`）
- `/timetable/convert` 和 Agent 共用全局 Token 预算；用户日限额只作用于 `/agent/chat`
- Agent 工具循环默认关闭（`agent.loop.enabled=false`），避免模型异常导致不可控调用

## 技术栈

- Java 21 / Spring Boot 4.1.1 / MyBatis / MySQL 8 / Redis / Maven
- 认证：Ed25519 JWT 签发与验签（私钥不进入代码仓库与 jar，CI 现场生成一次性测试密钥）
- 拦截器：限流（Redis 固定窗口 60 次/分，`INCR` + TTL，fail-open）→ 鉴权（未登录 401）
- 课表：Apache POI 5.3.0（Excel）、PDFBox 3.0.3（文本 PDF / 坐标）
- LLM：DeepSeek；Agent 默认 `deepseek-flash`，课表导入单独使用 `deepseek-chat`
- 接口文档：springdoc-openapi 3.1.0

## 配置

凭证通过环境变量 / 本地 `dev-env.ps1`（已被 gitignore）注入，不提交到仓库：

```properties
# LLM
llm.api.url=https://api.deepseek.com/chat/completions
llm.model=deepseek-flash
llm.timetable.model=deepseek-chat   # 课表导入专用，避免 flash 的 reasoning 吃满 max_tokens
llm.max-tokens=1500

# 成本保护
agent.quota.user-daily-limit=20
agent.budget.global-daily-tokens=200000
agent.budget.per-call-reserve-tokens=6000

# 可选 VLM（三项都为空则禁用）
vlm.api.url=${VLM_API_URL:}
vlm.api.key=${VLM_API_KEY:}
vlm.model=${VLM_MODEL:}
```

`LLM_API_KEY` 必须由环境变量提供；`VLM_*` 不配置不影响启动。

## 测试与评测

```bash
.\mvnw.cmd test        # Windows
./mvnw test            # Linux / macOS
```

- **99 个后端自动化测试**：MockMvc、限流、鉴权、Agent、成本保护、导入路由、xlsx/xls/ICS、PDF 文本/扫描检测、VLM 输出校验等
- 真实文件冒烟：xlsx 和文本型 PDF 已用真实学校文件验证；PDF 星期列修复后不会全部归到周一
- Agent 评测：`eval/` 下保留 100 条用例、评测脚本和结果；v5 结果见 [`eval/summary_full_100_v5.md`](eval/summary_full_100_v5.md)（意图/动作 99/100，JSON 100%，P95 约 5.1s）
- GitHub Actions：每次 push 自动执行 `mvnw test`

## 本地运行

```bash
# 依赖：MySQL + Redis；本机没有 Redis 时，付费 LLM 接口会按设计返回 503
ssh -L 3306:localhost:3306 -L 6379:localhost:6379 ubuntu@<服务器IP>

# 注入本地凭证（dev-env.ps1 已 gitignore）
. .\dev-env.ps1
.\mvnw.cmd spring-boot:run
```

建库建表：

```sql
CREATE DATABASE timetable_app CHARACTER SET utf8mb4;
CREATE TABLE timetable_app.users (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    username VARCHAR(50) NOT NULL UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
```

## 部署

单机双实例 + nginx，详见 [`deploy/UPDATE.md`](deploy/UPDATE.md) 与 [`deploy/README.md`](deploy/README.md)（配置、双 systemd 单元、验收与回滚）。

发版流程：

```bash
.\mvnw.cmd package
scp .\target\weather-server-0.0.1-SNAPSHOT.jar ubuntu@<服务器IP>:/home/ubuntu/weather-server-0.0.1-SNAPSHOT.jar.new

# 服务器上：先备份，再一起停、换、起
cd /home/ubuntu
cp -a weather-server-0.0.1-SNAPSHOT.jar weather-server-0.0.1-SNAPSHOT.jar.$(date +%Y%m%d%H%M%S).bak
sudo systemctl stop weather-server weather-server-2
mv weather-server-0.0.1-SNAPSHOT.jar.new weather-server-0.0.1-SNAPSHOT.jar
sudo systemctl start weather-server weather-server-2
```

本版本没有数据库表结构、nginx 或 systemd 配置变更；Redis 是付费 LLM 的硬依赖，部署前先确认 `redis-cli ping` 为 `PONG`。
