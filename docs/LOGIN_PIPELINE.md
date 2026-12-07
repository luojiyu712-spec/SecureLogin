# Forge 47.4.29 的登录边界

0.4.0 新增在线设备授权和独立会话替换策略。[协议与配置变更](ONLINE_APPROVAL.md)

**SecureLogin 在原版处理重复登录前完成认证。** 自 1.0.11 起，服务端在 `ServerLoginPacketListenerImpl.handleAcceptedLogin()V` 即将调用 `PlayerList.canPlayerLogin` 时消费一次性许可。其他模组可以在方法入口暂停登录、等待异步检查并逐 tick 重试。真正进入接纳流程后，SecureLogin 仍会复核连接、最终玩家身份、在线玩家和预留，随后才可能向客户端发送登录成功包。[实测记录](TESTING.md)

## 账号与设备登录路径（Phase 3 起）

进入 Forge LOGIN 协商后，服务端异步查找账号，向连接签发包含服务器身份、账号 ID、连接 ID、随机数和剩余期限的设备挑战。客户端核对当前 TLS 对端，提交密码、公钥及签名。服务端对同一挑战验签并核验密码，随后复查库中设备资格。已登记设备可继续；首设备须确认保存恢复码，陌生设备须提交未使用的恢复码。交互共用原来的 180 秒截止和 Forge 协商屏障。完成事务后重查资格，在原版接纳与放置入口核对当前连接许可。新设备得到授权后仍受 DENY_NEW 限制。[消息格式](NETWORK_PROTOCOL.md) · [设备与迁移](TRUSTED_DEVICES.md)

## Phase 2 登录路径（历史）

1. 客户端在所选服务器的 Minecraft 握手前建立 TLS 1.3。首次使用的地址需核对服务器公钥指纹。专用服可接受明文状态查询，远程明文 LOGIN 在安装原版登录监听器前被拒。TLS 持续保护同一游戏连接。[传输与信任](SECURITY_MODEL.md)
2. 完成原版 HELLO（正版服还须通过原版会话验证）后，Forge 发布 `PlayerNegotiationEvent`。服务端创建绑定本连接的挂起任务，依据身份域、原始名称和预期 UUID 异步查询 SQLite。既有账号进入登录，允许注册的名称按策略显示普通注册或邀请注册界面。身份冲突或注册策略禁止时终止新连接。[账号匹配与迁移](DATABASE.md)
3. 服务端在 `securelogin:login` 发出协议 2 的单飞查询。原生界面在当前连接仍有效时接受输入，注册时需确认密码。应答携带本次挑战、动作与必要凭证。服务端检查 TLS、挑战、状态和硬截止，再把账号工作交给有界执行器。[字段与上限](NETWORK_PROTOCOL.md)
4. 注册在一个 SQLite 事务中建立待绑定账号并消费适用的邀请码。账号服务按连接提供的身份域和 UUID 核对已注册账号，再用 Argon2id 验证密码。返回结果时仍须复核服务实例、连接、TLS、状态及期限。失败、过期或取消只结束新请求。密码正确后调用设备验证器，常规包返回待设备验证并断开，此时仍未发送登录成功包。
5. 隔离测试模组可模拟设备许可以验证后续路径。连接随后经过协商屏障、一次性许可、最终名称及 UUID 检查、连接独占的预留和放置后登记。单纯等待、取消或提交密码都不能取得预留。[Phase 2 实测记录](PHASE2_TESTING.md)

## Phase 1 实际路径（历史记录）

