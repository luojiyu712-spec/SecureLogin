# Phase 2 测试报告

下文记录 0.2.0 的工程和结果。现行版本已替换当时的设备模拟器与测试参数。[Phase 3 测试报告](PHASE3_TESTING.md)

2026-12-04，Windows 11 x64、Java 17、Minecraft 1.20.1、Forge 47.4.29。集成测试使用官方安装器的专用服和两个独立游戏目录中的 ForgeGradle 客户端。两个客户端都使用离线名称 GatePlayer，游戏连接仅经本机回环。测试服使用独立世界，并沿用用户授权的本机开发服 EULA 接受记录。

## 如何区分密码验证与玩家入服

正式 JAR 能在 LOGIN 阶段校验密码。进入 PLAY 还需要可信设备证明，第二阶段的正式包在此处提示等待设备绑定并断开。需要一名在线玩家的测试在同一台隔离专用服上额外装入 `loopback-test-fixture.jar`。它仅替换服务端设备决定，注册、邀请码、密码、原版接纳和会话冲突仍然执行。本地测试驱动通过客户端原生表单和按钮操作。

## 构建与单元测试

在空的构建输出目录中执行 `.\gradlew.bat -Pphase2Integration=server clean build reobfFixtureJar --offline --console=plain`，22 个任务全部执行，20 秒完成。JUnit 共 30 项，失败、错误、跳过均为 0。交付 JAR 大小为 18,339,730 字节，SHA-256 为 `503c9dae449d1ccd21ae33b77ef313b424a4f3e94bc00438dc96827094111b8c`。已核对 Mixin refmap 中的 TCP 连接映射、两枚内嵌依赖及其许可，交付 JAR 内测试模组及测试类数为 0。

另外从干净目录执行普通发行命令 `.\gradlew.bat clean build --offline --console=plain`，16 个任务全部执行，20 秒完成。`build/libs` 仅包含发行 JAR，SHA-256 与实际装入官方专用服测试的文件一致。

| 测试类 | 用例 | 主要覆盖 |
|---|---:|---|
| AdmissionGateTest | 11 | 单次挑战与许可、异步过期、并发接纳、规范名及 UUID、上限和连接清理 |
| AccountServiceTest | 9 | 邀请注册及核销、重启、旧哈希升级、密码限流、Unicode、迁移与竞争注册 |
| TlsChannelTest | 5 | 使用真实 JSSE 与 Netty 内存通道验证持久指纹、并发指纹决定、重复记录及改写记录拒绝、明文 STATUS 分流 |
| CredentialFieldsTest | 2 | 凭证字段编码、长度与严格解码 |
| CredentialInputTest | 3 | 原生表单校验规则、确认密码和邀请码 |

TLS 记录重放的拒绝是在独立的内存通道测试中观察到的。真实游戏测试只观察本机保护连接和正常客户端的交互，不收集流量内容。

## 实机记录

第一轮在新数据库中通过本地控制台签发邀请码。A 先输入不一致的确认密码，再正确提交，在设备验证处收到待绑定提示。数据库中只有一个待绑定账号，使用 Argon2id 哈希，邀请码记录已核销。启用独立测试设备验证器后，A 经密码校验进入世界。B 使用同名账号分别提交错误及正确密码，两次均断开；A 的实体 ID 保持 331，采样 tick 从 170 增至 287。

保留 SQLite 数据库和服务器身份移除测试模组、重启专用服后，A 使用原指纹直接进入密码界面。原密码通过，正式包在设备阶段结束连接。随后轮换临时测试服身份：B 第一次面对变更提示时取消，直接返回断线屏；再次连接并明确选择替换指纹后，才打开密码表单。新公钥和客户端保存的指纹一致。对正式包的正常明文 STATUS 查询取得协议号 763 的有效响应，明文 LOGIN 建连后读到 EOF；两次标准握手长度均为 22 字节。

第一轮代理观测了 9 条连接、1,770,906 字节，其中 7 条的首个客户端数据块以 TLS 握手标记开头。其余连接未计入 TLS 握手。未发现合成密码或邀请码的完整明文标记，所检查的 6 个当时未压缩的客户端和服务端日志也未命中。结果保存在 `run/phase2-packaged/evidence/first-wire-result.json`。

重复连接测试曾发现客户端偶发地在 `Connection.channelActive` 赋值前进入监听器安装。该连接在提交凭证前失败。最终构建从原版 TCP 连接 future 取得同一个 channel，在 Netty 事件循环确认连接归属和激活完成后才进行 TLS 握手。等待发生在连接线程。

## 最终构建的双客户端复测

同一交付 JAR 在新的测试账号库中再次完成邀请注册。错误的确认密码停留在注册表单，正确提交后服务端记录设备待绑定；库中账号数为 1，剩余有效邀请记录数为 0。向隔离专用服加载设备测试模组并模拟许可后，A 于 16:44:47 进入世界。

