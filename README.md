# 掌上 FTP（PocketFTP）

Android 上的局域网 FTP 服务端：手机开 FTP，同一 Wi-Fi 下的电脑、平板、电视盒子可直接读写手机目录，无需装客户端。

- 包名：`net.inull.pocketftp`
- 版本：`0.4.0.0`（versionCode 3）
- minSdk 31（Android 12），targetSdk / compileSdk 37，Java 11
- 许可：BSD-3-Clause

## 截图

| 服务运行中 | 服务未启动 |
| --- | --- |
| <img src="docs/screenshots/01-running.jpg" width="300" alt="服务运行中"> | <img src="docs/screenshots/02-stopped.jpg" width="300" alt="服务未启动"> |

## 特点

- **按操作细分的权限**：上传、下载、重命名、删除、新建目录分别开关；只读模式下写命令在命令层直接回 550，不依赖客户端自觉。
- **后台保活**：`specialUse` 前台服务 + `PARTIAL_WAKE_LOCK` + `WifiLock`，`START_STICKY`、`onTaskRemoved` 自拉起。
- **保持亮屏**：仅服务运行时生效，防止息屏断连（无法点亮已黑屏）。
- **网络绑定**：多网卡下拉直接选访问地址，启动后只监听选中网卡的 IP。
- **匿名 + 单用户**：匿名为可选开关，权限全局共用。
- **传输可视化**：通知栏与主界面状态行显示“在线 N 人”，上传/下载时带文件名；由 `TransferMonitor`（Ftplet）统计，文件名只取最后一段，不暴露完整路径。
- **启动前端口预检**：端口被占用时直接提示“端口 X 已被占用，请换一个端口或先停止占用它的应用”，不会先进入 STARTING 再失败。

## 架构

Kotlin + AppCompat + Material3，Views 方案（非 Compose）。服务端核心为 [Apache FtpServer](https://mina.apache.org/ftpserver-project/) 1.2.1 + MINA 传输层，`FtpServerFactory` 编程式装配、不读 XML，参数全部来自界面。

| 组件 | 职责 |
| --- | --- |
| `MainActivity` | 薄 UI：控件绑定、渲染与点击分发；配置交给 `ConfigStore`，网络枚举 `NetworkPicker`，校验 `ConfigValidator`，对话框 `Dialogs` |
| `FtpService` | `specialUse` 前台服务，持 WakeLock / WifiLock 保活，通知栏可停止 |
| `FtpServerManager` | 进程内状态机 STOPPED / STARTING / RUNNING / STOPPING / ERROR；`Snapshot` 携带 `clients` / `transferName` / `transferUploading` |
| `TransferMonitor` | `DefaultFtplet` 钩子：统计在线连接数与当前上传/下载文件名 |
| `PortGuard` | 启动前 `bind` 探测端口占用（`reuseAddress=true`，只挡“有人在监听”） |

外围：`FtpServerBuilder` 装配服务，`ConfigStore` 是 `ftp_server` 的唯一读写入口，`FtpConfig` / `FtpPermissions` 负责配置模型与权限派生，`SimpleUserManager` 管账号（单用户 + 可选匿名），`AndroidFileSystem` 复用 `NativeFileSystemFactory` 做越界防护，`PermissionedCommandFactory` 按权限拦截写命令并返回 550。

## 怎么用

**配置**：在 App 里选网络，填端口、最大连接数、欢迎语、根目录、用户名密码，设匿名开关，在权限对话框勾选上传 / 下载 / 重命名 / 删除 / 新建目录，然后点“启动服务”。

**连接**：界面显示 `ftp://手机IP:2121`，电脑用 FileZilla 或资源管理器连接即可；有人连上后状态行变为“运行中 · 在线 N 人”，上传/下载时通知栏会带上文件名。端口默认 2121，客户端必须显式指定；首次安装默认匿名只读，要写入需手动取消只读；根目录选 `/sdcard` 需授予“所有文件访问权限”。

**场景**：免数据线在电脑与手机间互传照片文档；给电视盒子挂载播放，不必先拷 U 盘；临时分享文件给同网同事，不走微信或网盘；平板借此访问手机目录，近似外挂存储。

**保活**：前台通知 + WakeLock + Wi-Fi 锁；未忽略电池优化时，启动会先弹守卫。红米 HyperOS 需在手机管家把省电策略设为“无限制”并允许自启动，否则息屏后会被 Greeze 冻结。“保持亮屏”仅在服务运行时生效，且只能让屏幕不熄，无法点亮已黑屏。

**联调**：被动数据段 50000-50100，用 `adb forward` 必须整段转发，否则偶发数据连接失败；Windows curl 记得加 `--noproxy "*"`。

## 构建

```powershell
$env:JAVA_HOME='D:\java\jvm\open_jdk\jdk-25.0.4.1+1'
cd D:\workspaces\android\FtpServer\alpha1
.\gradlew.bat assembleDebug
```

产物 `app/build/outputs/apk/debug/PocketFTP-<versionName>-debug.apk`。单元测试：`.\gradlew.bat testDebugUnitTest`（20 个，覆盖配置校验、网络枚举、权限派生、端口预检）。release 产物默认 unsigned，需自行 `apksigner sign --ks <keystore>`（发布页附件已用自签名证书签名）；同一包名升级必须使用同一证书，否则 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。

## 下载

从仓库的 Releases 页面下载签名 APK（附 SHA-256），或自行构建。签名密钥不随仓库分发。

## 许可证

本项目基于 [BSD 3-Clause](LICENSE) 发布。服务端依赖 Apache FtpServer 与 MINA（Apache-2.0），其余依赖与许可全文见应用内“开源许可”。

## 已知限制

- 未实现：TLS/FTPS、每用户独立根目录、限速、开机自启、PASV 段/空闲超时的可视化配置。
- 需要“所有文件访问权限”才能读写任意目录，这是 Android 11+ 的限制。
- 端口预检只挡“有人正在监听”，不挡 TIME_WAIT 残留；刚停止就重启一般不会误报。


