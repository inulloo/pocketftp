# 掌上 FTP（PocketFTP）

Android 上的局域网 FTP 工具：手机一键开 FTP，同一 Wi-Fi 下的电脑、平板、电视盒子可直接读写手机目录；内置 FTP / SFTP 客户端，手机也能连别的服务器。中文 / English 双语界面。

- 包名：`net.inull.pocketftp`
- 版本：`0.6.5.4`（versionCode 6）
- minSdk 31（Android 12），targetSdk / compileSdk 37，Java 11
- 许可：BSD-3-Clause

## 截图

> 实机截图（M2002J9E，Android 16）。顶部两页签（FTP 服务端 / FTP 客户端）+ 底部可折叠日志面板；01–06 摄于 0.6.2.8，07–09 摄于 0.6.5.3（客户端双栏）。

| 服务运行中 | 服务未启动 |
| --- | --- |
| <img src="docs/screenshots/01-running.jpg" width="300" alt="服务运行中"> | <img src="docs/screenshots/02-stopped.jpg" width="300" alt="服务未启动"> |
| **客户端 · 我的站点**（FTP / SFTP 站点，私钥认证） | **编辑站点**（主机与端口同行；SFTP + 私钥；已保存私钥 (文件名)） |
| <img src="docs/screenshots/03-client-sites.jpg" width="300" alt="站点列表"> | <img src="docs/screenshots/04-site-edit.jpg" width="300" alt="编辑站点"> |
| **SFTP 已连接**（root + 私钥，TOFU 写入 known_hosts，日志逐条可查） | **English UI**（右上角 ⋮ → Language 即时切换，Tab 与语言保持） |
| <img src="docs/screenshots/05-sftp-browser.jpg" width="300" alt="SFTP 已连接"> | <img src="docs/screenshots/06-english.jpg" width="300" alt="English UI"> |
| **客户端 · 双栏文件管理**（0.6.5.3：上=远端 SFTP `/usr/local/share/myapp`，下=本地 `DCIM/Screenshots`，两侧均可 ⋮ / 刷新 / 排序） | **本地栏 ⋮ 菜单**（上传 / 重命名 / 删除；目录为 重命名 / 删除） |
| --- | --- |
| <img src="docs/screenshots/07-client-dualpane.jpg" width="300" alt="客户端双栏文件管理"> | <img src="docs/screenshots/08-local-menu.jpg" width="300" alt="本地栏菜单"> |
| **传输前同名检查**（本地已有同名文件 → 覆盖确认，点取消则目标不动） | |
| <img src="docs/screenshots/09-overwrite-confirm.jpg" width="300" alt="覆盖确认"> | |

## 特点

**服务端**
- **按操作细分的权限**：上传、下载、重命名、删除、新建目录分别开关；只读模式下写命令在命令层直接回 550，不依赖客户端自觉。
- **网络下拉（IPv4 / IPv6）**：列出各网卡 IPv4 地址和可路由的 IPv6 地址（全球单播 `2000::/3`、唯一本地 `fc00::/7`；`fe80::` 链路本地、回环、组播、IPv4 映射地址不入列）。IPv6 显示为 `ftp://[240e:…]:2121（移动数据 · IPv6）`，默认优先 Wi‑Fi 的 IPv4；**不提供 `0.0.0.0` / 全部网卡通配项**，只能选具体网卡地址。
- **后台保活**：`specialUse` 前台服务 + `PARTIAL_WAKE_LOCK` + `WifiLock`，`START_STICKY`、`onTaskRemoved` 自拉起；可选「保持亮屏」（仅服务运行时生效）。
- **网络绑定**：多网卡下拉直接选访问地址（Wi‑Fi 优先，其余归移动数据），启动后只监听选中网卡的 IP；端口与下拉同一行。
- **匿名 + 单用户**：匿名是可选开关，权限全局共用，重启服务生效。
- **传输可视化**：状态行与通知显示「在线 N 人」，上传/下载时带文件名（只取文件名，不暴露完整路径）。
- **启动前端口预检**：端口被占用直接提示，不再先进入 STARTING 再失败。

