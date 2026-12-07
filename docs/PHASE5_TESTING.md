# Phase 5 测试记录

2026-12-04 在 Windows x64、Java 17、Minecraft 1.20.1 和 Forge 47.4.29 上测试。使用官方安装器专用服、独立测试世界、两个同名 GatePlayer 的 Forge 客户端目录。服务端运行发行 JAR，客户端使用同一套源码和独立测试驱动。游戏流量经过回环地址，服务端采用离线模式与默认 DENY_NEW 策略。

## 构建和核心回归

- 集成构建执行 `.\gradlew.bat -Pphase5Integration=holder clean build fixtureClasses --offline --console=plain`。18 项任务执行成功。普通发行构建执行 `.\gradlew.bat clean build --offline --console=plain`，16 项任务全部执行，26 秒成功。最终包为 `build/libs/securelogin-0.5.0-phase5.jar`，18,476,786 字节，与最终专用服实测包的 SHA-256 一致，为 `30befa15785cad777fef211f92faf8633e35197a76ec2c392f9f528ba79aa612`。
- 62 项 JUnit 全部通过，失败、错误与跳过均为 0。测试覆盖 RFC 6238 附录 B 的六组 SHA-1 向量取六位结果、有限时钟偏差、已用时间步、并发授权只成功一次、GCM 密文篡改与跨账号解密失败、丢失主密钥、旧库升级、恢复码替换、重认证、设备改名与撤销、改密使旧凭证失效。既有登录门、设备证明、账号、TLS 与在线审批测试均纳入回归。[RFC 6238](https://www.rfc-editor.org/rfc/rfc6238.html)
- KeePassXC CLI 2.7.12 导入使用公开 RFC 测试种子、相同标签和参数的 `otpauth://` URI，所得当前六位码与独立 PyOTP 2.9.0 一致。独立客户端兼容测试可用 `keepass_compat.py <keepassxc-cli路径>` 重跑。KeePassXC 便携包经上游发布的 SHA-256 校验。[上游发行版本](https://github.com/keepassxreboot/keepassxc/releases/tag/2.7.12)

## 专用服双客户端观察

| 操作 | 观察结果 |
|---|---|
| A 在游戏内绑定 | A 使用当前密码打开绑定页。在 640×480 游戏画面、320×240 GUI 坐标下，从屏幕渲染后的帧缓冲读取二维码。与编码矩阵及静区比较的 3,249 个模块全部一致。ZXing-C++ 2.3.0 解码，PyOTP 生成的六位码经正常按钮提交，首页显示已启用 |
| B 提交已用验证码 | A 在 17:54:58 用于绑定的验证码，B 于 17:55:22 再次提交，仍处于允许的相邻时间步内。服务端拒绝 B，异常登录列表增加一条记录 |
| B 用新码授权 | B 再次用正确密码、自己的设备签名和新验证码授权，服务端新增 TRUSTED / TOTP 设备。默认策略拒绝这条同名连接。A 的玩家实体始终为 193，tick 从 487 增至 793 |
| A 管理设备并退出 | 设备列表显示两台，A 验证密码后将 B 改名为 Fixture laptop，分别读取登录与异常记录。A 主动退出后，B 以已受信任的密钥和密码进入世界，实体为 287 |
| B 撤销、解绑及轮换 | B 从安全中心撤销 A，关闭 TOTP，并重新生成十枚恢复码。保存确认前数据库中的十个摘要保持不变；确认后仍有十个摘要，与原组重合为零 |
| B 改密并重新登录 | 修改密码后服务端要求 B 重连。使用旧密码被拒，使用新密码成功进入世界，实体为 429 |
| A 使用已撤销密钥 | A 使用正确的新密码和原密钥重新连接，服务端在 LOGIN 拒绝。B 的实体保持 429，tick 从 40 增至 694 |

最终 SQLite `quick_check` 返回 `ok`，`foreign_key_check` 无违规记录。改名、撤销、绑定确认、解绑、恢复码替换确认和改密均有对应审计记录。两端、专用服与测试转发器已关闭。

## 流量、日志与限制

本轮代理累计观测 10 次 TLS ClientHello、8,569,249 字节，记录一次连接错误。此计数包括二维码显示调试期间的连接，代理未保存逐连接错误详情。初次扫码失败后调整了游戏内二维码的模块尺寸和绘制方式，并将测试取图移到界面完成渲染之后；上表列出最终包的验收结果。

24 份可读取日志和代理检查的流量均未命中其所监测的合成密码、邀请、恢复码或种子标记。网络扫描只覆盖各标记已交给测试驱动之后的字节。另将这 24 份日志中的候选恢复码计算 SHA-256，与最终新组的十个摘要比较，未发现匹配。代理没有保存原始流量或二维码图片。原始计数在 `run/phase5-wire/result.json`，操作回执在该目录的两份客户端日志，服务端记录在 `run/phase5-packaged/logs/`。

实机范围为 Windows 离线原生 Forge。有效正版会话、Android/iOS 身份验证器、其他操作系统、代理、混合服务端和生产并发负载尚未实测。玩家入口采用需求允许的 `/auth`。本阶段每账号保留最近 200 条结果，按服主配置保留天数的策略留待后续管理阶段。

## 复现

准备两端独立游戏目录与已接受 EULA 的本地专用服，将服务端绑定到 127.0.0.1:39092，在独立 `run/phase5-packaged` 目录安装模组并为 GatePlayer 签发邀请。测试 Python 环境使用 PyOTP 2.9.0、zxing-cpp 2.3.0 和 Pillow 11.3.0；发行模组仅使用随包的 Java 二维码库。

设置 `SECURELOGIN_FIXTURE_PHASE=phase5` 后运行 `src/fixture/tools/wire_check.py`，在 `run/phase5-wire` 创建 `launch-holder` 与 `launch-candidate` 两个空文件。A 执行 join、trust、submit、savecodes，进入世界后依次执行 center、begin-totp、reauth、scan。B 执行 join、trust、submit，使用 binding-code 验证重用被拒，再用下一步的 otp 验证新设备授权。每个操作经角色目录的 fixture-action 进入客户端的正常 GUI，待日志确认再发送下一步。测试结束时两端分别执行 quit，从服务端控制台停服，再写入 `run/phase5-wire/stop` 生成汇总。
