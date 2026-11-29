# weather-server 天气与课表服务

[bubu 课表 App](https://github.com/cryogenicbird/tt-timetable) 的自建后端：天气代理 + 用户账号 + Excel 课表转换，已部署腾讯云轻量（公网可访问）。

## 架构

```
客户端 ──→ nginx :8080 ──轮询──→ 后端实例 #1 :8082
                        └──────→ 后端实例 #2 :8081
                                    ↓
                            MySQL（用户数据，唯一真相）
                            Redis（限流计数，跨实例共享）
                                    ↓
                          和风天气 API / DeepSeek（LLM）
```

- **应用无状态**：身份在 JWT 里、限流在 Redis 里，应用实例可水平扩展
- **反向代理**：nginx 轮询分流；`X-Forwarded-For` + `server.forward-headers-strategy=native` 还原真实客户端 IP，保证限流按 IP 生效

## 接口

| 接口 | 说明 | 鉴权 |
|---|---|---|
| `POST /register` | 注册（BCrypt 哈希入库，用户名唯一） | 无 |
| `POST /login` | 登录，返回一年期 JWT（Ed25519 签名） | 无 |
| `GET /weather/hourly/{lat}/{lon}` | 240 小时逐小时预报（响应裁剪，仅下发 App 所需字段） | Bearer token |
| `POST /timetable/convert` | 上传 xlsx 课表：POI 抽取单元格 → LLM 转成 App 可解析的文本格式 | Bearer token |

接口文档（Swagger UI）：`http://124.223.162.5:8080/swagger-ui/index.html`

## 技术栈

- Java 21 / Spring Boot 4.1.1 / MyBatis / MySQL
- 认证：Ed25519 JWT 签发与验签（私钥不进入代码仓库与 jar，CI 现场生成一次性测试密钥）
- 拦截器：限流（Redis 固定窗口 60 次/分，`INCR` + TTL，fail-open）→ 鉴权（未登录 401），限流在最外层
- 全局异常：统一错误契约（4001 参数错 / 4002 JSON 坏 / 4003 未登录 / 4004 限流 / 5000 内部错 / 5001 上游失败）
- Excel：Apache POI（单元格抽取 + 去重）
- LLM：DeepSeek（课表格式转换）
- 接口文档：springdoc-openapi 3.1.0

## 测试与 CI

- 8 个接口用例（MockMvc + Mockito）：注册/登录/鉴权/限流全链路；BCrypt 与 JWT 真实运行，Redis/MySQL/上游 API 全部 mock，不依赖外部服务
- GitHub Actions：每次 push 自动执行 `mvnw test`

## 本地运行

```bash
# 依赖（开发时用 SSH 隧道连服务器的 MySQL 与 Redis）
ssh -L 3306:localhost:3306 -L 6379:localhost:6379 ubuntu@<服务器IP>

# 凭证环境变量：新建 dev-env.ps1（已被 gitignore）后
. .\dev-env.ps1
./mvnw spring-boot:run        # 后端（8080）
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

单机双实例 + nginx，详见 [`deploy/`](deploy/)（nginx 配置、两个 systemd 单元模板、验收与回退步骤）。

发版三步：

```bash
./mvnw package
scp target/weather-server-0.0.1-SNAPSHOT.jar ubuntu@<服务器IP>:/home/ubuntu/
sudo systemctl restart weather-server weather-server-2
```
