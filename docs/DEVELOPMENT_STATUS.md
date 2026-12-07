# 开发状态

## 1.0.1 · 2026-12-04

Forge 编译与运行的最低版本降为 47.4.0。新配置默认开放注册。安全中心改用可重绑的 K 键，PLAY 安全中心通道升至版本 2。双端请一起更新。[测试记录](TESTING.md)

## Phase 6 · 2026-12-04

发行版为 SecureLogin 1.0.0，目标 Minecraft 1.20.1、Forge 47.4.29、Java 17。LOGIN 维持协议 5，SQLite 升至 schema 4。玩家增加 status、devices 和 help 命令。控制台可查看账号、会话、审计，锁定和解锁账号，封禁设备，签发一次性人工恢复凭证并重载配置。恢复需要原密码、新设备签名和短期凭证，仍执行默认同名会话保护。

新增 AdminStore、ManagementPolicy、管理员和安装文档。修改 LoginService、InviteCommand、AdmissionGate、SecurityCenter、账号服务与存储、审计、配置校验、授权表单提示、构建和双客户端测试驱动。发布包以普通 Gradle 构建交付，SQLite 和密码库沿用已有嵌套依赖。历史与审计加入保留期清理，数据库变更、锁定代次和设备数量限额在写事务中检查。数据库维护锁回归验证了失败操作回滚和既有在线资格的保留。[发行测试](PHASE6_TESTING.md)

本阶段沿用工程的 properties 配置；管理命令限定为 4 级本地控制台。今后的验证重点是持有有效正版会话的完整入服、Linux/macOS 客户端和服主整合包兼容性。[安装入口](../README.md) · [管理员操作](ADMINISTRATION.md)

## Phase 5 · 2026-12-04（历史）

SecureLogin 0.5.0-phase5 提供游戏内 `/auth` 安全中心、密码修改、设备改名与撤销、恢复码更换和登录记录。TOTP 绑定经当前密码与动态验证码两次确认。陌生设备必须先提交正确密码和设备签名，再核验动态验证码、恢复码或在线批准。默认 DENY_NEW 继续保护原在线会话。[玩家操作](SECURITY_CENTER.md)

主要新增 Totp、CenterStore、SecurityCenter、Center、CenterProtocol、SecurityScreen、本地二维码库及其许可。账号服务、数据库、LOGIN 协议、设备授权界面、双语文本、集成测试驱动和 Gradle 版本已更新。SQLite schema 3 和 TOTP 主密钥须配套备份；双端使用 LOGIN 协议 5。[数据库与备份](DATABASE.md) · [网络协议](NETWORK_PROTOCOL.md)

下一阶段按规划完善管理员恢复、审计与配置、并发和资源限制、兼容性与发行说明。有效正版会话、移动端身份验证器和跨平台运行仍待实测。[第五阶段测试报告](PHASE5_TESTING.md)

## Phase 4 · 2026-12-04（历史）

协议 4 在 LOGIN 增加在线审批申请与等待状态，在 TLS 保护的 PLAY 通道上收发请求、决定和撤销通知。新增 OnlineRequests、ApprovalConfig、ApprovalProtocol、ApprovalScreen 和 WaitingScreen；修改账号事务、登录服务、接纳门、恢复表单、双语资源、测试驱动及构建版本。数据库继续使用 schema 2。

默认 DENY_NEW 保留在线玩家。可选策略要求原在线玩家对会话替换作出第二次决定，或由服主明确允许已认证连接替换。授权者在 PLAY 中保留服务端会话资格；信任或封禁写入时重新校验账号、公钥和设备状态，放置新玩家前核对新连接许可。取消、到期、账号/IP 冷却和同一请求的重复决定均有限制。[玩家与服主说明](ONLINE_APPROVAL.md)

Windows 官方安装器专用服与双客户端已验证在线设备审批及独立替换流程，57 项单元测试通过。有效正版会话、跨平台、代理及生产负载未验证。下一阶段接入 TOTP 和玩家安全中心。[构建与实测](PHASE4_TESTING.md)

## Phase 3 · 2026-12-04（历史）

在协议 3 的 LOGIN 中，客户端以每服务器/账号独立的 Ed25519 私钥签署挑战。服务端核对签名、密码、设备记录与期限，再发放单连接许可。首设备、账号、恢复码摘要与注册邀请核销同时提交。旧库升级保留账号 ID，待绑定账号另需服主签发的绑定凭证。陌生设备可消耗一次性恢复码，设备授权与同名会话接纳仍分别决定。

