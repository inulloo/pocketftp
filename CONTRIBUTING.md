# 参与贡献

感谢关注掌上 FTP（PocketFTP）。提交前请先读一遍本文件。

## 开发环境

- JDK 25（构建用）：`D:\java\jvm\open_jdk\jdk-25.0.4.1+1`
- Android SDK：`D:\java\android\sdk`（`local.properties` 指向这里）
- minSdk 31 / targetSdk 37 / compileSdk 37

```powershell
$env:JAVA_HOME='D:\java\jvm\open_jdk\jdk-25.0.4.1+1'
.\gradlew.bat assembleDebug
```

## 提交前自查

1. `.\gradlew.bat assembleDebug` 能通过；
2. 改动涉及权限、保活、网络绑定的，请在真机上验证一次（模拟器不覆盖厂商后台策略）；
3. **不要把签名密钥、`local.properties`、`*.apk` 提交进来**，`.gitignore` 已覆盖，提 PR 前请 `git status` 复查；
4. 提交信息用一句话说清“改了什么、为什么”。

## 代码约定

- Kotlin + Views（非 Compose），UI 文案走 `strings.xml`；
- 服务端参数一律通过 `FtpConfig` 传递，不要硬编码端口、路径、账号；
- 新增权限拦截必须在 `PermissionedCommandFactory` 里按命令细粒度实现，拒绝时回 550 并带原因；
- 涉及文档层面的结论（构建方式、依赖、已知问题）请同步 `README.md` 或 `AGENTS.md`。

## 提交什么最有价值

- 真机兼容性反馈（尤其厂商 ROM 的后台限制），请附机型、系统版本、复现步骤；
- Bug 报告请附 `adb logcat` 相关片段与连接方式（直连还是 `adb forward`）；
- 功能建议请先开 Issue 讨论，避免大改动白做。

## 许可

提交即表示同意以 [BSD 3-Clause](LICENSE) 授权你的贡献。
