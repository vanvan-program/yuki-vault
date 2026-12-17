# Yuki Vault — Flutter 应用

Android 端的界面与引擎桥接。界面用 Flutter 编写，通过 `lib/engine/android_native_backend.dart` 调用 Kotlin 原生引擎（MethodChannel `com.yuki.vault/engine`）。

面向使用者的功能说明、安装方式与发版流程见仓库根目录的 [README](../README.md)。本文件只记录实现结构。

## 当前状态

| 项 | 结果 |
| --- | --- |
| Flutter SDK | 3.50.3 stable / Dart 3.14.3 |
| 静态分析 | `flutter analyze` — No issues found |
| Flutter 测试 | 15 passed |
| Kotlin 单元测试 | 107 passed |
| Android 构建 | Release APK 46.0 MB，包名 `com.yuki.vault`，versionCode 10000，正式签名 |
| 真机验证 | 已在真机上安装使用 |

## 代码结构

```
app/
├─ lib/
│  ├─ app_info.dart                  应用名与版本号（由 bump_version.py 同步）
│  ├─ main.dart                      入口
│  ├─ engine/
│  │  ├─ engine_models.dart          结果模型与后端抽象
│  │  ├─ outcome_parser.dart         引擎返回 JSON 的解析
│  │  ├─ android_native_backend.dart MethodChannel 调用原生引擎
│  │  └─ settings_store.dart         设置持久化
│  └─ ui/
│     ├─ theme.dart                  配色与状态标签
│     ├─ home_page.dart              三页导航：保存 / 记录 / 设置
│     └─ result_card.dart            处理结果展示
├─ test/
│  ├─ engine_test.dart               结果解析与设置读写
│  ├─ android_backend_test.dart      通道参数与结果解析
│  └─ widget_test.dart               界面组件
├─ android/app/src/main/kotlin/com/yuki/vault/
│  ├─ MainActivity.kt                通道注册、文件选择器、分享入口
│  └─ engine/*.kt                    原生引擎（见下表）
├─ android/app/src/test/kotlin/      JVM 单元测试
└─ pubspec.yaml
```

## Android 原生引擎

| 文件 | 职责 |
| --- | --- |
| `LinkParser.kt` | 从分享文字提取链接，带 `platform`（`x` / `douyin` / `bilibili`）与 `kind`（`status` 作品链接 / `short` 短链 / `media` 媒体直链）。直链只接受 https + `*.twimg.com` + `.mp4`，刻意收紧，不做通用下载器 |
| `Syndication.kt` | X 公开嵌入接口解析，主接口失败时回退 fxtwitter 公共 API（只发送公开帖子 ID） |
| `DouyinParser.kt` | 抖音：读无需登录的移动端分享页内嵌的 `_ROUTER_DATA`，取视频地址或图集原图。不走需要签名的开放接口 |
| `BilibiliParser.kt` | B 站：`view` 取分 P 的 cid，`playurl` 取已合流的直连 MP4。需 Referer 与匿名访客标识，未登录最高 720P |
| `Mp4Probe.kt` | 纯 Kotlin 容器探测：结构完整性、截断检测、时长 |
| `Mp4Demuxer.kt` | 自带 MP4 解复用：解析样本表，输出每个样本的偏移、大小、PTS 与同步标记 |
| `Mp4DemuxDecoder.kt` | 用自带解复用的样本直接喂 MediaCodec，不经系统解析器 |
| `Mp4Remuxer.kt` | 把样本表重写成结构标准的 MP4（`ftyp isom`、moov 前置），绕开系统解析器对 X 动图的品牌识别问题 |
| `NalInspector.kt` | 解码前的码流自检：遍历首样本的 NAL，判断字节是否为合法码流 |
| `CsdParameterSets.kt` | 从 `avcC` / `hvcC` 解析参数集 |
| `CodecFrameReader.kt` | MediaCodec 输出转 ARGB，含原始 buffer 回退 |
| `CodecFrameDecoder.kt` | MediaExtractor + MediaCodec 逐帧解码 |
| `YuvConverter.kt` | YUV420 转 ARGB、缩放、旋转 |
| `NearestFramePicker.kt` | 按目标时间轴挑选最近帧 |
| `FrameGifEncoder.kt` | GIF 编码编排，五条解码通路依次回退 |
| `GifPolicy.kt` | GIF 体积档位与上限判定 |
| `GifEncoder.kt` | 纯 Kotlin GIF89a 动画编码器 |
| `GifVerifier.kt` | GIF 结构回读校验 |
| `MediaStoreSaver.kt` | 写入相册 `Pictures/Yuki Vault` 与 `Movies/Yuki Vault`，含写入后回读 |
| `HistoryStore.kt` | SQLite 保存记录 |
| `PendingTaskStore.kt` | 超限待选择任务的持久化 |
| `EngineTrace.kt` | 诊断日志，落盘到应用外部私有目录 |
| `AndroidEngine.kt` | 编排：授权确认 → 解析 → 候选选择 → 下载 → 保存或转码 → 记录 |