**主要变更。** 客户端新增 `DeviceKeyStore`、设备与恢复界面。网络层新增 `DeviceChallenge` 和 `LoginMessages`；服务端调整 `LoginService`、`AdmissionGate`、账号服务、SQLite 迁移和控制台命令。同步更新版本、双语资源、玩家/服主/协议文档和集成驱动，移除了 Phase 2 的模拟设备许可入口。[架构](ARCHITECTURE.md) · [操作指南](TRUSTED_DEVICES.md)

**实测。** 干净构建与 53 项 JUnit 覆盖账号事务、挑战签名、客户端密钥、协议、TLS 和接纳门。官方安装器专用服仅装交付 JAR：注册、保存恢复码、可信设备重连、陌生设备恢复、撤销与恢复码单次使用均走实际双客户端。A 在线时 B 完成恢复授权仍被最终接纳门拒绝；A 退出后，B 才以已登记设备进入世界。[逐项结果](PHASE3_TESTING.md)

**当前边界与下一阶段。** schema 1 测试库的迁移认领也已走通真实客户端，保留原账号 UUID。设备密钥使用带权限限制的本地文件，复制文件会复制该设备身份。Windows 已实测，其他操作系统、有效正版会话和代理环境仍待验证。Phase 4 接入在线可信设备的授权请求，处理限流、超时、取消、拒绝与封禁；替换现有会话须单独授权。Phase 5 接入 TOTP 和玩家安全中心，全部凭证遗失后的人工账号恢复在 Phase 6 实现。

## Phase 2 · 2026-12-04（历史）

当前常规包在 LOGIN 中提供 TLS 1.3、服务器指纹核对、注册和密码验证。注册成功时账号落库为待绑定。密码正确后，常规包会结束新连接并提示尚待设备验证。需要检验玩家成功进入 PLAY 的路径时，独立测试模组只模拟设备许可，仍经过真实账号服务及最终接纳检查。

| 已实现 | 检查入口 |
|---|---|
| 原版握手前启用 TLS 1.3，客户端按服务器地址固定公钥，服务端拒绝远程明文 LOGIN | [安全模型](SECURITY_MODEL.md)、[首次连接与指纹核对](PLAYER_PHASE2.md) |
| 注册/登录界面、连接检查、协议 2 有界凭证字段、异步结果复核与单次准入 | [登录调用链](LOGIN_PIPELINE.md)、[网络协议](NETWORK_PROTOCOL.md) |
| SQLite 账号、独立在线/离线域、迁移保护、Argon2id、有界队列与限流、控制台一次性邀请 | [数据库及恢复](DATABASE.md)、[配置及签发邀请](CONFIGURATION.md) |
| 独立测试源集、打包的嵌套依赖和正式专用服回环测试 | [Phase 2 测试记录](PHASE2_TESTING.md) |

普通发行干净构建执行了 16 个 Gradle 任务，含独立测试模组的构建执行了 22 个。30 项 JUnit 测试全部通过，其中 9 项直接验证账号层。官方安装器专用服加载了两枚嵌套依赖。双客户端复测中，A 保持实体 232；同名 B 在取消、错误密码、正确密码但未获设备许可、获模拟设备许可后遇到会话冲突四条路径上均未顶掉 A。移除测试模组并重启后，同一交付 JAR 仍能验证原密码，设备门保持关闭。测试所用 JAR 与交付包 SHA-256 一致。[构建与逐项实测](PHASE2_TESTING.md)

**变更范围。** Java 源码新增 `transport/`、`server/account/`、指纹提示、密码表单、凭证编码、服务端邀请命令和 TLS Mixins；调整 LOGIN 协议、登录监听与认证服务。构建新增 `gradle/account-deps.gradle`、第二阶段集成运行配置及独立测试源；更新模组版本、语言资源、架构、协议、配置、玩家与数据库文档。

**实现取舍。** 安全传输选用 JDK JSSE 的 TLS 1.3，覆盖握手到 PLAY。INVITE_ONLY 和 ADMIN_ONLY 目前共用本地控制台签发指定玩家一次性凭证的渠道。账号注册只持久化待绑定状态；正式服的首设备信任、恢复凭据及玩家正常入服留到下一阶段。已有参数的默认值、固定上限与未验证的平台分别见[配置说明](CONFIGURATION.md)及[实测范围](PHASE2_TESTING.md)。

**验收与下一阶段。** Phase 2 的验收条件包括凭证仅走已核对服务器身份的加密连接、注册与邀请核销一致、相同名称的失败或取消只影响新连接，以及发布包在缺少设备证明时保持关闭。Phase 3 需为本阶段生成的待绑定账号建立显式首设备授权流程，并把公钥绑定、设备挑战验证与恢复凭据接入准入链。空设备列表、已核销的邀请码或一次成功的密码验证均不足以批准新设备。

## Phase 1 · 2026-12-04（历史记录）