| B 的操作（A 已在线） | 实际结果 |
|---|---|
| 填写表单，不提交，再取消 | A 保持在线；B 返回断线屏，客户端驱动核对表单字段已清空 |
| 提交错误密码 | 16:45:02 服务端报账号验证失败，仅断开 B |
| 提交正确密码，模拟设备拒绝 | 16:45:06 服务端报密码正确、设备待验证，仅断开 B |
| 提交正确密码，模拟设备通过 | 16:45:10 最终接纳检查以已有在线账号为由拒绝 B |

A 在三次采样中的实体 ID 均为 **232**，玩家 tick 依次为 **55、174、457**。服务端只记录 A 一次加入。专用服记录保存在 `run/phase2-packaged/evidence/final-fixture.log`，客户端的对应记录在 `run/phase2-holder/logs/` 和 `run/phase2-candidate/logs/`。

**只安装正式包。** 停服移出测试模组，保留本轮 SQLite 库并恢复临时服最初的身份，再次触发指纹变更。B 先取消，确认从指纹界面直接断开。第二次接受新指纹后出现密码框，原密码通过，服务端以设备待绑定结束请求。第三次重连直接使用已固定的公钥，原密码再次通过且没有玩家进入世界。停服后只读核对得到 1 个待绑定账号、Argon2id 哈希、0 个剩余邀请和 SQLite `quick_check=ok`。证据日志为 `run/phase2-packaged/evidence/final-production.log`。

**正版模式。** 只装正式包的同一专用服以 `online-mode=true` 启动；无有效正版会话的开发客户端由 ConnectScreen 直接返回断线屏，服务端记录 LOGIN 断开，未出现 SecureLogin 密码表单或玩家加入。此次只验证了负向路径。测试后已恢复临时服原有配置并停止两个客户端、专用服与代理。

**凭证观测。** 最终构建这一轮代理转发 10 条连接，10 条均观察到 TLS 握手首字节，共 2,124,991 字节，0 次转发错误。双向流量和所扫描的 33 个普通、压缩或证据日志均未命中该轮合成密码与邀请码的完整明文标记，无法读取的日志数为 0。原始流量未落盘。计数在 `run/phase2-wire/result.json`；分别记录客户端连接行为与实际协议保护的证据边界如上。

## 在独立测试实例复现

1. 运行 `.\gradlew.bat clean build --offline --console=plain`。离线构建要求依赖和映射已缓存。交付包在 `build/libs`，JUnit HTML 在 `build/reports/tests/test/index.html`。另行运行 `.\gradlew.bat -Pphase2Integration=server reobfFixtureJar --offline` 可生成只用于测试的设备验证器，输出在 `build/integration`。
2. 在 `run/phase2-packaged` 准备独立的 Forge 专用服和世界。测试设置为 `server-ip=127.0.0.1`、`server-port=38792`、`online-mode=false`。用新测试账号库和 INVITE_ONLY 模式启动，签发 `auth admin invite GatePlayer`。每轮代理会重新生成临时密码；在同一轮代理中退出并重启客户端或专用服，密码保持一致。
3. 从工程根目录运行 `python src/fixture/tools/wire_check.py`。它只监听 127.0.0.1:38791，从私密目录读取本轮最新测试凭证，再为客户端进程提供合成密码及邀请码。向 `run/phase2-wire` 写入空文件 `launch-holder` 和 `launch-candidate`；各角色用独立客户端实例打开原生界面。
4. 向角色工作目录的 `fixture-action` 写入单个 ASCII 操作名，等待 `logs/latest.log` 的 `SLTEST` 回执再继续。客户端支持 `join`、`trust`（首次指纹）、`replace`（变更指纹）、`mismatch`、`submit`、`wrong`、`fill`、`cancel`、`status`、`quit`。测试服仅在加载独立设备验证器时处理 `allow` 和 `deny`。比较 A 在 B 尝试前后的实体 ID、tick 及服务端在线记录。
5. 停服并从测试服 mods 目录移出 fixture，保留数据库及身份，验证正常包的重启和设备拒绝。只在一次性测试实例中轮换身份，保留原实例的身份目录以便核对。客户端先取消变更，再核对新指纹并明确接受。结束时退出两个客户端、正常停服，向 `run/phase2-wire/stop` 写入空文件，读取 `result.json`。较新的检查脚本也扫描 `.log.gz`、轮转日志和证据日志，只保存计数和命中标志。

## 范围

本阶段未用有效正版票据完成线上正版登录，未测试独立安装的生产启动器客户端、Linux、macOS、代理或混合服。TLS 和 Argon2id 采用现有实现，测试记录不代表第三方安全审计或生产负载基准。
