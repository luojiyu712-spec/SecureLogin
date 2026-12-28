# SecureLogin 1.0.19

SecureLogin 在 Minecraft 的 LOGIN 阶段验证服务器指纹、玩家密码和设备密钥。新设备另需恢复码、动态验证码、在线设备批准或管理员恢复凭证。

**1.0.19 在 Windows 上加密设备私钥。** 只复制加密后的 `.device` 文件到另一台电脑，无法沿用原设备身份。客户端优先使用 TPM，没有可用 TPM 时使用 Windows 的本机和用户双层保护。首次读取旧文件时自动加密，保留设备信任和免密设置。**升级前已复制的明文私钥仍有效**，疑似泄露时请封禁旧设备并重新登记。[换机、恢复与安全边界](docs/TRUSTED_DEVICES.md#windows-设备密钥保护)

**从 1.0.18 起，默认允许同一可信设备接管旧会话。** 掉线后可以用原设备重新登录，无需等服务器判定旧连接超时。即使旧客户端还在游戏中，接管成功也会让它退出。其他设备仍按原策略处理，默认 `DENY_NEW` 拒绝它们替换在线玩家。[接管条件和关闭方法](docs/ONLINE_APPROVAL.md#重复登录)

单人世界直接使用 Minecraft 的本地登录流程，可正常新建世界和加载已有存档。账号注册和设备验证用于连接安装了 SecureLogin 的专用服。

## 安装

4 级 OP 在专用服内输入 `/securelogin admin ui` 打开管理面板，查询账号、管理设备、查看审计与会话、签发凭证或重载配置。也可直接输入指令，例如 `/securelogin admin info Alex`。从早于 1.0.16 的版本升级时，请同步更新客户端和服务端。玩家用 `/securelogin devices` 打开个人设备列表。[管理员指南](docs/ADMINISTRATION.md)

1.0.19 客户端可连接 1.0.18 服务端。Windows 上同一用户的多个游戏实例共享设备文件，请一起更新这些实例，旧版客户端无法读取加密后的文件。

1.0.7 开始把设备私钥保存在系统用户或 Android 启动器的私有数据目录。从 1.0.6 或更早版本升级时，请先备份数据库并确认玩家有恢复码或已绑定验证器，首次登录需要重新绑定。从 1.0.7 或 1.0.8 升级会保留设备状态，所有设备默认要求密码。[各平台路径与迁移](docs/TRUSTED_DEVICES.md)

1. 服务端和客户端使用 **Minecraft 1.20.1、Forge 47.4.0 或更高的 47.x 版本、Java 17**。在 Forge 官方下载页选择对应版本的 Installer。服务端安装到独立目录，按安装器生成的脚本启动；客户端启动器选择同一 Forge 配置。[Forge 官方下载](https://files.minecraftforge.net/net/minecraftforge/forge/index_1.20.1.html)
2. 在已有服上先正常停服，备份世界、账号数据库、配置及密钥。将 `securelogin-1.0.19.jar` 放入服务端及各客户端游戏实例的 `mods/`，移走旧版 SecureLogin JAR。保留原来的 `online-mode` 与世界目录，以维持既有玩家 UUID 和背包对应关系。[升级、备份和恢复](docs/DATABASE.md)
3. 启动服务端，将 `config/securelogin/identity/spki.sha256` 中的公开指纹通过独立渠道告知玩家。新服默认自动开放新账号注册。升级会保留已有注册策略，原邀请制服可在 `config/securelogin/accounts.properties` 中设置 `registrationMode=OPEN`，再在本地控制台执行 `securelogin admin reload`。在 OPEN 模式下，所有尚未注册的名称都能直接注册，包括预设 OP。离线服按玩家名授予 OP 权限，对外开放前应由本人完成这些名称的注册。
4. 玩家首次连接时核对指纹，在注册界面设置并确认密码，保存十枚恢复码后即可入服。入服后按 **K** 管理设备、开启身份验证器或更改密码。可在「选项 → 控制 → 按键绑定 → SecureLogin」修改按键。[玩家指南](docs/SECURITY_CENTER.md)

在「设备管理」中对选定的可信设备点击「开启免密」并验证当前密码。以后该设备可用私钥直接登录此账号。点击「关闭免密」可恢复密码登录。复制恢复码时，剪贴板会包含保管提醒，每枚码单独一行。

陌生设备在同名账号在线时通过密码验证，原玩家会收到带配对码的聊天消息，可点击允许、拒绝、封禁或查看详情。玩家可以按 K 打开设备管理，验证当前密码后解除本账号的设备封禁。解封后，该设备仍需重新授权。

已有账号忘记密码时，点击登录表单的「忘记密码」，输入一枚未用恢复码或已绑定验证器的 6 位动态码，再输入并确认新密码。验证成功会核销该码，旧密码在新密码保存成功后失效。重新连接即可用新密码登录。输入框默认遮盖内容，点击右侧的眼睛图标可以切换显示和隐藏。

模组源码位于 `src/main/java/`，账号库适配代码位于 `src/accountBackend/java/`。从工程根目录执行 `.\gradlew.bat clean build`，Linux/macOS 构建脚本为 `sh gradlew clean build`。Gradle 会生成可同时安装于两端的 `build/libs/securelogin-1.0.19.jar`。首次构建需下载构建依赖，已有完整缓存时可加 `--offline`。

## 运维资料

- [服务器管理员使用指南](docs/ADMINISTRATION.md) · [可转发的玩家上线公告](docs/PLAYER_ANNOUNCEMENT.md)
- [配置、限流与会话策略](docs/CONFIGURATION.md)
- [旧账号迁移、数据库和主密钥备份](docs/DATABASE.md)
- [网络协议](docs/NETWORK_PROTOCOL.md) · [安全边界](docs/SECURITY_MODEL.md)
- [发行测试和兼容性](docs/TESTING.md) · [开发状态](docs/DEVELOPMENT_STATUS.md)
- [第三方库及许可](docs/THIRD_PARTY.md)