1. 构造登录监听器时保存单调起始时间。协商事件分配每连接独立的等待 future，并在 Netty event loop 安装一次性硬截止。关闭回调只释放本连接的等待、计时器及会话。
2. 服务端 tick 在 `securelogin:login` 上按需发起查询。从 `-0x534C0000` 递减的事务索引与当前版本 Forge 的非负握手索引分开。按此版本 `LoginWrapper` 的通道名、长度和数据布局封装 S2C；C2S 通过收到的 Forge dispatcher 回复。每次最多有一个未应答查询。协议版本用通道谓词核对，内层请求是 16 字节随机 UUID，应答还包含一个严格校验的等待或提交字节。兼容性仍需针对其他自定义负索引实现单独测试。
3. GUI 只在连接仍匹配原版 ConnectScreen 时打开，保留其 tick 和断线处理。等待时约每 2 秒一次查询应答。响应不续期硬截止。服务端只在人工等待阶段抵消原版当 tick 的计数增量，两端读空闲处理器始终保留。独立计时器、轮询及最终准入都校验同一个 180 秒预算。
4. 只有服务器验证器成功才能把状态设为 VERIFIED 并解除屏障。接纳入口原子检查规范名、UUID、在线玩家及预留并消费许可；放置入口再检查本连接持有的预留。放置成功后登记在线所有者。生产构建尚未接入账号服务；测试决定来自单独加载的回环测试模组。

下列源码记录保留了 Phase 0 的候选方案。Phase 1 选择逐次查询来支持长等待，未采用一次查询一直延后应答的方案。

## 核查材料与复核方式