**LOGIN 安全门与默认 DENY_NEW 已完成本阶段验证。** 常规构建 `securelogin-0.1.0-phase1.jar` 拒绝所有新登录，正常玩家可用的账号验证器留到 Phase 2。开发测试和正式打包的服务端均已实测，在测试验证器同意新连接时，同名在线玩家仍受最终会话检查保护。

| 新增或修改 | 内容 |
|---|---|
| `src/main/java/com/securelogin/server/` | AdmissionGate、LoginService、IdentityVerifier。每连接独立状态和挑战、限额、一次性许可、预留/在线所有权及清理 |
| `network/LoginProtocol`、`client/LoginScreen`、`mixin/`、`SecureLogin.java` | LOGIN 问答、原生界面、握手协商 future、双端分离、接纳入口与玩家放置入口检查 |
| `src/main/resources/` | 必需的 Mixin 配置、Phase 1 元数据、英语与简体中文界面文本 |
| `build.gradle`、`gradle.properties`、`gradle/phase1-integration.gradle` | Mixin 注解处理与重混淆、JUnit、发布包隔离检查和独立的测试运行配置 |
| `src/test/`、`src/fixture/` | 状态机回归、回环测试验证器及真实客户端 GUI 驱动。测试验证器不在交付 JAR 中 |
| [实机报告](TESTING.md)、[调用链](LOGIN_PIPELINE.md)、[架构](ARCHITECTURE.md)、[安全模型](SECURITY_MODEL.md) | 版本、构建结果、实验步骤与剩余边界 |

最终离线干净构建成功，15 项 Gradle 任务执行，11 项 JUnit 全部通过。三客户端实测覆盖同名等待 180 秒、拒绝、取消、大小写变体和既有玩家继续游戏。官方专用服验证两个同名请求近同时提交只接纳一个；旧玩家主动离开之后，仍在等待的新连接可在独立验证后加入。无测试模组时确认新连接被拒。

**实现差异。** 长时间等待使用服务端发起的单飞查询轮询，保留两端原有读超时；未全局延长网络超时。服务端验证器与 GUI 完全分离。Phase 1 以实际 Connection 对象作为会话所有者；持久 Account ID、设备身份和替换批准将在相应阶段接入。

**已知限制与下一阶段。** 成功的正版会话、安装版客户端、非 Windows 客户端、代理和混合服务端未经验证。当前实现针对远程专用服，客户端要求原版 ConnectScreen；集成服主和替换整个连接界面的模组不在已支持范围。Phase 2 先验证 TLS 的服务器身份固定、记录传输及离线会话连续性，再接入 SQLite、Argon2id、有界执行器、注册凭证与真实登录界面。传输与身份核验验收前保持真实密码输入关闭。

## Phase 0 · 2026-12-04（历史记录）

**技术调查和基础构建已完成。** 已找到早于登录成功包、玩家放置和重复登录处理的接纳入口，并核对 Forge 原生等待及 LOGIN 查询的源码。当前交付物是开发基线，安装后尚无身份验证或防顶号功能。

### 工程与变更

工作目录最初为空。本阶段全部为新增文件。

| 文件 | 用途 |
|---|---|
| `settings.gradle`、`build.gradle`、`gradle.properties` | 固定 Forge 47.4.29、Minecraft 1.20.1、ForgeGradle 6.0.54 和 Java 17，提供独立的 client/server 开发运行目录 |
| `gradlew`、`gradlew.bat`、`gradle/wrapper/`、`gradle/FORGE-LICENSE.txt`、`.gitattributes`、`.gitignore` | 官方 MDK 启动器、Gradle 8.8 发行包 SHA-256 和上游许可。下载的 47.4.29 MDK ZIP SHA-1 与官方版本表一致，为 `0a91a83a68da191fdee768c517437139897e4d6a` |
| `src/main/java/com/securelogin/SecureLogin.java`、`src/main/resources/META-INF/mods.toml`、`src/main/resources/pack.mcmeta` | 唯一入口与开发版描述；元数据限定所调查的 Forge 补丁版本及 Minecraft 版本 |
| [架构](ARCHITECTURE.md)、[登录调用链](LOGIN_PIPELINE.md)、[安全模型](SECURITY_MODEL.md)、本文件 | 依赖与许可、源码定位、候选注入点、风险、实测记录与下阶段实施顺序 |

### 实际构建和检查

