<div align="center">

[简体中文](README.md) | [繁體中文](README.zh-TW.md) | English

<img src="app/assets/icon/yuki_vault_icon_master.png" alt="Yuki Vault" width="88" height="88" />

# Yuki Vault

**Save authorized videos and GIFs from X, Douyin, and Bilibili locally on Android**

Built for Android phones and tablets — paste a link or share from another app to export lossless MP4 videos or looping GIFs.

[![Release](https://img.shields.io/github/v/release/vanvan-program/yuki-vault?style=flat-square&color=2f6fed)](https://github.com/vanvan-program/yuki-vault/releases/latest)
[![CI](https://img.shields.io/github/actions/workflow/status/vanvan-program/yuki-vault/ci.yml?branch=main&style=flat-square&label=CI)](https://github.com/vanvan-program/yuki-vault/actions/workflows/ci.yml)
[![Android](https://img.shields.io/badge/Android-10%2B%20(API%2029)-3DDC84?style=flat-square)](#installation--updates)
[![Stack](https://img.shields.io/badge/Flutter%20%7C%20Kotlin-02569B?style=flat-square)](#building-from-source)

[Features](#features) · [Installation & Updates](#installation--updates) · [Usage Policy](#usage-policy) · [Building from Source](#building-from-source) · [Changelog](CHANGELOG.md) · [Issues](https://github.com/vanvan-program/yuki-vault/issues)

</div>

---

## Features

### 1. Save Videos & GIFs from Links

Paste a post URL or share directly from the Android share sheet. Yuki Vault lists all media items in the post so you can pick what to save:

| Platform | Supported Media |
| :--- | :--- |
| **X (Twitter)** | Videos, GIFs, multi-image posts, quote posts |
| **Douyin** | Videos and image galleries |
| **Bilibili** | Videos (up to 720p without login) |

### 2. Flexible Export Formats

- **MP4**: Saved as-is without quality loss.
- **GIF**: Looping animated GIFs with a configurable file size limit. If the output exceeds your cap, Yuki Vault automatically attempts compression and lets you choose to compress further, keep MP4 only, or cancel.
- **Local Video to GIF**: Import videos already stored on your device and convert them into looping GIFs.

### 3. History & Direct Media URL

- **Save History**: Browse everything you have saved, delete individual files, or clear history entries without deleting the saved files from your gallery.
- **Direct URL Save**: If a post is no longer reachable but you have the direct media URL in your browser, you can save it directly (restricted to official X media MP4 domains; not a general-purpose downloader).

---

## Installation & Updates

1. Download the latest `YukiVault-Android-v<version>.apk` from [Releases](https://github.com/vanvan-program/yuki-vault/releases/latest).
2. Requires **Android 10 or higher**. Enable "Install unknown apps" in system settings for the first install.
3. Newer releases can be installed directly over previous versions without uninstalling.
4. Saved files are stored in your device gallery under `Pictures/Yuki Vault` (GIFs / images) and `Movies/Yuki Vault` (MP4 videos).

---

## Usage Policy

**Only save content you have the right to save.** Before saving, the app asks you to confirm that the content is your own, authorized by the creator, or publicly permitted for download.

Yuki Vault does **not** support:

- Bypassing private accounts, paywalls, member-only content, or any access controls
- Bulk scraping an entire account
- Removing creator attribution

---

## Building from Source

### Tech Stack & Project Structure

- **Stack**: Flutter `3.50+` (Dart `3.14+`) · Android Kotlin · JDK `21`
- **Directories**:
  - `app/lib/` — Flutter UI (`ui/`) and media bridge layer (`engine/`)
  - `app/android/` — Native Android media parsing, download, and transcoding engine (Kotlin)
  - `scripts/` — Version sync (`bump_version.py`) and icon generator (`make_icons.py`)

### Commands

```bash
# 1. Run Flutter static analysis and unit tests
cd app
flutter pub get
flutter analyze
flutter test

# 2. Run Android Kotlin unit tests
cd android
./gradlew :app:testDebugUnitTest
```

---

## Versioning & License

- Follows [Semantic Versioning 2.0.0](https://semver.org/). See [CHANGELOG.md](CHANGELOG.md) for full release notes.
- Third-party dependency licenses and build manifests should be finalized before public redistribution.