| 本次实际读取的材料 | 复核定位 |
|---|---|
| Minecraft 1.20.1，MCPConfig `1.20.1-20230612.114412` 的 `joined/decompile/output.jar`，应用 Forge 补丁前 | `ServerLoginPacketListenerImpl.java` 第 63、74、111 行；`PlayerList.java` 第 412 行。归档 SHA-256 为 `2ed0ac4aedaa66e8734029fea9f502cff97b74598395a2da8b462768a7a374f7` |
| Forge 官方 `1.20.1-47.4.29-sources.jar` | 含 Forge 网络类与 `patches/net/minecraft/`。归档 SHA-256 为 `ca9fd835ef43e835dfec1c6d7f2130f75982a9a096e03c7e249ae1612b8fc103`。[官方源码包](https://maven.minecraftforge.net/net/minecraftforge/forge/1.20.1-47.4.29/forge-1.20.1-47.4.29-sources.jar) |
| ForgeGradle 合并补丁后的 `forge-1.20.1-47.4.29_mapped_parchment_2023.09.03-1.20.1-sources.jar` | SHA-256 为 `c9b2f953bca5636f63b9cad837329bfa99fe3a9add6fb628c3cccdaaa0aea51c`。下文行号取自该归档。Parchment 提供参数名及注释，本工程编译使用 Mojang official 方法名 |

本机可在 Gradle 用户目录的 `caches/forge_gradle/minecraft_user_repo` 下按上述文件名定位源码。用 `jar tf` 列目录，或在 IDE 中打开归档内的类；重生成源码时按方法名定位。对整份映射源码搜索 `multiplayer.disconnect.duplicate_login` 和对 `.getPlayerForLogin(` 的调用，各命中一处。第三方模组和混合服务端另行验证。

## 一个专用服连接的实际顺序

| 顺序 | 源码入口 | 对认证的影响 |
|---|---|---|
| 1 | `ServerHandshakePacketListenerImpl.handleIntention` → `ServerLifecycleHooks.handleServerLogin`（152–180） | Forge 检查网络版本和原版客户端兼容性，注册连接的握手处理器。原版设置 LOGIN，核对 MC 协议并安装服务端登录监听器 |
| 2 | `ServerLoginPacketListenerImpl.handleHello`（155 起）、`handleKey` | HELLO 后可取名称。离线专用服构造 UUID 为空的 GameProfile，进入 NEGOTIATING；正版专用服先完成 KEY、加密和 `hasJoinedServer` 校验，成功后带已核验的档案进入 NEGOTIATING。内存连接与单人服主还有独立分支 |
| 3 | `ServerLoginPacketListenerImpl.tick`（63–82）→ `NetworkHooks.tickNegotiation` → `HandshakeHandler.tickLogin/tickServer`（341–383） | 首个协商 tick 向 Forge 总线发布 `PlayerNegotiationEvent(connection, profile, pendingFutures)`。此时可能只有名称，不能假定 UUID 或 ServerPlayer 已就绪 |
| 4 | `HandshakeHandler.tickServer` | 每 tick 至多发送一个预收集查询，跟踪需要响应的索引。已发完、待响应索引为空、等待任务为空，才清除握手处理器并返回 true。监听器转 READY_TO_ACCEPT；下一个 tick 才执行接纳 |
| 5 | `ServerLoginPacketListenerImpl.handleAcceptedLogin`（102–137） | 依次补全离线档案（用原拼写派生 UUID）、调用 `PlayerList.canPlayerLogin` 检查封禁/白名单/容量、设置 ACCEPTED、协商压缩、发送 LOGIN 成功包 `ClientboundGameProfilePacket`、按 UUID 查询在线玩家、调用 `getPlayerForLogin` |
| 6 | `PlayerList.getPlayerForLogin`（412–433） | 扫描在线列表的 UUID，并补查 `playersByUUID`。第 429 行向旧玩家的连接发送 `multiplayer.disconnect.duplicate_login`，随后创建新 ServerPlayer。这里才有原版顶号副作用 |
| 7 | `ServerLoginPacketListenerImpl.placeNewPlayer` 或 DELAY_ACCEPT 分支 | 有旧玩家时先等其离开再放置新玩家。进入 DELAY_ACCEPT 时旧连接已被要求断开。正常放置会读取玩家数据、安装游戏监听器、发 PLAY 包、写在线表。Forge 的登录完成事件在 `PlayerList.placeNewPlayer` 末尾（262） |

客户端的切换点是 `ClientHandshakePacketListenerImpl.handleGameProfile`（128–134）：收到登录成功包就设置 PLAY，调用 Forge 成功钩子并安装 `ClientPacketListener`。成功包本身属于 LOGIN。服务端按发送包的协议在 `Connection.sendPacket/doSendPacket` 切换编码；放置玩家时发送的 `ClientboundLoginPacket` 属于 PLAY。等到放置玩家、客户端进入世界或收到登录完成事件才拒绝，都晚于本项目的边界。

## Phase 0 调查的原生暂停与应答机制

1. **挂起。** 在 `MinecraftForge.EVENT_BUS` 同步处理 `PlayerNegotiationEvent`，给这条 Connection 建立上下文，调用 `enqueueWork(Future<Void>)` 放入一个手动完成的 future。未完成时 Forge 会继续推进其他模组的握手，并在后续 tick 检查 future。无需阻塞 Netty 或服务器 tick。
2. **首轮查询。** 使用必需的、版本严格相等的 `SimpleChannel`。参照 `NetworkInitialization.getHandshakeChannel` 注册带方向与 `loginIndex` 的消息。服务端将固定的协议问候用 `markAsLoginPacket` 纳入协商；`LoginWrapper` 以 `fml:loginwrapper` 封装通道名和数据，Forge 分配本连接的事务索引。收集器只取得 `isLocal`，不能在这里读取玩家、为其生成凭证或推断账号状态。
3. **界面与响应。** 客户端 `handleCustomQuery` 先交给 `NetworkHooks.onCustomPayload`；未处理才回复同一索引的空响应。处理器需及时标记 handled，复制有界数据，保存一次性应答所需的上下文，在客户端主线程调用 `Minecraft.setScreen`。最小 Screen 保留原 ConnectScreen 与对应 Connection，显示期间单一驱动原屏的 `tick()`（151–158，含断开处理），提交前复核仍是同一连接和查询。用 `SimpleChannel.reply(message, context)` 回送原索引，提交后恢复原连接屏；断开、取消或换服后丢弃旧回调，避免覆盖断线屏。实际渲染、界面竞争、缩放及连接泵送需实测。
4. **解析。** 服务端 `handleCustomQueryPacket` → Forge wrapper → 模组处理器。Forge 的 `HandshakeHandler.indexFirst` 用于回收预收集查询所占的索引；`handleIndexedMessage` 对意外索引仅记录错误。模组自行检查连接、请求、协议、方向、长度、期望状态和期限。原版双向查询体上限均为 1 MiB，模组按消息类型设置更小的上限。
5. **放行或拒绝。** 认证成功先记录仅服务端可授予的许可，再完成 future，让 Forge 自然进入 READY_TO_ACCEPT。失败先标记终态、作废许可、关闭当前待登录连接，再结束等待。`tickServer` 会移除异常完成或取消的 future，因此 future 只适合协调时序。禁止以 future 完成、握手 ACK 或 GUI 提交作为准入证明。

**多轮限制。** `HandshakeHandler` 构造时已经收集查询列表。公开的 `reply` 能延后一次已收到查询的响应；它没有提供任意追加下一轮预收集查询的 API。`sendToServer` 会使用 PLAY。Phase 1 的最小往返只需固定问候和一次应答。后续 TLS、多因素或保活如需动态查询，候选是连接级单飞查询适配层，使用带独立资源名的 LOGIN 查询，明确分配与 Forge/其他模组互不冲突的事务索引。C2S 原包只有索引和可空数据，Forge 把其通道识别为 loginwrapper，必须在路由层可靠区分自有应答。验证前不采用这个扩展，也不直接操作 Forge 的私有列表。

## 候选注入点及超时

| 位置 | 设计与兼容性条件 |
|---|---|
| `handleAcceptedLogin()V` 的可取消 HEAD | 必要的最终服务端检查。在任何成功通知或顶号操作前，同一主线程操作内复核连接、有效期、身份域、规范名、实际/预期 UUID 和在线会话，原子取得账号名及 UUID 的预留并消费一次性许可。任一不匹配即取消此次接纳并断开新连接。保留原版封禁、容量和正版检查 |
| 连接关闭与放置完成 | 监听当前 channel 的关闭，记录放置完成，将预留移交给带 Session ID 的正式会话。异常或原版拒绝时回收预留。DELAY_ACCEPT 横跨 tick，预留必须持续到放置完成或终止；旧会话的关闭只按旧 ID 释放。Phase 1 使用 DENY_NEW |
| `ServerLoginPacketListenerImpl.tick()V` 的登录计时 | 源码是 `tick++ == 600`，20 TPS 约 30 秒，覆盖协商等待。前期先在此预算内验证最小往返。长等待方案只在活跃认证窗口单独记账，保留前后原版计时，并另设从连接开始计的单调时钟硬截止（候选 180 秒）。越过相等比较后直接恢复计数会漏判，必须覆盖边界 tick、低 TPS 和退出等待后的超时 |
| 网络读空闲 | 服务端远程连接的 `ServerConnectionListener` 使用 `forge.readTimeout`，缺省 30 秒；客户端 `Connection` 安装 30 秒读超时。所查 `HandshakeHandler.tickServer` 没有自己的人工输入超时。只延长 600 tick 仍可能被读空闲断开。长等待需验证有界的双向保活，或在双方 event loop 上对本连接临时调整读取期限并及时恢复原处理器策略。任何消息都不能续期硬截止 |

Phase 1 应要求 Mixin 在固定方法上准确匹配（包括重混淆 JAR 的启动测试），关键注入缺失时停止加载。其他改写登录链的 Mixin、代理和混合服务端可能改变副作用顺序；更换版本先复核上述调用点。在已检查的原生链上，没有必要修改全局 PlayerList 踢人代码。

## 缺模组与物理侧隔离

`ServerLifecycleHooks.handleServerLogin` 会在服务端有必需网络通道时拒绝 vanilla 客户端。Forge 客户端的通道表由 `validateServerChannels` 比对，缺项映射为 `NetworkRegistry.ABSENT.version()`。Phase 1 的双端谓词只接受精确协议号。Phase 2 服务端要求协议 2。客户端的普通服兼容设置允许目标服务端缺少该通道，提交 SecureLogin 凭证仍须通过 TLS 与指纹校验，SecureLogin 服务端仍需最终许可。[玩家连接设置](PLAYER_PHASE2.md)

协议 DTO、入口和服务端处理器保持公共类型签名；Screen、Minecraft 和渲染代码放在客户端包，由物理侧限定的客户端注册入口加载。专用服启动、缺模组客户端及与另一个登录通道共存均列入 Phase 1 验收。
