# 服务器更新指南：成本保护 + 课表导入扩展

> 目标：把当前工作区的 `weather-server` 更新到线上双实例（8081/8082，nginx 8080）。
> 本版本包含：任务 2/3 成本保护、xlsx/xls/ICS/PDF 导入、PDF 星期列恢复、导入专用 `deepseek-chat`、VLM 预留。
> 本版本**没有数据库表结构变更**；**不需要升级 Redis 版本，也不需要新的 Redis 配置**。
> 但 Redis 从“仅限流”变成了“付费 LLM 的硬依赖”：Redis 不可用时 `/agent/chat` 和 `/timetable/convert` 会 fail-closed 返回 503。

## 0. 先确认这次改了什么

- 用户每日 20 次：`/agent/chat`，超限 HTTP 429 `code=4006`
- 全局每日 200000 tokens：每次真实 LLM 调用前 Lua 预扣、调用后结算，超限 HTTP 429 `code=4005`
- Redis 不可用：HTTP 503 `code=4007`（成本保护 fail-closed）
- 前端：4005/4006/4004/4007 友好提示，失败时恢复输入框
- 全局 Token 预算在 `LlmClient` 层，因此 `/timetable/convert` 也会消耗全局预算
- 单用户 20 次只限制 `/agent/chat`（按任务 2 的口径）
- 课表导入：xlsx/xls/ICS/文本 PDF 可用；图片/扫描版 PDF 需要配置 VLM，默认禁用
- PDF 按坐标恢复星期列，避免文本层丢失星期后全部归到周一；仍保留 `needsReview` 和 warnings
- 课表导入单独使用 `llm.timetable.model=deepseek-chat`，Agent 继续使用 `llm.model=deepseek-flash`
- 前端上传使用安全 ASCII 文件名，规避 React Native FormData 的 RFC 5987 `filename*` 括号问题
- 没有 MySQL 表结构变更；没有 nginx 配置变更；没有 systemd 配置变更

## 1. 本地构建前检查

在 Windows 本机项目目录：

```powershell
cd D:\pros\tt\weather-server\weather-server\weather-server
. .\dev-env.ps1

# 必须全绿：当前应为 99 个测试
.\mvnw.cmd test

# 构建 jar（测试会再跑一次）
.\mvnw.cmd package

# 记录校验值，稍后和服务器对比
Get-FileHash .\target\weather-server-0.0.1-SNAPSHOT.jar -Algorithm SHA256
```

确认 `dev-env.ps1`、`eval/results_*` 等没有准备提交到 Git；本指南不涉及 secrets。

## 2. 上传前：服务器 Redis 检查

登录服务器：

```bash
ssh ubuntu@<server>
```

先确认 Redis 活着（不需要升级 Redis）：

```bash
redis-cli ping
# 期望：PONG
sudo systemctl status redis-server --no-pager
```

如果服务名是 `redis` 而不是 `redis-server`，按实际服务名检查：

```bash
systemctl list-units --type=service | grep -i redis
```

两个后端实例都通过 `application.properties` 连 `localhost:6379`。如果 Redis 不在本机或端口不同，先确认线上配置，不要盲改。

> 本地 Windows 没有 Redis 时，`/agent/chat` 会直接 503；线上必须先保证 Redis 正常。

## 3. 备份线上当前版本

```bash
TS=$(date +%Y%m%d%H%M%S)
cd /home/ubuntu
cp -a weather-server-0.0.1-SNAPSHOT.jar weather-server-0.0.1-SNAPSHOT.jar.${TS}.bak
mkdir -p backup-systemd-${TS}
sudo cp -a /etc/systemd/system/weather-server.service \
  /etc/systemd/system/weather-server-2.service \
  /home/ubuntu/backup-systemd-${TS}/
```

**不要备份或覆盖 `/home/ubuntu/secrets` 里的密钥**；本版本不需要改密钥。

## 4. 上传并替换 jar

本机：

```powershell
scp .\target\weather-server-0.0.1-SNAPSHOT.jar ubuntu@<server>:/home/ubuntu/weather-server-0.0.1-SNAPSHOT.jar.new
```

服务器核对：

```bash
cd /home/ubuntu
sha256sum weather-server-0.0.1-SNAPSHOT.jar.new
```

和本机 `Get-FileHash` 的 SHA256 对上后再继续。

```bash
# 两个实例共享同一个 jar，一起停，换完一起启动
sudo systemctl stop weather-server weather-server-2

mv weather-server-0.0.1-SNAPSHOT.jar.new weather-server-0.0.1-SNAPSHOT.jar

sudo systemctl start weather-server weather-server-2
sudo systemctl status weather-server weather-server-2 --no-pager
```

本版本没有 systemd unit 变化，正常情况下不需要 `daemon-reload`。如果你额外加了 `Environment=` 配置，才需要：

```bash
sudo systemctl daemon-reload
```

## 5. 上线验收

### 5.1 进程和端口

