# Phase 4 测试记录

2026-12-04，Windows x64、Java 17、Minecraft 1.20.1、Forge 47.4.29。使用独立回环专用服、两个名为 GatePlayer 的 ForgeGradle 客户端和真实的 Ed25519 密钥。专用服只装 SecureLogin，客户端测试驱动通过按钮操作原生界面。旧设备的准入、数据库授权和会话冲突判断均走正式代码。

## 回归检查

57 项 JUnit 全部通过，0 失败、错误或跳过。新增检查覆盖：只有原在线连接能决定指定请求；决定只消费一次；断线及过期失效；设备请求受冷却限制；替换有独立的请求与决定；接纳门只对指明的在线租约让行。原有账号事务、密码、恢复码、设备签名、TLS 和登录门用例也执行了回归。集成构建使用 `.\gradlew.bat -Pphase4Integration=holder clean build fixtureClasses --offline`，18 项任务全部执行。

最终执行普通发行命令 `.\gradlew.bat clean build --offline --console=plain`，16 项任务全部执行，22 秒成功。交付 JAR 为 18,418,336 字节，与最终实机复测时服务端使用的 JAR 具有相同的 SHA-256：`85fbab2823d5af584374c14ff493bfef88da98df3e472c1ecfb43b2aa70297dc`。Windows 测试代理的 asyncio 关闭回调曾输出一次连接重置提示；代理正常写出结果并以状态 0 退出。

## 双客户端观察

- 默认 DENY_NEW 下，B 输对密码后主动申请在线授权，A 收到审批弹窗。B 取消、等待测试超时（14 秒）、A 主动拒绝，均只结束 B 的连接。A 随后允许 B 的设备，数据库出现 ONLINE_APPROVAL 的 TRUSTED 记录，恢复码消耗数为 0。同名 B 仍因已在线会话被拒。A 的实体 ID 保持 263，tick 从 149 增至 1078。
- 改用 REQUIRE_ONLINE_APPROVAL、只在独立测试客户端移开 B 的密钥后，A 信任 B 的新公钥，随后拒绝第二个替换请求，B 断开，A 的实体保持 266。已受信任的 B 重连后，A 明确点击「允许替换并退出」，才由原版断开 A 并接纳 B（实体 280）。
- 对应服务端日志保存在 `run/phase4-packaged/evidence/deny-new.log` 与 `independent-replacement.log`。上述两轮在增加弹窗的设备名称字段前完成。测试用的冷却设为 2 秒、超时 14 或 24 秒，以便反复操作；发行默认值分别为 60 和 90 秒。

## 交付 JAR 的复测

| 策略或操作 | 实机结果 |
|---|---|
| 拒绝并封禁 | A 封禁 B 的新公钥后，数据库记录 BLOCKED / ONLINE_BLOCKED。B 再用同一密钥和正确密码重连，在登录阶段被拒，A 保持在线 |
| 分别批准设备与会话 | B 换用新密钥发起请求，A 允许设备、拒绝替换后仍为在线实体 264。B 从另一条新连接重试，A 明确批准替换后才退出，B 进入世界成为实体 379 |
| 默认保留原玩家 | 切回 DENY_NEW 后，已经受信任的 B 仍无法接替 A，服务端只断开 B。A 保持在线，实体 277 |
| 服主允许已认证替换 | 启用 ALLOW_AUTHENTICATED_REPLACE 后，B 先输错密码被拒，A 仍在线；使用正确密码与受信任密钥再次登录，才由原版替换 A，B 的实体为 283 |

日志分别在 evidence 下的 final-require-approval.log、final-deny-new.log、final-authenticated-replace.log。两端和服务端已退出，测试实例恢复默认策略。整轮本机代理观测到 20 条 TLS 游戏连接、8,776,726 字节，转发错误 0。流量与 36 个可读取日志均未命中检查的合成密码、注册邀请和 10 枚测试恢复码明文标记；恢复码自测试驱动接收起参与流量检查。详情在 `run/phase4-wire/result.json`。

## 复现

在 `run/phase4-packaged` 准备官方专用服和独立世界，将 `server-ip` 设为 127.0.0.1、`server-port` 设为 38992，在已接受 EULA 的本机测试环境启动。向 GatePlayer 签发一次性注册邀请。工程根目录执行 `python src/fixture/tools/wire_check.py`；写入 `run/phase4-wire/launch-holder` 和 `launch-candidate` 即可启动两端。游戏流量从 38991 转发到 38992。

向各客户端目录的 `fixture-action` 写入一个操作后等待日志回执。A 使用 join、trust、submit、savecodes 首次注册；B 使用 join、trust、submit，再在恢复页用 ask 请求审批。A 可通过 allow、deny、block、replace-session 操作相应弹窗。status 记录玩家实体和 tick。退出游戏并停服后写入 `run/phase4-wire/stop`，即可取得不保存原始流量的计数报告。

本阶段实机使用离线模式和 Windows，未验证有效正版会话、其他操作系统、代理、混合服或大规模并发负载。
