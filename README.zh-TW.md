<div align="center">

[简体中文](README.md) | 繁體中文 | [English](README.en.md)

<img src="app/assets/icon/yuki_vault_icon_master.png" alt="Yuki Vault" width="88" height="88" />

# Yuki Vault

**將 X、抖音、B 站上看到的影片與動圖儲存到手機本機的 Android 應用程式**

支援手機與平板，貼上連結或透過系統分享即可匯出原畫 MP4 或可循環播放的 GIF 動圖。

[![Release](https://img.shields.io/github/v/release/vanvan-program/yuki-vault?style=flat-square&color=2f6fed)](https://github.com/vanvan-program/yuki-vault/releases/latest)
[![CI](https://img.shields.io/github/actions/workflow/status/vanvan-program/yuki-vault/ci.yml?branch=main&style=flat-square&label=CI)](https://github.com/vanvan-program/yuki-vault/actions/workflows/ci.yml)
[![Android](https://img.shields.io/badge/Android-10%2B%20(API%2029)-3DDC84?style=flat-square)](#安裝與升級)
[![Stack](https://img.shields.io/badge/Flutter%20%7C%20Kotlin-02569B?style=flat-square)](#從原始碼建置)

[核心功能](#核心功能) · [安裝與升級](#安裝與升級) · [合規與使用要求](#合規與使用要求) · [從原始碼建置](#從原始碼建置) · [更新日誌](CHANGELOG.md) · [問題回報](https://github.com/vanvan-program/yuki-vault/issues)

</div>

---

## 核心功能

### 1. 儲存連結中的影片與動圖

貼上作品連結，或從其他應用的系統分享面板直接分享過來，應用會列出該作品中的所有媒體供你挑選儲存：

| 平台 | 支援內容 |
| :--- | :--- |
| **X（Twitter）** | 影片、動圖、多圖貼文、引用貼文 |
| **抖音** | 影片與圖集 |
| **B 站** | 影片（未登入狀態下最高 720P） |

### 2. 彈性的匯出格式

- **MP4**：原樣儲存，畫質無損。
- **GIF**：產生可循環播放的動圖；支援自訂檔案大小上限，超出時會先自動嘗試壓縮，若仍超出則由你決定繼續壓縮、僅保留 MP4 或取消。
- **本機影片轉 GIF**：支援直接匯入手機相簿中已有的影片並轉換為 GIF。

### 3. 儲存紀錄與直連儲存

- **儲存紀錄**：完整保留已儲存的項目紀錄，隨時可檢視、刪除單一檔案或清空紀錄；清空紀錄不會誤刪相簿中的原始檔案。
- **直連儲存**：若某篇貼文已無法開啟，但你在瀏覽器中仍能取得媒體檔案網址，可直接交由應用儲存（僅接受 X 官方媒體網域下的 MP4 網址，不做通用下載器）。

---

## 安裝與升級

1. 前往 [Releases](https://github.com/vanvan-program/yuki-vault/releases/latest) 頁面下載最新 `YukiVault-Android-v<版本號>.apk`。
2. 需要 **Android 10 及以上**系統；首次安裝請於系統設定中允許「安裝未知來源應用程式」。
3. 安裝包支援直接覆蓋升級，無需先解除安裝。
4. 儲存後的檔案位於系統相簿的 `Pictures/Yuki Vault`（GIF / 圖片）與 `Movies/Yuki Vault`（MP4）目錄。

---

## 合規與使用要求

**請僅儲存你有權儲存的內容。** 應用在儲存前會要求你確認：該內容為你本人發布、已獲得作者授權，或作者公開允許下載。

應用不提供以下能力：

- 繞過私密帳號、付費內容、會員專享或任何存取控制
- 批次抓取帳號的全部內容
- 去除作者署名

---

## 從原始碼建置

### 技術棧與目錄結構

- **技術棧**：Flutter `3.50+`（Dart `3.14+`）· Android Kotlin · JDK `21`
- **目錄劃分**：
  - `app/lib/` — Flutter 介面（`ui/`）與媒體處理橋接邏輯（`engine/`）
  - `app/android/` — Android 原生媒體解析、下載與轉碼引擎（Kotlin）
  - `scripts/` — 版本號同步腳本（`bump_version.py`）與圖示產生腳本（`make_icons.py`）

### 常用指令

```bash
# 1. 執行 Flutter 靜態分析與單元測試
cd app
flutter pub get
flutter analyze
flutter test

# 2. 執行 Android Kotlin 單元測試
cd android
./gradlew :app:testDebugUnitTest
```

---

## 版本與授權

- 本專案遵循 [語意化版本 2.0.0](https://semver.org/lang/zh-TW/)（`主版本.次版本.修訂號`），詳細變更紀錄見 [CHANGELOG.md](CHANGELOG.md)。
- 對外分發前需落實第三方相依套件的授權與建置清單。