**客户端**
- **站点列表**：名称、主机、端口（与主机同一行）、用户名、备注；支持 **FTP（明文）与 SFTP**（口令或私钥认证），密码 / 私钥经 Android Keystore AES-GCM 加密保存，SFTP 主机密钥采用 TOFU 记录。
- **连接即用（双栏文件管理）**：点站点即连后进入 **上=远端 / 下=本地** 双栏：远端栏可进入 / 上级、排序、新建目录、重命名、删除（条目右侧 ⋮）；本地栏默认在应用专属目录，点「更换」可选任意可读目录并记住选择（`app_prefs.client_local_dir`），可逐级浏览、刷新、排序；本地条目右侧也有 ⋮ 菜单：上传（仅文件，走上传确认框）/ 重命名（同目录内改名，校验非法名称与同名）/ 删除（文件直接删，目录提示「连同其中全部内容一起删除」后递归删除），勾选模式下隐藏。
- **默认远程路径 + 复制路径**：站点编辑弹窗新增「默认远程路径」输入框（可直接输入或粘贴，留空/相对路径会规范化为 `/xxx`，非法/不存在的路径连接后回退到 `/` 并给出 toast 与日志告警）；连接成功即进入该目录，随后「上级 / 刷新 / 传输」都以它为基准。远端或本地栏的**目录**条目右侧 ⋮ 菜单里有「复制路径」，点击把该目录的完整路径写入系统剪贴板并 toast 确认（如 `/usr/bin`、`/storage/emulated/0/Movies/.thumbnails`）；文件条目的菜单保持不变（远端：下载/重命名/删除；本地：上传/重命名/删除），不出现「复制路径」。
- **显式确认 + 多选批量传输**：单击文件先弹确认框（下载会列出本地目标路径，上传会列出文件名与当前远端目录；真正是否覆盖由随后的同名检查决定）；长按任一条目进入勾选模式，底部出现「已选 N 项 / 取消 / 下载 N 项 / 上传 N 项」操作条，可分别勾选远端与本地后批量下载到本地当前目录或批量上传到远端当前目录；仍保留「系统选择」用系统文件选择器多选上传。
- **传输前同名检查（文件与文件夹都要确认覆盖）**：`TransferConflicts`（纯 JVM 逻辑，`TransferConflictsTest` 7 个用例）把待传文件名与目标侧列表比对——下载读本地目标目录的 `listFiles()`，上传 / 系统选择器上传读 IO 线程里 `engine.list(currentPath)` 的实时远端列表（取不到列表则取消传输并报错，绝不跳过检查）。目标位置已有**同名文件或同名文件夹**时，在上传/下载确认之后再弹「覆盖确认」，逐项标注「本地/远端已有同名文件（文件夹）」；点「覆盖」才继续，点「取消」整批不传、目标不动；无同名项时不多弹一步。确认覆盖后：本地同名文件直接重写、同名文件夹递归删除（`deleteLocalTree`）后写入；远端同名文件由 FTP `STOR` / SFTP `put` 覆盖，同名文件夹先递归删除（`deleteRemoteTree`：`list` → 子项 `delete` → 空目录 `delete`）再上传同名文件。写文件前还会再核一次目标（`prepareRemoteUploadTarget` / `startDownload` 的 `overwrite` 参数）：未确认却发现同名项（扫描后并发变化）直接拒绝并记为该文件失败；删除失败同样报错不写入。
- **双端一体**：顶部 `FTP 服务端 / FTP 客户端` 两页签，底部常驻 **FTP 日志**（全部 / SERVER / CLIENT 筛选、复制、清空、折叠），服务端与客户端事件集中可见，密码打码。
- **顶部标题栏**：两页签上方是一条标题栏，左侧放标题图（图形标记 + 「掌上 FTP」字标 + `SERVER · CLIENT`），右侧仍是 `⋮` 菜单。标题图 1080×180 透明 PNG（版式按 720×120 逻辑坐标等比放大 1.5 倍绘制），显示高度 48dp（`adjustViewBounds`，实际约 288×48dp），随系统深浅色自动切换：`res/drawable-nodpi/title_banner.png`（亮色版）/ `res/drawable-night-nodpi/title_banner.png`（暗色版，浅色字 + 提亮描边）；素材源文件与生成脚本在 `icons/title-light.png`、`icons/title-dark.png`、`make-title-images.ps1`。标题图是位图字标，中英文界面下都显示「掌上 FTP」。
- **其它**：右上角 `⋮` 菜单提供「关于」（版本、开发者、GitHub、开源许可）与 `Language（语言）`（简体中文 / English，应用内切换）；切换语言后停留在原页签。

