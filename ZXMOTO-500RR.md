# ZXMOTO 820R（6.2 寸 TFT）× CarWithin（EYLink 输出）

这个分支给 CarWithin 增加了一个实验性的 **ZXMOTO 820R**（6.2 寸 TFT，实际尺寸以仪表 `OK` 包为准）输出，路径与春风（PXC）、极核（Zeeho）不同。

> 500RR（25/26 款）不走本实现，改用上游 1.0.9 自带的「张雪 500RR（25）/（26）」预设（`App/ZxMotoOutput.swift`，800×400）；本分支的 EYLink 输出**只保留 820R**。

> 500RR 官方 App 的“投屏导航”调用的是 **EYLink / EryaNet SDK**，不是标准 CarLife，也不是春风 PXC。
> 手机加入仪表热点（`iteAP` 或 `ZXMOTO-…`）后，连接仪表网关（手机网段的 `.1`，常见 `192.168.21.1` 或 `192.168.43.1`）的 **TCP 11111（镜像，官方无蓝牙时就是这条路）** 和 **TCP 11113（控制）**。逐字节的逆向记录见 [docs/ZXMOTO-EYLINK-PROTOCOL.md](docs/ZXMOTO-EYLINK-PROTOCOL.md)。

协议是通过反编译 ZXMOTO Android v1.4.5（`com.zxjc`）中的 `com.eryanet.ite.*` 发送端还原的。CarWithin 现在按同一套包格式，把 CarPlay 画面重新编码成 H.264 后发给仪表。

> **状态（2026-12-03）：已合并上游 1.0.9，应用版本 1.0.9（24）**——基于上游 `v1.0.9`（`70c0ed5`）。
> 本分支的 EYLink 输出只保留 **820R**（`App/EylinkOutput.swift`）；500RR 使用上游
> 「张雪 500RR（25）/（26）」预设（`App/ZxMotoOutput.swift`，贡献者 windinvade）。
> **820R 已实车验证成功**（2026-11-28）：TCP 11111/11113 连通，仪表 `OK` 返回 800×368 @30 FPS / 3000 kbps，CarPlay 出画。
> 开发机已迁到 macOS + Xcode 16.4，可直接本地构建（`Tools/build_ipa.sh`），也可用 GitHub Actions。
> 官方启动流程还包含 BLE/扫码握手，本实现没有做 BLE；820R 实测手动连 Wi-Fi 即可出画，但其他固件仍可能需要先补 BLE。

---

## 1. 已实现的内容

- 新增 `App/EylinkOutput.swift`
  - 解析仪表 `OK` 包下发的画面尺寸、帧率、码率；
  - 按 EYLink 12 字节包头封装 `MIRROR_START`、`VIDEO_DATA`、`MIRROR_STOP`；
  - 镜像走 TCP 11111（官方 Android App 无蓝牙时就是 TCP；网络层用 BSD socket 直连，连接失败会在日志打印 errno）；控制 TCP 11113（只读日志）；
  - CarPlay H.264 → 解码 → 按仪表尺寸精确缩放（1600×736 画布 → 0.5 缩放）→ 重新编码 → 逐帧发送；
  - 关键帧恢复、发送积压限流、仪表时钟追帧。
- `App/ReceiverConfiguration.swift`
  - 新增 `eylinkAddress`、`eylinkProfile`；地址留空时自动取手机网段的 `.1`；
  - IPv4 校验（禁止 `.0` / `.255` / 本机地址 / 组播等）。
- `App/NativeReceiver.swift`
  - 新输出实例、启动、视频帧分发、停止。
- `App/ReceiverViewController.swift`
  - 输出菜单「张雪」分组下新增「张雪 820R」（500RR 25/26 款由上游预设提供）；
  - 连接卡片、状态、IP 设置页、画面说明、持久化。
- `Tools/generate_project.py`
  - 兼容 Windows（无 `plutil`），并用 POSIX 路径写入 pbxproj，保证 macOS 上能找到源文件。
- `.github/workflows/build-ipa.yml`
  - macOS runner 自动生成工程并构建 unsigned IPA。

---

## 2. 构建 unsigned IPA

### 方式 A：GitHub Actions（推荐）

