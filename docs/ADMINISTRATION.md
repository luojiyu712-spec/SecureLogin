# SecureLogin 1.0.19 服务器管理员使用指南

从 1.0.15 起，已通过 SecureLogin 验证的 4 级 OP 可在游戏内直接执行下表全部管理指令。游戏内输入时加上 `/`，例如 `/securelogin admin info Alex`。本地控制台省略 `/`。管理面板 `/securelogin admin ui` 仅供游戏内 4 级 OP 使用。

## 首次安装与上线

1. **安排维护并备份。** 正常停服，等服务端进程退出。保存世界目录（含 `playerdata/`）、`server.properties`、`ops.json`、`whitelist.json`、`usercache.json` 和旧账号系统的数据。保留原来的 `online-mode`、世界目录和玩家名大小写，以便原玩家取回对应的背包和权限。
2. **两端安装同一版本。** 服务端与客户端均使用 Minecraft 1.20.1、Forge 47.4.0 或更高的 47.x 版本、Java 17。将 `securelogin-1.0.19.jar` 放进双方游戏实例各自的 `mods/`，移走旧版 SecureLogin JAR。项目构建好的文件位于 `build/libs/`。
3. **在仅维护人员可连接的环境中首启。** 服务端会在 `config/securelogin/` 生成配置。新装默认 `registrationMode=OPEN`，包括预设 OP 在内，尚未注册的名称都可以直接注册。已有离线服首次加装时，建议先将 `accounts.properties` 中的 `registrationMode` 设为 `INVITE_ONLY`，在本地控制台执行 `securelogin admin reload`。通过原有联络渠道核实玩家，再按原名签发 `invite`，优先让 OP 及老玩家认领名称。
4. **公布服务器指纹。** 将服务器地址和 `config/securelogin/identity/spki.sha256` 中完整的 64 位十六进制指纹发到玩家已知的公告渠道。只公开这个指纹，`identity/` 内的密钥库和密码由服主保管。玩家首次连接时核对全部字符，一致后选择「信任此公钥」。
5. **验收后开放。** 用测试账号按所选策略注册，设置密码，保存十枚恢复码并确认。退出后用同一设备和密码重连，再用另一台设备验证授权流程。默认策略下，若原设备仍在线，新设备完成授权后还要等原设备退出再重连。老服另请一名已认领的老玩家核对背包和位置，并由 OP 确认管理面板可用。可直接转发[玩家上线公告](PLAYER_ANNOUNCEMENT.md)。

## 常用配置

下列文件都位于 `config/securelogin/`。编辑并保存后，在本地控制台执行 `securelogin admin reload`；收到成功回显后，用新连接验证。重载失败时，修正文件后再试。