```bash
sudo systemctl is-active weather-server weather-server-2
ss -lntp | grep -E ':(8081|8082)\b'
```

日志：

```bash
journalctl -u weather-server -u weather-server-2 -n 100 --no-pager
```

### 5.2 nginx / 双实例

```bash
curl -fsS -o /dev/null -w '8081=%{http_code}\n' http://127.0.0.1:8081/swagger-ui/index.html
curl -fsS -o /dev/null -w '8082=%{http_code}\n' http://127.0.0.1:8082/swagger-ui/index.html
curl -fsS -o /dev/null -w 'nginx=%{http_code}\n' http://127.0.0.1:8080/swagger-ui/index.html
```

### 5.3 发一次 Agent 请求

用 App 登录拿 token，或者用测试账号 JWT（**不要把 token 写进脚本/日志**）：

```bash
curl -sS -X POST http://127.0.0.1:8080/agent/chat \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"timetableText":"","currentWeek":10,"messages":[{"role":"user","content":"你好"}],"memory":[]}'
```

期望返回 HTTP 200 且 JSON 中有 `"code":0`。  
如果返回：

- `503 / code=4007`：Redis 不可达或 Lua 执行异常，先查 Redis
- `429 / code=4006`：这个账号今天 20 次用完了
- `429 / code=4005`：全局 200000 tokens 预算用完了

### 5.4 Redis 新 key

服务器时区可能是 UTC，key 用 `Asia/Shanghai` 日期：

```bash
TODAY=$(TZ=Asia/Shanghai date +%F)
redis-cli --scan --pattern 'agent:quota:user:*'
redis-cli --scan --pattern "agent:budget:tokens:${TODAY}"
redis-cli TTL "agent:budget:tokens:${TODAY}"
```

一次成功请求后应能看到：

- `agent:quota:user:<username>:<yyyy-MM-dd>`
- `agent:budget:tokens:<yyyy-MM-dd>`
- TTL 约 172800 秒（48 小时）

**不要对线上 Redis 执行 `FLUSHDB` / `FLUSHALL`。**

## 6. 配置覆盖（可选）

默认值：

```properties
agent.quota.user-daily-limit=20
agent.budget.global-daily-tokens=200000
agent.budget.per-call-reserve-tokens=6000

# LLM：Agent 用 flash，课表导入单独用 chat（避免 reasoning 吃满 max_tokens）
llm.model=deepseek-flash
llm.timetable.model=deepseek-chat
llm.max-tokens=1500
```

线上需要临时调整时，建议在两个 systemd unit 中加 `Environment=`，然后 `daemon-reload` + 重启，而不是改 jar 里的 properties：

```ini
Environment=AGENT_QUOTA_USER_DAILY_LIMIT=20
Environment=AGENT_BUDGET_GLOBAL_DAILY_TOKENS=200000
```

注意：默认 20 次/天的配置下，**任何 100 条评测都会在第 21 次左右被拦截**；评测应在测试环境/临时提高限额后跑，不要在生产环境放开限额。

## 7. 回滚

```bash
cd /home/ubuntu
sudo systemctl stop weather-server weather-server-2
cp -a weather-server-0.0.1-SNAPSHOT.jar.<TS>.bak weather-server-0.0.1-SNAPSHOT.jar
sudo systemctl start weather-server weather-server-2
sudo systemctl status weather-server weather-server-2 --no-pager
```

回滚不需要删 Redis 新 key：旧版本不读 `agent:quota:*` / `agent:budget:*`，它们会在 48h 后自动过期。不要为了回滚清空整个 Redis。

## 8. 已知注意点

1. Redis 重启如果没有持久化，日配额和 token 计数会重置；如果成本保护必须跨重启生效，确认 Redis 的 RDB/AOF 配置。
2. 全局预算使用预扣 + 结算；单次实际 usage 极端高于预扣值时会补扣，可能有一次小尾差；并发不会穿透。
3. 新版本需要 Redis 在线；旧版本只把 Redis 当限流（fail-open）。如果发布后发现 Redis 不可用，`/weather` 可能仍可用，但 AI 接口会 503，这是新版本的预期行为。
4. Lua 已在单测中通过 mock 验证调用路径；首次上线建议用测试账号实际打一次请求看 Redis key 和 TTL。
5. VLM 默认关闭，`VLM_API_URL` / `VLM_API_KEY` / `VLM_MODEL` 任一为空时，图片/扫描版 PDF 会返回 4104，不会静默回退。
6. PDF 已恢复星期列，但仍会返回 `needsReview`；跨页课程和“其他课程/实践课程”等无法可靠归星期的内容会进入 warnings，必须以 App 预览为准。
7. 前端上传文件名已改为安全的 ASCII 名称（如 `timetable.pdf`），服务端仍按内容识别格式；不要依赖扩展名或 MIME。
8. 课表导入共享全局 Token 预算，但没有单独的导入次数限额；如需给导入单独限流，应在后续版本增加，不要直接改动 Agent 的 20 次/天。