1. 把本目录推到 GitHub 仓库；
2. 打开 **Actions → Build unsigned IPA → Run workflow**；
3. 构建完成后下载 `CarWithin-unsigned-ipa` artifact，里面的 `CarWithin-unsigned.ipa` 就是未签名包。

工作流执行的核心命令：

```sh
python3 Tools/generate_project.py
xcodebuild -project TDSCarKit.xcodeproj -scheme TDSCarKit \
  -configuration Release -sdk iphoneos \
  -destination 'generic/platform=iOS' \
  -derivedDataPath build/source \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" build
```

### 方式 B：macOS 本地

一条命令（生成工程 → 构建 → 打包，产物在 `dist/`）：

```sh
./Tools/build_ipa.sh                                  # Release：dist/CarWithin-ZXMOTO-820R-<版本>-<构建号>-unsigned.ipa
./Tools/build_ipa.sh --debug                          # Debug 配置
./Tools/build_ipa.sh --identity references/identity   # 另出 with-identity 版本（目录内放 certificate.p7b / leaf.cer / private.x963）
```

等价的手工命令：

```sh
python3 Tools/generate_project.py
xcodebuild -project TDSCarKit.xcodeproj -scheme TDSCarKit \
  -configuration Release -sdk iphoneos \
  -destination 'generic/platform=iOS' \
  -derivedDataPath build/source \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" build
```

把 `build/source/Build/Products/Release-iphoneos/TDSCarKit.app` 放进 `Payload/`，压缩成 `.ipa`：

```sh
mkdir -p Payload
cp -R build/source/Build/Products/Release-iphoneos/TDSCarKit.app Payload/
zip -qry CarWithin-unsigned.ipa Payload
```

> unsigned IPA 不能直接安装。需要用 AltStore / SideStore / TrollStore 等工具签名安装。
>
> **本版本按“无 MFi 认证”的要求构建：不把 CarPlay 配件身份打进 App。** 但 CarPlay 接收
> 本身仍然需要 MFi 身份，这一步无法从协议层去掉；没有身份时 App 会停在“尚未导入有效的
> MFi 身份”。源码和 CI 构建产物都不含身份文件。安装后请在“文件”App 的
> “我的 iPhone → CarWithin”里把 `certificate.p7b`、`leaf.cer`、`private.x963` 放进
> `IdentityImport` 文件夹，再按 App 内提示导入；身份文件会存入本机 Keychain。
>
> 如果你确实需要“装完不再提示导入”的内嵌身份包，可把三个文件放到 `App/BundledIdentity/`
> 后重新生成工程并本地构建（`.gitignore` 已忽略该目录）。这仍然不是“去掉认证”，只是把身份
> 随包携带；不要把含私钥的 IPA 或身份文件提交到公开仓库。

---

## 3. 实车使用步骤（待验证）

1. 车辆上电，仪表进入“导航/投屏导航”界面；
2. iPhone 打开 Wi-Fi，加入仪表热点（常见 `iteAP`、`iteAP-xxxx` 或 `ZXMOTO-…`；密码以仪表/官方 App 显示为准）；
3. 确认 iPhone 拿到与仪表同网段的地址（常见 `192.168.21.x`、`192.168.43.x`、`192.168.1.x`），仪表在网关 `.1`；
   同时到 设置 → 隐私与安全性 → 本地网络 确认 CarWithin 已允许；
4. 打开 CarWithin，输出选择 **「张雪 → 张雪 820R」**（500RR 选「张雪 500RR（25）／（26）」）；
5. “连接设置”里仪表 IP 留空即可（程序自动取手机网段 `.1`；连不上时手动填 `192.168.21.1` / `192.168.43.1` / `192.168.1.1` 再试）；
6. **首次安装后先重启一次 iPhone**（iOS 18/26 本地网络权限已知 bug，否则日志只会显示 `POSIX 50 / Network is down`）；
7. 启动 CarPlay。

正常时状态会依次显示：

```text
正在连接 ZXMOTO 仪表…
EYLink 镜像通道已连接，正在请求仪表开启投屏…
仪表已就绪 · 800×368 · 30 FPS
正在投屏 · 800×368 · H.264
```

