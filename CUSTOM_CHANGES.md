# 定制版使用与构建说明

## 安装

在 GitHub 的 Actions 中选择「构建定制 APK」。工作流随 `work` 分支的推送运行，也支持手动触发。GitHub 需要默认分支中包含该工作流，才会显示手动运行按钮。

打开成功的运行记录，在 Artifacts 中下载 `CMFA-universal`，解压后安装 APK。需要更小的包时下载 `CMFA-by-ABI`，大部分新手机使用 `arm64-v8a`。这是 Alpha 调试签名包，未使用发布密钥。不同运行环境生成的签名可能不同，无法覆盖安装时先备份配置，再考虑卸载旧版。

## 首页

- 将订阅链接或包含 `proxies` 或 `proxy-providers` 的 Clash YAML 复制到剪贴板，点击「剪贴板导入」并确认。应用只在点击后读取文本，调用原有配置管理器下载、校验并保存。成功后在「配置」中选择启用。
- 底部卡片用于连接和断开。服务正在加载配置时显示「连接中」。首页可见时每秒通过原有 IPC 读取累计流量，按单调时钟计算上传和下载速度。原生计数器会舍入，低速下可能显示短时零值或跳变。离开首页后停止采样，通知服务维持原有逻辑。
- 点击当前组可更换展示的代理组。默认取内核返回的首组，支持手动选择的组可以直接切换节点。规则模式可能按目标选择不同节点，卡片展示所选组的配置路径，不能代表每一条连接。没有节点地址、延迟或链路数据时会标明未知或待测。
- 自动探测在连接就绪或切换后等待 800 毫秒，点击「刷新出口」立即重查。按会话覆写、持久覆写、活动配置的优先级逐字段合并，优先使用混合端口，其次使用 HTTP、SOCKS 端口。只连接本机 127.0.0.1 的代理端口，无有效端口时停止探测。不使用系统直连兜底。启用代理认证时探测可能失败。
- 探测会向 Cloudflare、IP.SB 和 IPinfo 请求网络信息，每个接口最多 5 秒。Cloudflare 不返回 ASN，程序会尝试取得更完整的记录。不同地址的数据不会拼接。自检还使用 IP.SB 的单栈接口。查询服务会看到相应请求的出口地址。分流规则仍可能让内核自行直连这些目标，建议在全局代理模式下复核。

## 防泄露

打开「防泄露与自检」，开启 DNS 劫持、IPv6 拦截和禁止主动绕过 VPN，重连后生效。拦截 IPv6 对应关闭原有 `allowIpv6`。DNS 加密需在原配置或覆写中配置 DoH 或 DoT，检查引导解析、备用服务器和策略，关闭追加系统 DNS，并启用 Fake-IP。应用不会擅自替换用户的解析服务。

「一键防泄露自检」核验出口地址、地区及自治系统，结合本机隧道地址判断 IPv6 是否受限，并核对本地 DNS 配置。隧道设备未配置 IPv6 时，远端代理自身仍可能访问 IPv6。配置核查不等同于抓包，出口地区和 ASN 一致也不能证明所有应用都没有泄露。请在浏览器中验证 WebRTC 和浏览器 DNS。

系统断网保护需要在系统 VPN 设置中手动开启「始终开启 VPN」和「阻止未通过 VPN 的连接」。异常通知需要通知权限，依据服务停止、主动停止请求和服务进程重建广播判定。系统强行终止进程且没有广播时，告警可能延迟或无法送达。

## 工程范围

- 新增逻辑和测试位于 `app/src/main/java/com/github/kr328/clash/enhanced/` 和对应的 `app/src/test/` 包。界面采用 `design` 模块的 XML、DataBinding 和 Canvas。新增文案放在 `design/src/main/res/values/strings.xml` 和 `values-zh-rCN/strings.xml`。
- 保持现有 Android、Kotlin 和 Gradle 版本。应用新增 OkHttp 4.12.0、SnakeYAML 2.3，复用现有 Kotlin 序列化库。SnakeYAML 仅以安全构造器读取链路和防护元数据，订阅导入仍由原有内核校验。测试使用 JUnit 4.13.2 和与项目协程版本一致的虚拟时间测试库。
- 不修改 `core/`、`service/` 或原有工作流。独立工作流位于 `.github/workflows/build-custom-apk.yml`。

## 本地复现

使用 JDK 21、Android SDK 35、构建工具 35.0.0、NDK 29.0.14206865、CMake 3.22.1，以及已应用仓库补丁的 MetaCubeX Go 1.26。具体准备步骤见工作流。首次构建需要联网获取依赖和地理数据。

```sh
git submodule update --init --recursive
./gradlew test
./gradlew :app:assembleAlphaDebug
```

APK 输出目录为 `app/build/outputs/apk/alpha/debug/`。各构建变体的单元测试报告位于 `app/build/reports/tests/`。

## 本次云端验证记录

- 实际执行 `./gradlew test` 及 `./gradlew test :app:assembleAlphaDebug`，均成功。为控制本机资源使用，构建时增加了 `--max-workers=1 -Pkotlin.compiler.execution.strategy=in-process`。原生库先按架构用项目 Gradle 任务预编译，最终打包时 Gradle 判定为最新。
- Alpha Debug、Alpha Release、Meta Debug、Meta Release 各 14 项 JUnit 测试，合计执行 56 次，失败、错误和跳过均为 0。仓库原有模块中没有可执行的其他单元测试。回环测试核对了 HTTP CONNECT 请求和 SOCKS5 握手，接口容灾与防抖使用可控响应及虚拟时间。
- 两套资源目录中新增的 110 条文案一致，资源引用和格式占位符已检查。构建保留了原有 API 弃用、部分旧翻译缺少默认值和本机未装 Platform-Tools 等警告。
- 已逐包核验 ZIP 完整性、对应架构的两份原生库、四个地理数据文件和 APK 签名。通用包使用 v1 和 v2 签名，验签工具提示部分 META-INF 元数据不受 v1 保护。包名为 `com.github.metacubex.clash.alpha`，版本为 `2.11.39.Alpha.debug`。
- 未在真机上验证系统 VPN 权限、通知、实际分流、浏览器 WebRTC 或公网出口。GitHub Actions 已完成本地配置，未推送，也未触发远端构建。

### 本次 APK 的 SHA-256

以下数值只对应本次构建，重新编译后会变化。

```text
32d6d5d859bccae285981fa519f50885d908631817d7febdcde4076382a97780  cmfa-2.11.39-alpha-universal-debug.apk
da6f01806c9bbeb2660a6a1d85d4c504e072f7bd928d010727330899d5af0a1c  cmfa-2.11.39-alpha-armeabi-v7a-debug.apk
6fc53fafa7219fe13e4ba25ec340da9303547385db9005e09eebe9ae60a37395  cmfa-2.11.39-alpha-x86_64-debug.apk
63e60982f301bb50f2742c86a06bd246b33600e277fa1b5c5a2feed4b7e1b52c  cmfa-2.11.39-alpha-x86-debug.apk
3a2d6b96b091d1a894ba166bf236cd5157668f2f7ee553f097c8c925e484b5d3  cmfa-2.11.39-alpha-arm64-v8a-debug.apk
```
