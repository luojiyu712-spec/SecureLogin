# SecureLogin 1.0.63

SecureLogin 在玩家进入 Minecraft 专用服前验证服务器指纹、玩家密码和设备密钥。新设备还需通过恢复码、动态验证码、在线设备批准或管理员凭证完成授权。单人世界沿用 Minecraft 的本地登录流程。

[下载 1.0.63](https://github.com/luojiyu712-spec/SecureLogin/releases/tag/v1.0.63) · [安装](#安装) · [玩家指南](docs/SECURITY_CENTER.md) · [管理员指南](docs/ADMINISTRATION.md)

## 1.0.19 → 1.0.63 主要变化

- **账号管理** 按 **K** 查看设备登录记录、异常提醒和剩余恢复码，也能更换本机密钥或让其他设备下线。管理员封禁设备时可选择同时踢出。
- **设备保护** 新增本机自检、加密备份和换机恢复引导。Android、Linux 和 macOS 可根据系统能力保护设备私钥。
- **登录与找回** 恢复码和验证器绑定信息默认隐藏。输入凭证时可定位格式错误。通过「忘记密码」重置后，所有设备都会关闭免密登录。
- **注册与重试** 取消注册时尝试清理临时文件。游戏意外退出后，下次在同服注册时会继续检查残留文件。

## 从 1.0.18 或 1.0.19 升级

**可以直接升级到 1.0.63。** 保留原服务器身份、账号库和玩家设备文件后，原设备通常可继续使用原密码或免密登录。服主可以先更新服务端，再安排玩家更新客户端。[直接升级测试记录](docs/TESTING.md#从玩家版-1018-直接升级到-1063)

- **服主**请先正常停服，备份世界、账号数据库、配置和密钥。保留原来的 `online-mode` 和世界目录，确保玩家 UUID 和背包仍对应原账号。更早版本请先查看[升级与回退说明](docs/ADMINISTRATION.md#升级备份与还原)。
- **玩家**请先确认有可用的恢复码或验证器。共用设备目录的游戏实例请一起更新。Windows 首次读取 1.0.18 的旧文件时会加密私钥，迁移后 1.0.18 无法读取。非 Windows 平台启用新版加密后，旧客户端也可能无法读取。[设备文件兼容性](docs/TRUSTED_DEVICES.md#设备密钥保护与升级)。
- 升级前已复制的明文私钥仍可能有效。若怀疑泄露，请在原设备按 **K → 更换设备密钥**，或联系服主封禁旧设备并重新授权。

## 安装

1. 客户端和专用服均使用 **Minecraft 1.20.1、Forge 47.4.0 或更高的 47.x 版本、Java 17**。将 `securelogin-1.0.63.jar` 放入双方各自的 `mods/` 目录，移走旧版 SecureLogin JAR。[Forge 官方下载](https://files.minecraftforge.net/net/minecraftforge/forge/index_1.20.1.html)
2. 新装默认开放注册，包括预设 OP 在内的未注册名称都可以被认领。已有离线服首次安装时，请先限制访问，让 OP 和老玩家认领原名，再对外开放。升级已有 SecureLogin 服务器会保留原注册策略。[注册策略与邀请码](docs/CONFIGURATION.md#注册)
3. 服主通过玩家熟悉的独立渠道公布 `config/securelogin/identity/spki.sha256` 中的完整指纹。玩家首次连接时核对指纹，按提示设置密码，把十枚一次性恢复码保存在换机后也能访问的私密位置。

## 常用操作

- 玩家按 **K** 打开账号安全中心，或输入 `/securelogin devices` 管理设备。开启免密需要验证当前密码。掉线后，默认可用[同一可信设备接管旧会话](docs/ONLINE_APPROVAL.md#重复登录)。
- 收到陌生设备的授权请求时，请先核对两端的配对码。如果并非本人发起，请拒绝。忘记密码时，可用未使用的恢复码或已绑定验证器的动态码[重置密码](docs/SECURITY_CENTER.md#忘记密码)。
- 4 级 OP 在专用服内输入 `/securelogin admin ui` 打开管理面板，查询账号、管理设备、查看审计与会话或重载配置。[管理指令](docs/ADMINISTRATION.md#指令速查)

## 构建

模组源码位于 `src/main/java/`，账号库适配代码位于 `src/accountBackend/java/`。在工程根目录执行 `.\gradlew.bat clean build`，Linux 和 macOS 使用 `sh gradlew clean build`。生成的 `build/libs/securelogin-1.0.63.jar` 可同时安装于两端。首次构建需下载依赖，已有完整缓存时可加 `--offline`。

## 运维资料

- [服务器管理员使用指南](docs/ADMINISTRATION.md) · [可转发的玩家上线公告](docs/PLAYER_ANNOUNCEMENT.md)
- [配置、限流与会话策略](docs/CONFIGURATION.md)
- [旧账号迁移、数据库和主密钥备份](docs/DATABASE.md)
- [网络协议](docs/NETWORK_PROTOCOL.md) · [安全边界](docs/SECURITY_MODEL.md)
- [发行测试和兼容性](docs/TESTING.md) · [逐版开发记录](docs/DEVELOPMENT_STATUS.md)
- [第三方库及许可](docs/THIRD_PARTY.md)
