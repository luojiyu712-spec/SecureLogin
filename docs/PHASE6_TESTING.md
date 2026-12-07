# SecureLogin 1.0.0 发行测试

2026-12-04，Windows x64、Java 17、Minecraft 1.20.1、Forge 47.4.29。使用官方安装器创建的 Forge 专用服、两个名为 GatePlayer 的真实 ForgeGradle 客户端、独立世界和回环地址。专用服只安装发行 JAR；测试驱动只存在于开发客户端的独立源集中。本轮覆盖管理员恢复和管理操作；此前各阶段的在线审批、二维码、恢复码和 TLS 实测记录仍可在[测试索引](TESTING.md)查阅。

## 双客户端与权限

| 场景 | 结果 |
|---|---|
| 普通玩家与 OP | 普通玩家用 /auth devices 打开本人设备列表。控制台给测试玩家 OP 后再次检查 Brigadier 命令树，两次均可见玩家命令，均没有 admin 子树 |
| 人工恢复与在途重载 | A 在线，B 已通过密码与自己的设备签名。控制台 sessions 显示待认证 1、在线 1。此时把设备上限从 5 降到 1，并把新登录的会话策略切至 REQUIRE_ONLINE_APPROVAL。重载后原请求按原规则完成设备授权，新增 TRUSTED / ADMIN_RECOVERY 记录；原 DENY_NEW 仍拒绝同名入服。A 实体 303 保持在线 |
| 锁定与解锁 | 账号锁定期间新连接被拒，A 仍在世界中。解锁并由 A 自行退出后，B 用已登记设备和密码入服，实体为 604 |
| 设备管理和审计 | 对同一个账号先撤销再封禁 A 的密钥。info、devices 列表所用的设备记录及 audit 对照 SQLite；首次签发、成功兑换、锁定、解锁、撤销与封禁均有持久记录。控制台只出现私密文件路径 |
| 最终发行包复测 | B 用已登记的恢复设备入服，实体 222。A 的旧密钥被封禁，使用正确密码仍在 LOGIN 被拒。给 A 的新测试密钥签发一次恢复凭证，原子登记设备后 DENY_NEW 拒绝这条同名连接。A 再换一把测试密钥提交同一凭证，认证失败；两次尝试后 B 的 tick 分别为 627 和 756 |
| 锁定代次 | A 保持密码界面打开，控制台先锁定再解锁账号。A 随后用正确密码提交原挑战仍被拒。B 的实体仍为 222，tick 从本轮入服后的 61 增至 1312 |

前两轮使用隔离的测试账号、合成密码和专用邀请。首次端到端结果来自加固锁定代次前的构建；最后两行及封禁密钥拒绝在最终 JAR 上重跑。客户端每半秒采样界面，一次快速锁定拒绝返回了采样前相同的断开界面，该次拒绝以服务端 LOGIN 日志及原玩家状态核实。

## 数据库迁移和正版模式

- 对上一阶段实际停用的 schema 3 库用 SQLite backup API 建立独立副本，用 1.0.0 专用服进行迁移，原库保持版本 3。新库为版本 4。逐列比较旧表中的 1 个账号、2 台设备、10 枚恢复码摘要、13 条审计和 8 条登录结果，全部一致。该副本有零条 TOTP 绑定，密文及匹配主密钥的回归另由 JUnit 验证。`quick_check` 返回 ok，`foreign_key_check` 无违规。
- 此副本的服务端以 `online-mode=true` 启动。无有效正版会话的开发客户端从连接界面直接返回断开界面，识别到原版 `disconnect.loginFailedInfo.invalidSession`。没有出现 SecureLogin 密码界面，没有玩家加入，也没有新增账号或登录记录。有效正版账号的完整正向登录未实测。
- 最终离线专用服以 JVM 类加载日志记录了 161 个不同的 SecureLogin 类名（含运行时派生类）。其中未出现 `com.securelogin.client.*`、客户端 TLS 实现或客户端专属 Mixin。服务端实际完成了登录、恢复、审计、锁定和解锁。

## 自动化与归档

- 集成构建使用 `.\gradlew.bat -Pphase6Integration=holder clean build fixtureClasses --offline --console=plain`。最终实测包的集成构建耗时 33 秒，18 项任务执行成功。普通发行构建使用 `.\gradlew.bat clean build --offline --console=plain`，31 秒成功，16 项任务全部执行。最终普通构建 JAR 与两套专用服所用 JAR 的 SHA-256 完全一致。
- 66 项 JUnit 覆盖原有 TLS、账号、设备、TOTP、恢复码、会话审批和最终准入，以及人工恢复过期、重新签发、跨账号拒绝、并发单次消费、锁定前的许可和未提交挑战、封禁、配置快照、拒绝非法配置、设备名额与历史清理。在 SQLite 有其他写事务时，新授权失败；原在线票据保持资格，恢复码保持未消费，释放维护锁后可以重试。
- 发行归档为 `build/libs/securelogin-1.0.0.jar`，18,492,675 字节，SHA-256 为 `33b910352ad856b7346f137ef245185457b1375c1f1302bcb86135477b469305`。归档 CRC 检查通过，未发现测试驱动、测试类、数据库、设备密钥、PKCS12、PEM 或主密钥文件。归档包含原始 JDBC 和 Bouncy Castle 嵌套 JAR 及二维码库许可。
- 回环转发器记录 11 条 TLS 游戏连接、3,429,765 字节、0 转发错误。检查的合成密码、邀请、首次生成的十枚恢复码与人工恢复凭证标记均未在所扫描的流量和 19 份日志中命中。动态取得的标记从测试驱动接收时开始参与流量扫描。本轮未重复扫描 TOTP 二维码；见[上一阶段实机扫码记录](PHASE5_TESTING.md)。
- 实验日志位于 `run/phase6-packaged/evidence/`、`run/phase6-migration/logs/` 和 `run/phase6-wire/`。测试使用合成账号，私密文件目录不属于发行物。

## 复现与未覆盖的环境

在已接受 EULA 的独立回环测试服将 server-port 设为 39192，使用 `run/phase6-packaged` 作为工作目录，给 GatePlayer 签发注册邀请。设置环境变量 `SECURELOGIN_FIXTURE_PHASE=phase6` 后运行 `python src/fixture/tools/wire_check.py`。在 `run/phase6-wire` 创建 launch-holder 与 launch-candidate 文件启动客户端。按[上一阶段流程](PHASE5_TESTING.md)注册 A，B 使用独立设备输入密码，到设备授权页后由服主执行 `auth admin recovery GatePlayer`，B 的 fixture-action 使用 admin-recovery。该操作在测试回环通道读取合成恢复凭证，再通过正式 GUI 提交。测试完退出两端并停服，写入 `run/phase6-wire/stop` 得到不含原始流量的汇总。

已验证平台为 Windows 原生 Forge。Linux/macOS 客户端、独立生产启动器中的成品客户端、有效正版会话、代理和混合服务端、特定第三方整合包及生产并发负载尚待验证。测试结果仅覆盖上述构建与流程。
