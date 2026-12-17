# Yuki Vault

把你在 X、抖音、B 站上看到的视频和动图，保存到自己的手机里。

Android 应用，支持手机与平板。粘贴一条链接，选好要保存的内容，就能得到 MP4 视频或可循环播放的 GIF 动图。

---

## 功能

### 保存链接里的视频与动图

粘贴一条作品链接，或从其他应用的分享面板直接分享过来，应用会列出这条作品里的所有媒体，你挑一个保存即可。

- **X（Twitter）**：视频、动图、多图帖子、引用帖都能识别。
- **抖音**：视频与图集。
- **B 站**：视频（未登录状态下最高 720P）。

### 导出格式

- **MP4**：原样保存，画质不损失。
- **GIF**：可循环播放的动图。会自动控制体积，超过你设定的大小上限时先尝试压缩，仍超出则由你决定继续压缩、只保留 MP4 还是取消。

### 本机视频转 GIF

手机里已有的视频，也可以直接导入转成 GIF。

### 保存记录

所有保存过的内容都有记录，可以随时查看、删除单个文件，或清空记录。清空记录后文件仍留在相册里，不会误删。

### 直链保存

如果某条帖子已经无法访问，但你在浏览器里还能看到其中的媒体，可以把媒体文件地址直接交给应用保存。应用只接受 X 官方媒体域名下的 MP4 地址，不做通用下载器。

---

## 使用要求

**只保存你有权保存的内容。** 应用在保存前会要求你确认：这条内容是你自己的发布、已获得作者授权，或作者公开允许下载。

应用不提供以下能力：

- 绕过私密账号、付费内容、会员专享或任何访问控制
- 批量抓取账号的全部内容
- 去除作者署名

---

## 安装

从 [Releases](../../releases) 页面下载 `YukiVault-Android-v<版本号>.apk`。

把 APK 传到手机后点击安装。首次安装需要在系统设置里允许「安装未知来源应用」。

需要 Android 10 及以上系统。保存的内容可以在相册的 `Pictures/Yuki Vault` 与 `Movies/Yuki Vault` 目录找到。

---

## 版本与更新

项目遵循[语义化版本](https://semver.org/lang/zh-CN/)：

- **主版本**（如 2.0.0）：不兼容的改动
- **次版本**（如 1.1.0）：新增功能
- **修订号**（如 1.0.1）：缺陷修复

安装包可以覆盖升级，无需卸载。**升级必须使用同一份签名密钥**，密钥说明见[发布](#发布)一节。

每次更新的具体内容见 [CHANGELOG.md](CHANGELOG.md)。

---

## 开发

### 目录结构

```
app/                    Flutter 应用
  lib/ui/               界面
  lib/engine/           与 Android 原生引擎的桥接
  android/app/src/      Android 原生引擎（Kotlin）
scripts/                版本管理等工具脚本
```

### 环境准备

需要 Flutter 3.50.3 / Dart 3.14.3、JDK 21 与 Android SDK 36。

```bash
cd app
flutter pub get
```

### 日常检查

```bash
# Flutter 静态分析与测试
cd app
flutter analyze
flutter test

# Android 原生引擎单元测试
cd app/android
./gradlew :app:testDebugUnitTest
```

### 构建

```bash
cd app
flutter build apk --release        # 产物：build/app/outputs/flutter-apk/app-release.apk
```

### 发布

1. 更新版本号并填写变更说明：

   ```bash
   python scripts/bump_version.py patch    # 或 minor / major
   ```

   脚本会同步更新 `app/pubspec.yaml`、`app/lib/app_info.dart`，并在 `CHANGELOG.md` 顶部插入新版本小节。

2. 提交改动并推送标签：

   ```bash
   git commit -am "release: v1.0.1"
   git tag v1.0.1
   git push origin main --tags
   ```

3. GitHub Actions 会自动构建安装包并创建 Release。

**签名密钥**：`app/android/yuki-vault-release.p12` 与 `app/android/key.properties` 不在版本库里。密钥丢失后，已安装的应用无法覆盖升级，只能卸载重装，请务必另外备份。

要在 GitHub Actions 里产出正式签名的安装包，需要在仓库的 Secrets 中配置：

| Secret 名称 | 内容 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | 密钥文件的 base64 编码 |
| `ANDROID_KEY_ALIAS` | 密钥别名 |
| `ANDROID_STORE_PASSWORD` | 密钥库密码 |
| `ANDROID_KEY_PASSWORD` | 密钥密码 |

未配置时工作流会构建出调试签名的包，仅供内测。

---

## 已知限制

- 尚未在真机上完成全部功能的验证。
- B 站未登录状态下最高只能获取 720P。
- 不支持 HLS（`.m3u8`）分段流的合并下载。
- 抖音作品保存后带有作者署名，平台本身不提供去除署名的方式。
- 相册保存需要 Android 10 及以上系统。

---

## 许可

对外分发前需要落实第三方依赖的许可与构建清单。