| 想调整的行为 | 文件与设置 |
|---|---|
| 谁可以注册 | `accounts.properties` 的 `registrationMode`。新服默认 `OPEN`；`INVITE_ONLY` 或 `ADMIN_ONLY` 要求按名签发凭证；`DISABLED` 暂停新注册，已有账号仍可登录。旧服也可选 `PROTECTED_OPEN`，要求名单内的名称凭邀请认领；发现无法对应的旧玩家数据时，所有新注册均需邀请。 |
| 同一可信设备重连 | `approvals.properties` 的 `allowSameDeviceTakeover` 默认开启，升级时缺少该项也会开启。接管会断开旧客户端，无需它确认。设为 `false` 可让同设备也遵循下一行的策略。[接管条件](ONLINE_APPROVAL.md#重复登录) |
| 其他重复登录 | `approvals.properties` 的 `duplicateLoginPolicy` 默认值为 `DENY_NEW`，保留原会话。`REQUIRE_ONLINE_APPROVAL` 要求原玩家另行批准会话替换。`ALLOW_AUTHENTICATED_REPLACE` 允许通过全部验证的新连接替换原会话。 |
| 可信设备数量与人工恢复时限 | `management.properties` 的 `maximumTrustedDevices` 默认每账号 5 台，`recoveryMinutes` 默认 10 分钟。 |

## 游戏内账号管理

具有 4 级 OP 权限的管理员登录专用服后，输入 **`/securelogin admin ui`**。1.0.16 的面板需要两端同时升级。列表可滚动翻页，按 Esc 返回上一级，右上角的叉号关闭面板。

| 入口 | 可执行的操作 |
|---|---|
| 账号 | 按玩家名搜索当前身份域的账号，包括离线玩家。清空搜索框后按回车显示全部账号。输入完整玩家名，点击搜索按钮旁的历史图标，可以查询尚未注册玩家的邀请记录。 |
| 账号 → 资料 | 查看账号状态、身份模式、可信设备数和验证器状态。点击账号 UUID 或 Minecraft UUID 可复制。可锁定或解锁账号，给正常账号签发设备恢复凭证，给待绑定账号签发绑定码。 |
| 账号 → 设备 | 选择设备查看完整 UUID、撤销授权或封禁设备密钥。 |
| 账号 → 审计 | 查看最近 50 条事件，时间以 UTC 显示。点击一条记录查看事件代码、操作来源和目标设备。 |
| 会话 | 查看待验证数、预留或在线的会话数和在线玩家列表。点击刷新获取最新数据。 |
| 邀请 | 输入区分大小写的玩家原名，确认签发一次性注册凭证。 |
| 配置 | 保存服务端配置文件后，在此确认重载。校验失败时继续沿用原设置。 |

签发成功后可复制相对于服务端根目录的文件路径。凭证明文保存在服务端文件中，交付方式见下文。

通过文字指令变更账号和设备、签发凭证或重载配置时，审计记录会标明操作者的 Minecraft UUID。游戏内的指令回显只发给执行者。

## 查询账号

在本项目的 Windows 测试服上，通过 `run/test-server/start.bat` 启动时，打开的窗口就是可输入指令的控制台。已有实例在后台运行时，如需切换到交互控制台，请安排停服后再用该脚本启动。

以下示例采用控制台写法，游戏内请在每条指令前加上 `/`。把示例名 `Alex` 换成玩家注册时的准确名称，保留大小写。

```text
securelogin admin info Alex
securelogin admin devices Alex
securelogin admin audit Alex
```

先用 `info` 确认账号，再用 `devices` 找到目标设备。**撤销和封禁需要复制设备列表中的完整设备 UUID**。`info` 返回的账号 UUID、Minecraft UUID，以及玩家界面显示的八位设备编号都不能代替它。查询和操作均使用服务器当前的正版或离线身份域。

## 指令速查

下表中的 `<玩家名>` 和 `<设备UUID>` 是占位符，输入时连同尖括号一起替换。

| 管理指令（游戏内加 `/`） | 用途与结果 |
|---|---|
| `securelogin admin info <玩家名>` | 查看账号状态、账号 UUID、Minecraft UUID、可信设备数和验证器绑定状态。 |
| `securelogin admin devices <玩家名>` | 每行显示一台设备的完整 UUID 和状态。免密设置由玩家在设备管理里查看和更改。 |
| `securelogin admin audit <玩家名>` | 按 UTC 时间从新到旧列出最近 50 条记录，可核对登录、设备变更和管理员操作。 |
| `securelogin admin sessions` | 查看待认证、已预留或在线的会话统计，以及当前在线玩家名称。 |
| `securelogin admin revoke <玩家名> <设备UUID>` | 撤销可信或待授权设备，同时清除其免密权限。默认允许玩家在下一次登录时重新验证并授权。 |
| `securelogin admin blockdevice <玩家名> <设备UUID>` | 封禁该账号下指定的设备公钥，同时清除免密权限。已撤销的设备也可封禁。 |
| `securelogin admin lock <玩家名>` | 锁定整个账号，使已有认证许可失效，取消该账号未使用的管理员恢复凭证和名称绑定凭证。 |
| `securelogin admin unlock <玩家名>` | 恢复锁定前的账号状态。缺少原状态记录的历史账号会进入待绑定状态。 |
| `securelogin admin invite <玩家名>` | 为需要邀请码的新玩家签发一次性注册凭证。默认开放注册，预设 OP 首次注册也免邀请码。 |
| `securelogin admin enroll <玩家名>` | 为状态为 `PENDING_DEVICE_ENROLLMENT` 的历史账号签发首台设备绑定码，玩家同时需要原密码。 |
| `securelogin admin recovery <玩家名>` | 为 `ACTIVE` 账号签发一次性设备恢复凭证。适用于玩家仍记得密码，但失去设备和第二验证方式的情况。 |
| `securelogin admin reload` | 重新读取 `config/securelogin/` 下的 `accounts.properties`、`management.properties` 和 `approvals.properties`。校验失败时保留原设置。 |

## 玩家报告设备丢失或可疑登录

1. 核对玩家身份，运行 `info`、`devices` 和 `audit`。审计中的 `PLAYER_ALLOW_PASSWORDLESS` 表示玩家为对应设备开启了免密，`PASSWORDLESS_LOGIN` 表示实际发生过免密登录。
2. 玩家更换设备并允许以后重新授权时，使用 `revoke`。怀疑私钥已被他人取得时，使用 `blockdevice`。例如，假设设备列表给出的完整 UUID 为下列值，封禁后再查一次即可确认结果。
   
   ```text
   securelogin admin blockdevice Alex 12345678-1234-4123-8123-123456789abc
   securelogin admin devices Alex
   ```

3. 在列表里核对该设备已显示 `BLOCKED`。封禁仅对这个账号的这把公钥生效，同一台电脑使用其他账号时仍按其他账号的规则处理。如果需要阻止该账号从任何设备登录，可使用 `lock`。**已经进入世界的玩家不会自动掉线**；如需立即断开该连接，可在控制台另行执行原版指令 `kick Alex`。
4. 误封时，玩家可从另一台能登录该账号的设备按 **K → 设备管理 → 解除封禁**，输入当前密码。设备会从 `BLOCKED` 变为 `PENDING`，下次还需重新授权。重新授权后默认需要密码。账号锁定则由管理员使用 `unlock` 解除。

## 玩家换机、丢失验证方式或忘记密码

| 玩家情况 | 处理方法 |
|---|---|
| 记得密码，有未用恢复码或已绑定的验证器 | 新设备输入密码后，在设备授权页填写恢复码或 6 位动态码。有可信设备在线时，也可由原设备批准。 |
| 记得密码，但设备、恢复码和验证器都已丢失 | 核实归属后执行 `securelogin admin recovery <玩家名>`，把文件中的凭证私下交给本人。玩家输入原密码，再在**设备授权页**填写该凭证。达到可信设备上限时，先核对并撤销一台旧设备。 |
| 忘记密码，仍持有玩家恢复码或验证器 | 在密码输入页点**忘记密码**，验证后设置新密码，再重新连接。管理员签发的设备恢复凭证不能用于此步骤。 |
| 忘记密码，同时丢失玩家恢复码和验证器 | 当前版本没有管理员代设密码的指令。请玩家先从自己的备份中找回未用恢复码，或恢复已绑定的验证器，再走「忘记密码」流程。 |

### 一次性凭证如何交付

签发成功后，执行者只会看到服务端私密文件的路径。无法访问该文件的 OP 需请服主协助交付凭证。打开文件，把其中的凭证通过私密渠道交给已核实的玩家，交付后删除明文文件。表中目录均相对于服务端根目录。

| 签发指令 | 文件目录 | 有效期 |
|---|---|---|
| `invite`、`enroll` | `config/securelogin/private-invites/` | 15 分钟。同一身份域和名称重新签发后，以最新一枚为准。 |
| `recovery` | `config/securelogin/private-recovery/` | 默认 10 分钟，由 `management.properties` 的 `recoveryMinutes` 控制。同账号重新签发会使前一枚失效。 |

玩家使用人工恢复凭证完成设备授权后，仍要遵守同名在线会话策略。默认保留原在线连接，等原玩家退出即可从已授权设备重新连接。锁定账号、改密或确认更换恢复码也会使未使用的人工恢复凭证失效。

## 常见指令回显

| 回显 | 下一步 |
|---|---|
| `No matching account` 或 `No matching devices` | 核对玩家原名、大小写和服务端身份域。新玩家完成注册并确认保存恢复码后才会建立账号及首台设备记录。 |
| `No matching device state change` | 重新运行 `devices`。核对完整 UUID、所属玩家和现有状态，例如已经是 `BLOCKED` 的设备无需再次封禁。 |
| `No matching state change` | 运行 `info` 确认账号存在，以及是否已经处于要设置的锁定或解锁状态。 |
| `SecureLogin: recovery failed` | 先用 `info` 确认账号为 `ACTIVE`，再检查服务端进程对私密交付目录的写入权限。 |

## 升级、备份与还原

- **升级前**正常停服，保存同一时间点的世界、名单、配置、`config/securelogin/securelogin.db` 及仍存在的配套 WAL 文件。受控保存整个 `config/securelogin/identity/`，另行保管与数据库配套的 `config/securelogin/totp-master.key`。备份中排除已签发的明文交付文件。
- **从 1.0.18 升级**时，Windows 玩家可先更新客户端，服务端仍使用 LOGIN 协议 8。仅更新服务端无法保护玩家本机的文件。请提醒玩家更新共用设备密钥的所有实例并保管好恢复码。加密后旧客户端无法读取该文件。怀疑迁移前的明文私钥泄露时，用 `blockdevice` 封禁原公钥，请玩家退出游戏并移走对应的旧文件，再重新授权新密钥。[Windows 设备密钥保护](TRUSTED_DEVICES.md#windows-设备密钥保护)
- **从 1.0.6 或更早版本升级**时，提前确认玩家持有未用恢复码或已绑定验证器。旧设备需要重新绑定。若 `info` 显示历史账号处于 `PENDING_DEVICE_ENROLLMENT`，按上表签发 `enroll` 绑定码。
- **还原或回退版本**时，先在独立目录恢复与目标 JAR 匹配的快照和密钥。对数据库副本执行 `PRAGMA quick_check;`，预期得到 `ok`。恢复旧库可能让已用恢复码和已撤销设备重新有效；对照快照后的审计记录处理受影响账号，再核对公开指纹并用测试账号登录，最后恢复对外服务。

完整配置项、备份校验步骤和玩家界面见[配置说明](CONFIGURATION.md)、[数据库与备份](DATABASE.md)和[玩家安全中心](SECURITY_CENTER.md)。