### GIF 解码通路

X 的动图视频使用 `ftyp iso5` 品牌，部分机型的系统解析器不识别，会读不出视频轨。`FrameGifEncoder` 因此按顺序尝试五条通路，任一条成功即止：

1. 系统取帧（MediaMetadataRetriever）
2. 自带解复用 + MediaCodec
3. 系统解析器（MediaExtractor）+ MediaCodec
4. 重封装为标准 MP4 后系统取帧
5. 重封装后系统解码

全部失败时，错误提示会依次列出每条通路的失败原因、文件大小与容器结构摘要。

## 运行与构建

需要 Flutter 3.50.3 / Dart 3.14.3、JDK 21 与 Android SDK 36，并确保 `flutter`、`java` 在 `Path` 中、`ANDROID_HOME` 指向 SDK。

```bash
cd app
flutter pub get
flutter analyze
flutter test
flutter build apk --release                    # 产物 build/app/outputs/flutter-apk/app-release.apk
cd android && ./gradlew :app:testDebugUnitTest
```

### 网络镜像

Android 构建时 Maven 中央仓库出现过间歇性连接重置，`android/settings.gradle.kts` 已把阿里云镜像放在官方仓库之前，原仓库保留作回退。

## 应用图标

图标母版是 `app/assets/icon/yuki_vault_icon_master.png`（正方形，主体居中）。
改完母版后在仓库根目录重新生成全套资源：

```bash
python scripts/make_icons.py
```

脚本会写出各密度的 `ic_launcher.png`（旧版方形图标）、
`ic_launcher_background.png` 与 `ic_launcher_foreground.png`（自适应图标图层），
以及 `mipmap-anydpi-v26/ic_launcher.xml`。

自适应图标画布为 108dp，桌面只显示中间 72dp 并可能被裁成圆形，
所以脚本按主体包围盒自动留白，主体始终落在直径 66dp 的安全区内。
更换母版时若主体位置变化明显，需要同步调整脚本里的 `SUBJECT_BOX_2048`。

## 签名

`app/android/key.properties` 指定密钥库文件与密码，两者都不入库。缺少该文件时构建会回退到调试签名，保证任何环境都能构建出可安装的包。

仓库里只有 `key.properties.template`，复制后填入实际密码即可。

密钥库文件丢失后，已安装的应用无法覆盖升级，只能卸载重装，请务必另外备份。

## 发布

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

3. GitHub Actions 会自动构建安装包、创建 Release，并从 `CHANGELOG.md` 提取该版本的说明。

### 让 Actions 产出正式签名的包

需要在仓库 **Settings → Secrets and variables → Actions** 里配置四个 Secret：

| Secret 名称 | 内容 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | 密钥文件的 base64 编码 |
| `ANDROID_KEY_ALIAS` | 密钥别名 |
| `ANDROID_STORE_PASSWORD` | 密钥库密码 |
| `ANDROID_KEY_PASSWORD` | 密钥密码 |

未配置时工作流会构建出调试签名的包，仅供内测——那种包无法覆盖升级。

## 排障

遇到保存失败时，在「设置」页点「复制运行日志」，把最近一次任务的完整阶段日志复制出来。日志会依次列出每条解码通路的失败原因、文件大小与容器结构摘要。
