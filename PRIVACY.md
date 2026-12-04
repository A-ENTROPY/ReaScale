# ReaScale 隐私政策 / Privacy Policy

最后更新：2026-12-05

## 中文

### 一句话
**ReaScale 完全离线运行。它没有网络权限，无法上传任何数据。**

### 我们处理什么
- **你主动选择的图片**：通过系统相册选择器（Photo Picker）或系统文件选择器（SAF）授权的图片。
- **处理结果**：AI 放大后的图片，写入你设备的相册目录（MediaStore）或你指定的输出目录。

### 数据在哪里处理
**全部在你的设备本地完成。** 推理使用内置的 ncnn / ONNX 引擎与随应用打包的模型文件，不依赖任何服务器。

### 我们是否上传数据
**否。** 本应用的 Android 清单（AndroidManifest.xml）中**不包含 `INTERNET` 权限**，这在系统层面保证了应用无法建立网络连接。你可以自行用任意 APK 分析工具核验这一点。

### 我们收集哪些信息
**不收集任何个人信息。** 没有账号、没有登录、没有崩溃上报、没有行为统计、没有广告 SDK。

### 权限说明
| 权限 | 用途 | 是否必需 |
|---|---|---|
| `READ_MEDIA_IMAGES` / `READ_EXTERNAL_STORAGE` | 读取你选择用于放大的图片（部分设备/旧版本系统） | 仅在批量扫描目录时使用 |
| `POST_NOTIFICATIONS` | 批量处理时显示进度与完成通知 | 可选，拒绝不影响处理 |
| `FOREGROUND_SERVICE*` | 批量处理期间保持任务在后台运行 | 处理时使用 |

### 日志
应用会在本地保存运行日志（用于你主动导出反馈问题时排查），**仅在设备内**，不会上传。你可在设置页清除。

### 数据删除
- 处理结果保存在你的相册/输出目录，由你自己管理、删除。
- 卸载应用即删除应用内全部本地数据（包括队列记录与日志）。

### 联系方式
如对隐私有任何疑问，请通过仓库 Issues 反馈：
https://github.com/A-ENTROPY/ReaScale/issues

---

## English

### Summary
**ReaScale runs entirely offline. It has no network permission and cannot upload any data.**

### What we process
- Images you explicitly pick via the system Photo Picker or system file picker (SAF).
- The upscaled output, saved to your device's gallery (MediaStore) or your chosen output folder.

### Where processing happens
**Entirely on your device.** Inference uses bundled ncnn / ONNX engines and model files. No server is involved.

### Do we upload anything
**No.** The app's `AndroidManifest.xml` does **not** declare the `INTERNET` permission, which prevents the app from opening any network connection at the OS level. You can verify this with any APK inspection tool.

### What we collect
**Nothing.** No accounts, no sign-in, no crash reporting, no analytics, no advertising SDKs.

### Permissions
| Permission | Purpose | Required |
|---|---|---|
| `READ_MEDIA_IMAGES` / `READ_EXTERNAL_STORAGE` | Read images you select (legacy/partial devices) | Only for folder batch scanning |
| `POST_NOTIFICATIONS` | Show batch progress/completion notifications | Optional |
| `FOREGROUND_SERVICE*` | Keep batch processing alive in background | While processing |

### Logs
Runtime logs are stored **locally on your device only** (to help you export diagnostics when reporting an issue). They are never uploaded. You can clear them in Settings.

### Data deletion
- Outputs live in your gallery/output folder and are yours to manage.
- Uninstalling the app deletes all app-local data (queue records and logs).

### Contact
https://github.com/A-ENTROPY/ReaScale/issues

---

<!-- 维护提示（不对外展示时请删除本段注释）
若后续接入崩溃上报（Crashlytics/Sentry 等），本政策必须同步更新：
- Data safety 表单需从 "No data collected" 改为声明 Crash logs / Device identifiers
- 需说明可在设置中关闭
-->