2026-11-28 在 820R 上实测：仪表 `OK` 包返回 **800×368 @ 30 FPS、3000 kbps**（`OK` 原始字节
`4F 4B 20 03 70 01 20 03 70 01 1E B8 0B`）。CarPlay 画布按同一比例声明为 **1600×736**，
再精确缩小 0.5 后编码，最终铺满仪表的 800×368 窗口、没有左右黑边；500RR 的镜像窗口与 820R 相同。
日志中会打印 `EYLink OK 原始字节` / `EYLink OK 参数` / `EYLink 编码参数` 三行，换仪表或换固件时先看这三行。

如果日志显示：

```text
EYLink 等待网络：…（Network.NWError错误50 - Network is down）
```

这是 iOS 18/26 本地网络权限的已知问题（已授权也可能返回 `POSIX 50 ENETDOWN`，连 SYN 都不发），处理顺序：
确认已加入仪表热点 → 检查 设置 → 隐私与安全性 → 本地网络 → **重启 iPhone** → 重新启动 CarPlay。
本实现已去掉 `requiredInterfaceType = .wifi`，减少热点无外网时被系统判为“网络不可用”的概率。

如果卡在“正在请求仪表开启投屏…”：

- 仪表可能没有因为手动 Wi-Fi 连接而启动镜像服务；
- 官方 App 是先 BLE/扫码，再让仪表进入投屏状态；
- 本实现未做 BLE 握手，这种情况需要补 CoreBluetooth 流程，或先用官方 App 触发仪表进入投屏态再切换。

---

## 4. EYLink 协议要点（逆向结果）

### 4.1 连接

| 通道 | 地址 | 用途 |
|---|---|---|
| 镜像 | `<仪表网关>:11111` TCP（无蓝牙、手动连热点的路径，默认） | 连上后每 500ms 发一次 `MIRROR_START`，收 `OK` / `TP` / 心跳帧；随后逐帧写 `VIDEO_DATA` |
| 控制 | `<仪表网关>:11113` TCP | `EY` JSON 帧，官方用于导航/状态同步；本实现只读日志，不作为启动镜像的前置条件 |
| 热点 | `iteAP` / `iteAP-xxxx` / `ZXMOTO-…` | 仪表创建，手机加入 |

> v3 起只走 TCP（BSD socket），**不再实现 UDP 11111 回退**：官方 Android 无蓝牙时也是 TCP，UDP 仅用于带 BLE 的旧固件分支。

### 4.2 12 字节包头

```text
AA BB CC <func> 00 00 00 00 <uint32LE payloadLen> <payload>
```

- 长度字段是**小端**（官方 `ByteUtil.intTo4Bytes`）；bytes[4..7] 始终为 0；
- `func 0` = `VIDEO_DATA`，payload = `uint32LE timestampMs + Annex-B H.264`；
- `func 4` = `MIRROR_START`，payload = `uint16LE min(w,h) + uint16LE max(w,h)`（手机屏幕像素尺寸，长边压到 2560 以内）；
- `func 5` = `MIRROR_STOP`，无 payload（12 字节空包）；
- `func 6` = `WIDTH_HEIGHT`，payload = `uint16LE w + uint16LE h`（官方每 2s 发一次，本实现没有用到）。

`MIRROR_START` 每 500ms 重发一次，最多 15 次；TCP 连接失败会记录 errno 并每 2 秒重连；收到 `OK` 后停止。

### 4.3 仪表 `OK` 包（13 字节）

```text
'O' 'K' | portraitW u16LE | portraitH u16LE | landscapeW u16LE | landscapeH u16LE | fps u8 | bitrateKbps u16LE
```

- 宽高为奇数时 +1；
- 实际编码使用 `landscapeWidth × landscapeHeight`；
- `bitrate = bitrateKbps * 1000`。

### 4.4 控制帧（可选）

```text
45 59 <uint32BE jsonLen> <uint32BE extraLen> <JSON> <extra>
```

### 4.5 画面尺寸：仪表窗口 800×368 vs CarPlay 画布 1600×736

- 仪表 `OK` 决定的才是最终编码尺寸（实测 820R = 800×368 @ 30 FPS、3000 kbps）；
- 但 CarPlay 画布如果也声明 800×368，高度偏小、部分 iOS 版本不接受，而且 800×480 的 5:3 画布塞进
  2.17:1 的窗口会出现左右黑边；
- 因此 `EylinkProfile` 声明 **1600×736**（与 800×368 同比例、2 倍像素）作为 CarPlay 画布，
  `fittedImage` 再按仪表尺寸做精确 0.5 缩放；画中画/超宽布局也由 CarPlay 原生处理；
