<div align="center">

简体中文 | [繁體中文](README.zh-TW.md) | [English](README.en.md)

<img src="app/assets/icon/yuki_vault_icon_master.png" alt="Yuki Vault" width="88" height="88" />

# Yuki Vault

**把 X、抖音、B 站上看到的视频和动图保存到手机本地的 Android 应用**

支持手机与平板，粘贴链接或系统分享即可导出原画 MP4 或可循环播放的 GIF 动图。

[![Release](https://img.shields.io/github/v/release/vanvan-program/yuki-vault?style=flat-square&color=2f6fed)](https://github.com/vanvan-program/yuki-vault/releases/latest)
[![CI](https://img.shields.io/github/actions/workflow/status/vanvan-program/yuki-vault/ci.yml?branch=main&style=flat-square&label=CI)](https://github.com/vanvan-program/yuki-vault/actions/workflows/ci.yml)
[![Android](https://img.shields.io/badge/Android-10%2B%20(API%2029)-3DDC84?style=flat-square)](#安装与升级)
[![Stack](https://img.shields.io/badge/Flutter%20%7C%20Kotlin-02569B?style=flat-square)](#从源码构建)

[核心功能](#核心功能) · [安装与升级](#安装与升级) · [合规与使用要求](#合规与使用要求) · [从源码构建](#从源码构建) · [更新日志](CHANGELOG.md) · [问题反馈](https://github.com/vanvan-program/yuki-vault/issues)

</div>

---

## 核心功能

### 1. 保存链接里的视频与动图

粘贴一条作品链接，或从其他应用的系统分享面板直接分享过来，应用会列出该作品中的所有媒体供选择保存：

| 平台 | 支持内容 |
| :--- | :--- |
| **X（Twitter）** | 视频、动图、多图帖子、引用帖 |
| **抖音** | 视频与图集 |
| **B 站** | 视频（未登录状态下最高 720P） |

### 2. 灵活的导出格式

- **MP4**：原样保存，画质无损。
- **GIF**：生成可循环播放的动图；支持自定义体积上限，超出时自动先尝试压缩，若仍超出则由你决定继续压缩、仅保留 MP4 或取消。
- **本机视频转 GIF**：支持直接导入手机相册里已有的视频并转换为 GIF。

### 3. 保存记录与直链保存

- **保存记录**：记录所有已保存的内容，支持随时查看、删除单个文件或清空记录；清空记录不会误删相册里的原文件。
- **直链保存**：如果某条帖子已无法访问，但浏览器中仍能获取媒体文件地址，可直接交给应用保存（仅接受 X 官方媒体域名下的 MP4 地址，不做通用下载器）。

---

## 安装与升级

1. 前往 [Releases](https://github.com/vanvan-program/yuki-vault/releases/latest) 页面下载最新 `YukiVault-Android-v<版本号>.apk`。
2. 需要 **Android 10 及以上**系统；首次安装请在系统设置中允许「安装未知来源应用」。
3. 安装包支持直接覆盖升级，无需卸载。
4. 保存后的文件位于系统相册的 `Pictures/Yuki Vault`（GIF / 图片）与 `Movies/Yuki Vault`（MP4）目录。

---

## 合规与使用要求

**请仅保存你有权保存的内容。** 应用在保存前会要求你确认：该内容为你本人发布、已获得作者授权，或作者公开允许下载。

应用不提供以下能力：

- 绕过私密账号、付费内容、会员专享或任何访问控制
- 批量抓取账号的全部内容
- 去除作者署名

---

## 从源码构建

### 技术栈与目录结构

- **技术栈**：Flutter `3.50+`（Dart `3.14+`）· Android Kotlin · JDK `21`
- **目录划分**：
  - `app/lib/` — Flutter 界面（`ui/`）与媒体处理桥接逻辑（`engine/`）
  - `app/android/` — Android 原生媒体解析、下载与转码引擎（Kotlin）
  - `scripts/` — 版本号同步脚本（`bump_version.py`）与图标生成脚本（`make_icons.py`）

### 常用命令

```bash
# 1. 运行 Flutter 静态分析与单元测试
cd app
flutter pub get
flutter analyze
flutter test

# 2. 运行 Android Kotlin 单元测试
cd android
./gradlew :app:testDebugUnitTest
```

---

## 版本与许可

- 本项目遵循 [语义化版本 2.0.0](https://semver.org/lang/zh-CN/)（`主版本.次版本.修订号`），详细变更记录见 [CHANGELOG.md](CHANGELOG.md)。
- 对外分发前需要落实第三方依赖的许可与构建清单。