| 检查 | 结果 |
|---|---|
| 主机 | Windows 11 amd64，`java`、`javac` 均为 17.0.8，Wrapper 报告 Gradle 8.8 和 Oracle JVM |
| 首次离线尝试 | 项目未显式配置 Maven Central 时，Gradle 未能在离线解析中取得 ASM 9.9.1。加入 Maven Central 后联网执行 `.\gradlew.bat clean build --console=plain`，55 秒，8 项任务执行，成功 |
| 最终干净构建 | 调整归档顺序、时间戳及 IDE 配置后执行 `.\gradlew.bat --offline --console=plain clean build`，9 秒，8 项任务执行。`compileJava`、`processResources`、`jar` 和 `reobfJar` 均成功 |
| 产物 | `build/libs/securelogin-0.0.1-phase0.jar`，1,644 字节，SHA-256 为 `2c6981caf5a360477987ee0caee41980e338d3f3aebfb188227509d9bf08cbb5` |
| 归档和字节码 | 以 `jar tf` 核对入口、mods.toml 和 pack.mcmeta。读取归档内元数据确认版本已展开。用 `javap -v` 确认入口 class major 61 和 `@Mod("securelogin")`；归档内只有一个业务 class，无测试认证器或客户端类引用 |
| 安全提供者探针 | 本机可创建 TLS SSLEngine，SunEC 提供 Ed25519。未执行 Forge 内 TLS 握手或凭证传输 |
| JUnit 与游戏测试 | `:test NO-SOURCE`，执行 0 项。未启动专用服和两个客户端，尚无实机防顶号、GUI、运行时加载、正版/离线或跨平台兼容性结论 |

复现时在仓库根目录使用 Java 17 运行 Windows 的 `.\gradlew.bat clean build` 或 Linux/macOS 的 `sh gradlew clean build`。首次运行需要访问依赖仓库，缓存就绪后可使用 `--offline`。Phase 0 没有测试凭证、配置开关或部署前账号迁移动作。

### 已知风险与规划差异

- Forge 的 future 在异常完成时也会从等待列表移除；账号权限必须由最终服务端门控制。离线档案的 UUID 到接纳阶段才补全；名称规范化不得改变既有存档 UUID。
- GUI 可能替换负责驱动待登录连接的原界面。600 tick 的原版计时与两端的读空闲限制分别生效。180 秒人工交互、足量空闲保护和其他模组握手共存仍需实测。
- 精确固定 47.4.29 以便复核。相邻 Forge 补丁、代理、混合服和其他改写登录链的模组均未验证。构建链与该版本 MDK 的默认版本不同，选型见架构文档。
- 保留传输选型决策到原型验证后。Noise-Java 的审查和打包、JSSE 在 Forge 中的动态往返与外层会话连续性均为开放问题。Phase 0 无 Mixin 和网络认证代码。

## Phase 0 留存的 Phase 1 实施计划与验收条件（历史记录）

1. **先做服务端门和状态测试。** 建立连接级上下文，以单调时钟记录硬截止；用有界表限制全局、IP、规范名的等待量。给 `handleAcceptedLogin()V` 安装可取消的 HEAD 注入并严格要求命中。缺上下文、无许可、异步完成迟到或重复消费，一律拒绝当前连接。
2. **连接 Forge 与客户端。** 在协商事件登记 future。先用一条严格版本的 LOGIN 查询和一次延后响应，在原版 30 秒预算内验证最小双端交互。客户端先同步标记 handled，再切主线程显示 Screen。服务端的状态机独立决定结果。成功测试仅由独立集成测试源集的服务端验证器驱动，检查正式 JAR 排除该实现及一切调试开启方式。
3. **实现 DENY_NEW 的原子预留。** 测试两个已验证连接交错到达同一接纳入口、大小写变体、原版白名单拒绝、放置失败、旧会话关闭晚到。记录预留所有者 ID，在放置成功、断开和停服时验证表项数回到预期。后续替换策略复核目标会话 ID。
4. **扩展人工等待。** 仅对本次认证实现有上限的等待预算，单独处理两端读取超时。覆盖原版 600 tick 前后、静默输入超过 30 秒、超过硬截止、低 TPS、其他 Forge 工作仍在等待、客户取消及重新连接。任何心跳或 GUI 操作不得延长硬截止。
5. **在原生 Forge 专用服验收。** 使用两份独立客户端目录，让 A 完成测试认证并持续游戏。分别让 B 同名连接后等待、取消、被服务端拒绝或缺失模组；A 的连接与 Session ID、存档和游戏操作应持续正常。并发场景再加入 C，验证最多一个正式会话。记录每条连接的协商、许可消费、接纳和放置顺序，只记录脱敏标识。分别验证正版与离线流程，并加入第二个使用 LOGIN 查询的模组检查共存。

通过条件包括合法新账号可入服、拒绝者未收到登录成功包、未授权同名连接始终未影响 A，以及全部资源最终回收。密码错误与陌生设备的真实用例分别待 Phase 2、3 实现后补测。各阶段保留真实运行结果；本次止于 Phase 0。