## 架构

Kotlin + AppCompat + Material3，Views 方案（非 Compose）。服务端核心为 [Apache FtpServer](https://mina.apache.org/ftpserver-project/) 1.2.1 + MINA 传输层，`FtpServerFactory` 编程式装配，参数全部来自界面。

| 组件 | 职责 |
| --- | --- |
| `MainActivity` | 薄 UI：页签、控件绑定、渲染与点击分发；配置交给 `ConfigStore`，网络枚举 `NetworkPicker`，校验 `ConfigValidator`，对话框 `Dialogs` |
| `ConfigStore` / `FtpConfig` / `FtpPermissions` | `ftp_server` 唯一读写入口、配置模型、权限派生 |
| `FtpService` / `FtpServerManager` / `FtpServerBuilder` | 前台服务与保活锁、进程内状态机与 `Snapshot`、装配 `FtpServer` |
| `TransferMonitor` / `PortGuard` | Ftplet 统计在线人数与当前传输；启动前端口占用探测 |
| `SimpleUserManager` / `AndroidFileSystem` / `PermissionedCommandFactory` / `WelcomeMessageResource` | 单用户+匿名、路径越界防护与真实 IO、命令级权限拦截、220 欢迎语 |
| `FtpLog` / `ServerLogBridge` / `LogPanel` | 进程内日志环形缓冲（500 条）与打码、服务端事件桥接、底部日志面板 |
| `ClientTab` / `LocalBrowser` / `FtpClientEngine` / `CommonsNetFtpClient` / `SftpClientEngine` | 客户端面板（站点列表 / 双栏文件管理 / 勾选与确认传输）、本地目录浏览/重命名/删除纯 JVM 逻辑、引擎接口、FTP（Commons Net）与 SFTP（JSch + BouncyCastle）实现 |
| `TransferConflicts` | 传输前同名检查（目标侧已有同名文件/文件夹 → 冲突列表），纯 JVM 逻辑 |
| `Site` / `SiteStore` / `SecretCrypto` | 站点模型与校验、`sites.dat` 元数据、Keystore 加密的 `secrets/` |

## 怎么用

**服务端**：选网络，填端口（默认 2121）、最大连接数、欢迎语、根目录、用户名密码，设匿名开关，在权限对话框勾选各项权限，点「启动服务」。界面显示的 `ftp://手机IP:2121` 即访问地址，电脑用 FileZilla 或资源管理器连接即可。首次安装默认匿名只读，要写入需取消只读；根目录选 `/sdcard` 需授予「所有文件访问权限」。

**IPv6**：有可路由 IPv6 的机器下拉里会多出 `ftp://[240e:…]:2121（移动数据 · IPv6）` 等选项，选中即只监听该 IPv6 地址（`ss` 显示 `[240e:…]:2121`）；不提供通配监听。从电脑走 IPv6 需要手机有全球 IPv6 地址且网络放行入站；IPv6 下被动模式由客户端用 EPSV（FileZilla 默认会，PASV 回复只带 IPv4 地址）。

**保活**：前台通知 + WakeLock + Wi-Fi 锁；未忽略电池优化时启动会先弹守卫。红米 HyperOS 还需在手机管家把省电策略设为「无限制」并允许自启动，否则息屏后会被 Greeze 冻结。「保持亮屏」只能让屏幕不熄，无法点亮已黑屏。

**Android 17+（API 37）本地网络权限**：在 Android 17 设备（如红米 24090RA29C，API 37）上，本应用 targetSdk 37 受 Local Network Protection 约束，访问局域网（包括监听端口接收外部连接、连接局域网内的 FTP/SFTP）需要运行时权限 `ACCESS_LOCAL_NETWORK`（系统弹窗「允许此应用访问本地网络设备?」）。本应用启动服务或切到客户端时会申请；选「始终允许」后电脑即可正常连接（已在红米上实测：授权后 PC 连 2121 返回 `220 Service ready for new user.`，匿名 `LIST` 成功）。若未授权，只有手机本机自连正常，外部一律超时。旧版本（0.6.5.3 及之前）因未声明该权限，在红米上表现为入站全部超时；在 Android 16 及以下（如 M2002J9E）无此限制。

**客户端**：切到「FTP 客户端」→「新建」填站点（FTP 或 SFTP）→ 点站点连接，首次可能提示输入密码。下载文件保存在应用专属 Download 目录。

## 构建

```powershell
$env:JAVA_HOME='D:\java\jvm\open_jdk\jdk-25.0.4.1+1'
cd D:\workspaces\android\FtpServer\alpha1
.\gradlew.bat assembleDebug
.\gradlew.bat testDebugUnitTest   # 28 个单元测试
```

产物 `app/build/outputs/apk/debug/PocketFTP-<versionName>-debug.apk`；release 为 `app/build/outputs/apk/release/PocketFTP-<versionName>-release.apk`，默认 unsigned，需自行 `apksigner sign --ks <keystore>`。同一包名升级必须使用同一证书。若本机 Gradle 代理失效，先 `gradlew --stop`，再加 `JAVA_TOOL_OPTIONS="-Dhttp.nonProxyHosts=* -Dhttps.nonProxyHosts=*"`。

## 下载

从仓库 Releases 页面下载签名 APK（附 SHA-256），或自行构建。签名密钥不随仓库分发。

## 应用图标

当前图标为 [google icons/1.png](..\google%20icons\1.png)（深海军蓝圆角底 + 青色文件夹 + 橙色服务器/文件夹 + 青/橙双箭头）。
由 `..\icons\make-appicon-google1.ps1` 生成：自适应图标背景 `ic_launcher_background.png` 为边缘采样纯色 `#203E5D`、前景 `ic_launcher_foreground.png` 为整图缩至 72/108 安全区（0.667，透明圆角露背景）；传统 `ic_launcher.png` / `ic_launcher_round.png` 覆盖 mdpi–xxxhdpi 五档。预览见 `..\icons\google1-ic-preview-512.png`、`google1-contact.png`。上一版 20 号图与 `make-appicon-20.ps1` 保留，可随时回滚。
## 许可证

本项目基于 [BSD 3-Clause](LICENSE) 发布。依赖：Apache FtpServer / MINA / Commons Net（Apache-2.0）、SLF4J（MIT）、JSch（Revised BSD，含 jzlib Revised BSD、jBCrypt ISC）、BouncyCastle（Bouncy Castle Licence）、AndroidX / Material（Apache-2.0）；完整清单与许可链接见应用内「关于 → 开源许可」。

## 已知限制

- 服务端未实现：FTPS/TLS、每用户独立根目录、限速、开机自启、PASV 段 / 空闲超时的可视化配置。
- 客户端 SFTP：私钥认证已在真机验证（root + OpenSSH 私钥连接 RP4b，列目录 20 项，主机公钥 TOFU 写入 `files/known_hosts`）；连接失败原因同时写入底部 FTP 日志。私钥**带口令**时的输入框尚未提供（无口令私钥可用）。保存私钥时会把**私钥文件名**记入站点（`sites.dat` 第 13 列 `keyName`；第 14 列为 `defaultPath`），编辑该站点时显示「已保存私钥 (文件名)」；此前保存的旧站点没有文件名记录，显示「已保存私钥」，重新选择一次私钥文件后即可显示文件名。
- 需「所有文件访问权限」才能读写任意目录（Android 11+ 限制）。
- 端口预检只挡「有人正在监听」，不挡 TIME_WAIT 残留。