- `MIRROR_START` 仍发手机原生屏幕尺寸（`uint16LE min/max`，长边 ≤2560），不是画布尺寸；
- 换仪表时：先看日志三行 `OK 原始字节` / `OK 参数` / `编码参数`，把画布调成与 `OK` 窗口同比例的 2 倍即可。

### 4.6 锁屏与后台

v5 起 App 会写后台诊断日志，用于判断“锁屏 5 分钟后退出”是系统策略还是 App 被终止：

- 每 30 秒一条 `后台心跳：已后台 N 秒；后台保持=…；画中画=…；CarPlay=…；内存 N MB`；
- 内存警告、回到前台、进入非活跃、崩溃信号/未捕获异常都会写日志（`CRASH …` 行）；
- 需要同时打开的三处设置（缺一不可）：
  1. iPhone 设置 › 通用 › CarPlay › CarWithin › **锁定时允许 CarPlay**；
  2. iPhone 设置 › 通用 › 画中画 › **自动开启画中画**；
  3. App 内「后台与画中画」› **锁屏与后台继续运行** 打开，画中画时机选「离开 App 时」。
- 若锁屏后仍然退出，导出日志看最后一条 `后台心跳` 与是否有 `CRASH` 行，再判断是 iOS 回收还是崩溃。
- v7 起增加会话与启动诊断：
  - `停止 CarPlay（来源：…）` 记录是哪段代码结束会话，`CarPlay 会话结束：…` 记录系统给出的结束原因；
  - 会话如果在后台被系统结束，**回到 App 后会自动重启 CarPlay**（无需手动点启动）；
  - `启动阶段：viewDidLoad 完成 / viewDidAppear 开始·完成 / 自动检查更新开始·结束` 记录启动各阶段；
  - 崩溃时写全部调用栈帧 + 崩溃前 16 KB 日志（`CRASH 最近日志`），用于定位启动崩溃。
- 日志持久化：完整日志同时写入 `Documents/Diagnostics/`（文件 App › 我的 iPhone › CarWithin › Diagnostics，
  `current.log` + 轮转的 `previous.log`，合计约 2 MB），**App 被系统终止后仍然保留**；
  重启后在「设置 → 诊断与实验 → 日志」里点「载入已保存日志」即可看到上次运行记录，启动时还会记录
  「上次运行最后一行」，可直接判断是被系统终止（最后一行是后台心跳）还是崩溃（`CRASH` 行）。
- v8 起，CarPlay 画布→仪表窗口的缩放从“每帧 CoreImage”改为 **vImage + 复用像素缓冲池**：实车（iOS 27.0.1）
  发现旧实现长时间投屏内存以约 70–100 MB/s 增长、约 6 GB 时被系统终止（日志没有 `CRASH`，直接重新出现 `App 启动`）。
  v8 每 5 秒写 `EYLink 运行统计：内存 N MB，解码 N 帧，编码 N 帧，丢弃 N 帧，编解码器重建 N 次`；
  内存超过 1200 MB 会自动重建编解码管线（`EYLink 内存偏高…`），属保护行为。
- v9 起：`EYLink 运行统计` 增加发送帧数/字节、写失败次数、仪表心跳次数与最近间隔；仪表心跳超过 60 秒未到达时
  自动重建镜像连接（`EYLink 仪表心跳已停止…` / `EYLink 重建镜像连接（…）`）；设置页新增「重置 EYLink 连接」。
  V8 实车日志（iOS 27.0.1）显示内存稳定在 34–80 MB、后台 195/187 秒存活，但仪表心跳从 2 秒逐渐变慢（6–34 秒）
  并出现仪表画面卡死，该问题仍在定位（需要卡死时间点、重连失败时的日志与仪表表现）。

---

## 5. 已知限制

