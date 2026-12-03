# 张雪 ZXMOTO 820R（EYLink / EryaNet）

**简体中文** · [English](README.en.md)

本页说明 Android 版对张雪 ZXMOTO 820R 仪表投屏的适配。协议细节与 iOS 版一致；iOS 实现位于 `pr/zxmoto-820r`
分支的 `App/EylinkOutput.swift`，抓包与推导过程见该分支的 `docs/ZXMOTO-EYLINK-PROTOCOL.md`。

## 使用步骤

1. 让仪表进入投屏/导航互联页面（仪表会显示等待连接）。
2. 在手机系统的 Wi-Fi 设置里连接仪表热点：`iteAP`、`iteAP-xxxx` 或 `ZXMOTO-xxxx`（密码见仪表提示）。
3. 打开 CarWithin →「当前输出」→ 品牌「张雪」→ 选择「张雪 820R」。
4. 在「输出设置」点「使用当前 Wi-Fi 热点（AP）」，应用会校验 Wi-Fi 名称并取默认网关作为仪表地址
   （常见为 `192.168.43.1`、`192.168.21.1` 或 `192.168.1.1`，不写死网段）。
5. 点「启动本机 CarLife」，仪表出现画面即成功；无画面时先在输出设置里看日志标签 `EYLink` 的协商结果。

## 协议要点（Android 实现）

- 网络：仪表热点 `192.168.43.0/24`（也见 `192.168.21.x`、`192.168.1.x`），仪表为网段的 `.1`；
  镜像 **TCP 11111**；控制 **TCP 11113**（`EY` + 大端 JSON 长度，本版只做可选日志，不依赖）。
- 帧格式：`AA BB CC func 00 00 00 00` + **小端 uint32 长度** + payload。

  | func | 含义 | payload |
  | --- | --- | --- |
  | 0 | 视频 | 小端 uint32 时间戳(ms) + Annex-B 字节流 |
  | 4 | MIRROR_START | 小端 uint16 min(W,H) + uint16 max(W,H) |
  | 5 | MIRROR_STOP | 空 |
  | 6 | WIDTH_HEIGHT | 小端 uint16 W + uint16 H（长边在前） |

- 握手：TCP 11111 连接后每 500ms 发 MIRROR_START，最多 15 次；仪表回 13 字节 `OK`：
  `'O','K'` + uint16 portraitW/H + uint16 landscapeW/H + uint8 fps + uint16 kbps（全部小端）。
  编码尺寸按 OK 的横屏值（奇数 +1、最小 160），帧率夹到 1..60，码率 = kbps×1000。
- 发送：关键帧前单独补 SPS、PPS；每帧视频包带时间戳；每 2 秒补发 func 6。
- 心跳：仪表下发 `AA BB CC 0F` + JSON（`ver`/`ack`/`timestamp`）；30 秒无心跳判定断开。
  时间戳用于追帧：落后超过 2 秒时只发关键帧，直到下一个 IDR。
- 编码：`video/avc`、CBR、Surface 输入、`i-frame-interval=2s`，尺寸以 OK 为准（不是 1600×736）。

## 与 iOS 版的差异

- 连接方式：Android 走「系统 Wi-Fi 连仪表热点 + 默认网关」，不做 BLE/P2P 引导；iOS 为 BLE 扫码 + AP。
- MIRROR_START 携带手机屏幕尺寸（长边压到 ≤2560 并取偶），不是 iOS 的 1600×736 画布参数。
- 心跳断开阈值放宽到 30 秒（iOS 6 秒告警、60 秒重建），避免首帧前误杀。

## 已知限制

- 尚未在真车实机验证；若仪表拒绝对接，请提供 `EYLink` 标签日志（含 OK 原始 hex 与心跳原文）。
- 部分仪表固件把镜像端口只开放给官方 App，需要真机确认；必要时在控制通道 11113 上反馈状态。
- 声音沿用手机外放或蓝牙，不随画面传输。

## 源码

- `android/app/src/main/java/com/example/carwithin/EylinkProtocol.java`：帧格式、OK 解析、心跳 JSON。
- `android/app/src/main/java/com/example/carwithin/EylinkConnection.java`：TCP 连接、握手、心跳、追帧。
- `android/app/src/main/java/com/example/carwithin/MirrorSession.java`：`runEylink()` 编码与发送循环。
- `android/app/src/test/java/com/example/carwithin/EylinkProtocolTest.java`：字节级单元测试。
