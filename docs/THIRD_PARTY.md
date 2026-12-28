# 第三方依赖

| 组件 | 本工程用途与版本 | 许可与位置 |
|---|---|---|
| Xerial sqlite-jdbc | SQLite JDBC 驱动与平台本地库，3.54.1.0，原始 JAR 嵌入发行包 | Apache-2.0 及上游随附声明；嵌套 JAR 的 `META-INF/maven/org.xerial/sqlite-jdbc/LICENSE*` |
| Bouncy Castle bcprov-jdk18on | Argon2id 密码哈希与 Ed25519 验签，1.87，原始 JAR 嵌入发行包 | Bouncy Castle 许可，嵌套 JAR 的 `META-INF/LICENSE.md` |
| Project Nayuki QR Code generator | 本地生成身份验证器二维码，1.8.0，源码位于 `com.securelogin.internal.qrcodegen` 包 | MIT，源码头及发行包的 `META-INF/LICENSE-qrcodegen.txt` |
| Java Native Access（JNA） | Windows 客户端调用 CNG 和 DPAPI。使用 Minecraft 1.20.1 运行环境提供的 5.12.1，不随模组重复打包 | [Apache-2.0 或 LGPL-2.1 及以上](https://github.com/java-native-access/jna/blob/5.12.1/LICENSE) |
| Minecraft Forge | 运行时平台，最低版本 47.4.0，由使用者安装 | Forge 随附的许可见 `gradle/FORGE-LICENSE.txt` |
| Mixin、MixinGradle、JUnit | 构建期映射、注入处理与测试；Mixin 0.8.5、MixinGradle 0.7.38、JUnit 4.13.2 | Mixin 与 MixinGradle 为 MIT，JUnit 为 EPL-1.0。测试源集排除于发行包之外 |

账号库的依赖版本由 `gradle/account-deps.gradle` 固定。首次使用账号库时，SecureLogin 将内嵌 JAR 释放到 Java 临时目录，使用独立类加载器读取。其他模组可以自行选择这些库的版本。Python 扫码、测试转发器和 KeePassXC 兼容性检查仅用于开发测试。[二维码上游](https://github.com/nayuki/QR-Code-generator/tree/v1.8.0/java) · [Xerial](https://github.com/xerial/sqlite-jdbc) · [Bouncy Castle](https://www.bouncycastle.org/about/license/)