- **未做 BLE/扫码握手**：官方 App 先通过 BLE/扫码把仪表切到投屏态；本实现只走手动 Wi-Fi。实测 820R 手动连热点后 11111/11113 已在监听，无需 BLE 即可出画（2026-11-28）。
- **大关键帧**：H.264 关键帧较大时依赖 TCP 分段；仪表处理慢会积压，本实现用 inFlight 上限和关键帧追帧控制。
- **实车验证范围**：820R 已验证连接（TCP 11111/11113）、`OK` 协商、心跳与 CarPlay 出画；长时间连续播放、反复锁屏/断网恢复尚未逐项验证。500RR 由上游 ZxMoto 预设负责，不在本实现的验证范围内。
- **锁屏续投依赖 iOS 策略**：需要上面 4.6 的三处设置；若仍退出，用后台心跳与 `CRASH` 日志定位。
- **车把媒体键不能控制投屏里的 CarPlay（v10 实验已回退）**：2026-11-30 实车测试，仪表蓝牙已与 iPhone 配对，按车把「播放/暂停、上一曲、下一曲」时 App 日志没有任何 `收到媒体遥控` 记录，`MPRemoteCommandCenter` 回调从未触发——车把媒体键没有以 AVRCP 到达 iPhone（可能只在仪表本地生效）。v10 的媒体键桥接因此无效，已回退到 v9（1.0.6 / 20）。
- **没有音频**：和 CarWithin 其他仪表输出一样，声音留在 iPhone/蓝牙。
- **控制通道未实现业务握手**：只读日志；如果仪表要求 11113 上先发特定 JSON，需要按实车日志补。
- **H.264 参数**：使用 VideoToolbox Baseline；若仪表只接受特定 profile/level，需要调整。
- **安全**：只在停车/驻车时调试，不要在骑行中操作手机或仪表。

---

## 6. 下一步

1. ~~GitHub Actions 出 unsigned IPA~~、~~手动 Wi-Fi 直连仪表~~：已完成（820R 出画）。
2. 用 v8 测锁屏：打开 4.6 的三处设置后锁屏 10 分钟，导出日志确认 `后台心跳` 是否持续、有无 `CRASH`。
3. 500RR 实车验证：走上游「张雪 500RR（25）/（26）」预设（`ZxMotoOutput`，800×400），与本实现无关。
4. 若镜像端口未开，补 BLE：service `0000aaa0-0000-1000-8000-00805f9b34fb`，characteristic `0000aaaa-...`，以及扫码 `carNum` 的 GATT 写入流程。
5. 如仪表固件升级后尺寸变化，按日志 `OK 参数` 把 `EylinkProfile` 画布调成同比例 2 倍。

---

## 7. 许可与声明

本适配基于 CarWithin（AGPL-3.0-only）与逆向得到的 EYLink 包格式，仅用于个人设备互联研究。不要用于规避车辆安全限制、商业破解或侵犯他人知识产权。张雪、ZXMOTO、EYLink 等名称归其权利人所有，本项目与它们无隶属关系。

---

## 8. 版本记录（本分支）

| 版本 | commit | 版本号 | 说明 |
|---|---|---|---|
| v9 | `4a7e238` | 1.0.6 (20) | EYLink 心跳/发送遥测、仪表心跳 >60 s 自动重建、设置页「重置 EYLink 连接」 |
| v10 | `762efc3`（已回退 `b513f40`） | 1.0.6 (21) | 车把媒体键 → CarPlay 媒体 HID；实车未收到 AVRCP 事件，已回退 |
| v11 | `2e84618` | 1.0.7 (22) | 合并上游 1.0.7：BMS 容量/设备分组、画中画修复、凯越 625X 投屏修复、本田 NS150LA/NS125LA、仪表二维码填参；保留本分支 EYLink 输出与 v7–v9 加固 |
| v11.1 | 本次提交 | 1.0.7 (23) | EYLink 输出只保留 820R；500RR 改用上游 ZxMoto 预设（25/26 款）；v9 已保存的 500RR 选择自动迁移到「张雪 500RR（26）」 |
| v12 | 本次提交 | 1.0.9 (24) | 合并上游 1.0.9：凯越 450RR 曼岛Ⅱ、首驱 5/6.2 寸与 JPEG 档、极核 AE5i、NS150GX、赛科龙 RT150E、Leon 的十个实验仪表档位、ANT 重连修复；本分支 enum 保持 820R=29、上游新档位从 34 起，旧设置不串档 |

> 上游 1.0.7 的车型与 BMS 改动均来自上游主线；本分支只额外维护 ZXMOTO EYLink 输出、
> 诊断/内存/心跳加固与 macOS 构建脚本。
