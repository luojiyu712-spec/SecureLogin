# SecureLogin 架构

1.0.0 在既有安全中心和 TOTP 之上加入控制台人工恢复、账号锁定、设备封禁与有界的管理策略。客户端本地生成绑定二维码，服务端在同一 SQLite 事务内核销验证码并登记设备。最终准入仍独立检查在线会话。[账号安全中心](SECURITY_CENTER.md) · [在线审批策略](ONLINE_APPROVAL.md)

当前工程面向 Minecraft 1.20.1、Forge 47.4.0 及以上的 47.x 版本和 Java 17。服务端在 TLS 1.3 保护的 LOGIN 阶段完成账号验证、Ed25519 设备持有证明、按需恢复授权和最终在线会话检查。[玩家与管理员操作](TRUSTED_DEVICES.md)

### 已实现的组件

| 位置 | 职责 |
|---|---|
| `server/AdmissionGate` | 线程安全的等待、验证、一次性许可、预留与在线状态。以实际 Connection 对象为所有者，单调时间判定有效期 |
| `server/LoginService`、`mixin/LoginListenerMixin` | Forge 协商 future、连接关闭监听、硬截止、接纳前在线检查、放置前复核和放置后状态提交 |
| `transport/`、TLS 相关 Mixin、`client/ClientPinPrompt` | 在游戏握手前建立 TLS 1.3，核对目标地址的服务器公钥指纹，保护远程登录直到连接关闭。列表 STATUS 可使用明文 |
| `network/LoginProtocol`、`network/LoginMessages`、`network/DeviceChallenge` | LOGIN 协议 8 的有界凭证消息、隔离轮询事务与设备签名挑战、注册/迁移/恢复阶段 |
| `server/account/`、`server/InviteCommand` | SQLite 账号与邀请、迁移保护、Argon2id 和尝试限流。本地控制台和游戏内 4 级 OP 可签发一次性邀请码 |
| `client/DeviceKeyStore`、登录与恢复界面 | 按服务器和账号保存密钥，在 Windows 上通过 [TPM 或 DPAPI](SECURITY_MODEL.md#windows-本地密钥保护) 保护私钥。签署登录挑战，显示恢复码并取得保存确认，提交一次性恢复码 |
| `src/fixture`、`src/test` | 真实客户端界面驱动及 JUnit 测试。第三阶段专用服直接加载交付包；测试驱动只操作客户端 |

构建增加 MixinGradle 0.7.38（构建插件）、Mixin 0.8.5 processor（编译期，运行时由 Forge 提供）和 JUnit 4.13.2（仅测试）。对应许可证为 MIT、MIT、EPL-1.0。[MixinGradle](https://github.com/SpongePowered/MixinGradle)、[Mixin](https://github.com/SpongePowered/Mixin)、[JUnit](https://junit.org/junit4/license.html)

## 登录期间谁负责什么

| 边界 | 当前职责与后续计划 |
|---|---|
| 客户端界面 | 在 LOGIN 打开原生 Screen，保留连接的 tick 与取消行为。登录、设备授权、会话替换分别表达用户的操作。客户端只提交输入与证明 |
| 公共协议 | 分开注册 LOGIN 查询与 PLAY 管理消息。规定版本、方向、大小、字段编码与请求生命周期。协议对象不引用客户端专属类型 |
| 服务端登录门 | 按 Connection ID 拥有状态机和绝对截止；协商期间等待。最终许可仅在服务器端产生，由登录接纳入口消费一次。[实际调用顺序](LOGIN_PIPELINE.md) |
| 账号与设备 | 密码、设备持有证明、陌生设备二次认证分别校验。离线账号按规范名查询，保存档案的原始名称与 Minecraft UUID；正版身份单独建域。名称大小写变化若会映射到其他存档，先拒绝并提示原拼写 |
| 会话与批准 | 待认证上下文、即将加入的预留、正式会话分别管理。默认允许同一可信设备重新验证后接管原会话。其他设备的授权和会话替换使用独立请求 |
| 持久化与执行器 | 单线程有界 SQLite 队列与独立有界密码及签名验证线程池。确认已保存恢复码后，在单个事务中写入账号、首设备与恢复码摘要并核销邀请。数据库故障、队列饱和或结果过期时结束对应新登录 |
| 安全中心、管理员与审计 | 敏感 PLAY 操作使用认证通道，服务端由当前会话确定账号，敏感变更重新认证。审计只记录事件、主体、时间与脱敏原因 |

## 放行的所有权

1. 服务器在协商事件中为新连接分配独立上下文。用有界表限制总量、每 IP 和每个规范名的等待数量。收到异步结果时回到服务器线程，重新核对连接、状态代次与有效期。
2. 凭证和设备验证结束后，许可绑定连接、账号、设备和本次批准的替换目标（如有）。协商任务还可能等待其他模组，最终接纳时再次核对期限。
3. 服务器线程在同一操作内检查在线表并建立预留。允许接管时，服务端再次核对目标会话和设备授权。其他设备默认受 `DENY_NEW` 限制。所有新连接都必须通过规范名和 UUID 的预留冲突检查。[重复登录策略](ONLINE_APPROVAL.md#重复登录)
4. 仅让成功消费许可的连接进入原版接纳路径。放置完成才将预留提升为正式会话。若连接中断、原版检查拒绝、放置抛错或服务器停止，按所有者 ID 清理。旧会话退出回调不得清除新会话。

第三阶段通过签名挑战验证新连接持有对应私钥。待绑定旧账号需由服主另行核实并签发绑定凭证。第四阶段在 PLAY 通道中复核原在线会话的设备资格，设备授权和会话替换使用独立请求。安全中心留到 Phase 5。

玩家首次连接及服务器公钥变更的操作见[玩家指南](PLAYER_PHASE2.md)。部署与数据维护见[配置](CONFIGURATION.md)和[数据库](DATABASE.md)。字段及传输边界见[网络协议](NETWORK_PROTOCOL.md)和[安全模型](SECURITY_MODEL.md)。

## 工程和依赖

| 组件 | 本阶段使用方式 | 许可来源 |
|---|---|---|
| Minecraft 1.20.1、official mappings | 编译目标；工程不分发游戏源码或映射 | [Mojang 映射条款](https://github.com/MinecraftForge/MCPConfig/blob/master/Mojang.md) |
| Forge 47.4.0 | 编译版本，双端运行时范围为 `[47.4.0,48)` | [官方 MDK 与版本表](https://files.minecraftforge.net/net/minecraftforge/forge/index_1.20.1.html)、[MDK 随附许可及例外](../gradle/FORGE-LICENSE.txt) |
| ForgeGradle 6.0.54 | 解析游戏依赖、应用映射、重混淆构建产物 | [ForgeGradle 6 的 LGPL 2.1 许可](https://github.com/MinecraftForge/ForgeGradle/blob/FG_6.0/LICENSE) |
| Gradle 8.8 与 Wrapper | 通过仓库内的启动器构建，发行包校验值写在 wrapper 配置中 | [Gradle 许可](https://github.com/gradle/gradle/blob/v8.8.0/LICENSE) |
| Java 17 | 本机 Oracle JDK 17.0.8，编译和运行时平台；JDK 由部署方提供 | [Oracle JDK 许可说明](https://www.oracle.com/java/technologies/javase/jdk-faqs.html) |

使用 47.4.29 官方 MDK 的 Wrapper 脚本、启动 JAR 与工程布局。构建脚本选用本机已有的 ForgeGradle 6 / Gradle 8 组合，代替该 MDK 随附的 ForgeGradle 7 / Gradle 9.8.2，并固定版本。这一选择经 Java 17 编译和重混淆验证。Phase 0 没有引入第三方认证、数据库或加密运行库。首次构建需下载开发依赖，部署时的认证设计无需外部服务。

## 管理、授权和配置边界

`InviteCommand` 为本地控制台和游戏内 4 级 OP 注册管理命令，执行时校验玩家的在线会话；`AdminStore` 在账号库的单 DB 工作者上读取或改变状态。管理员签发凭证与玩家兑换使用不同事务；后者须再通过原连接的密码、签名、设备和会话校验。锁定和解锁都会推进账号代次，排队的旧挑战和许可不能在解锁后恢复效力。设备撤销或封禁推进公钥记录的修订号。管理动作与审计在同一 SQLite 事务内提交。

新的认证会话持有在线审批策略快照；账号查询返回本轮的注册规则、设备上限与账号代次。重载验证通过后才发布新策略。保留期限清理在数据库工作线程执行。共享的消息类型与服务端处理器位于通用源集，客户端界面通过 Forge 的侧别分派进入；专用服类加载结果见[发行测试](PHASE6_TESTING.md)。
