import Foundation
import MediaPlayer

/// 车把/蓝牙媒体键 → CarPlay 多媒体键 HID。
///
/// 仪表与 iPhone 蓝牙配对后，车把的「播放/暂停、上一曲、下一曲」会作为系统媒体遥控
/// （AVRCP）送到 iPhone。CarPlay 的多媒体通道是独立 HID，系统媒体遥控默认只会控制
/// 手机里正在播放的 App，不认识投屏里的 CarPlay 会话。本类把系统媒体遥控转发成
/// CarPlay 多媒体 HID 键，让车把按键在投屏里也能控制 CarPlay 的媒体播放，并把每次
/// 收到的命令写进诊断日志，便于确认链路是否走到本 App。
///
/// 注意：只能控制媒体播放，不能替代触摸/旋钮去导航 CarPlay 界面——EYLink 协议本身
/// 没有仪表 → 手机的按键/触控通道。
final class RemoteMediaBridge {
    private let queue = DispatchQueue(label: "CarWithin.remoteMedia")
    private var installed = false
    private var targets: [(command: MPRemoteCommand, token: Any)] = []
    private var isActive: (() -> Bool)?
    private var onKey: ((CarPlayInfo.MediaKey) -> Void)?
    private var onLog: ((String) -> Void)?

    /// 启用桥接；重复调用无副作用。`isActive` 返回 false 时不消费媒体遥控（交还系统）。
    func install(isActive: @escaping () -> Bool,
                 onKey: @escaping (CarPlayInfo.MediaKey) -> Void,
                 onLog: @escaping (String) -> Void) {
        queue.sync {
            self.isActive = isActive
            self.onKey = onKey
            self.onLog = onLog
            guard !installed else { return }
            installed = true
            let center = MPRemoteCommandCenter.shared()
            add(center.playCommand, key: .play, name: CWL("播放"))
            add(center.pauseCommand, key: .pause, name: CWL("暂停"))
            add(center.togglePlayPauseCommand, key: .playPause, name: CWL("播放/暂停"))
            add(center.nextTrackCommand, key: .next, name: CWL("下一曲"))
            add(center.previousTrackCommand, key: .previous, name: CWL("上一曲"))
            let message = CWL("车把媒体键桥接已启用：蓝牙媒体遥控 → CarPlay 多媒体 HID")
            DispatchQueue.main.async { [weak self] in self?.onLog?(message) }
        }
    }

    private func add(_ command: MPRemoteCommand, key: CarPlayInfo.MediaKey, name: String) {
        command.isEnabled = true
        let token = command.addTarget { [weak self] _ in
            guard let self else { return .commandFailed }
            // CarPlay 未运行时把命令交还系统（音乐 App 仍可正常响应车把键）。
            guard self.isActive?() ?? false else { return .commandFailed }
            DispatchQueue.main.async {
                self.onLog?(CWL("收到媒体遥控：{1}，转发 CarPlay 多媒体 HID", [name]))
                self.onKey?(key)
            }
            return .success
        }
        targets.append((command, token))
    }

    /// 停止桥接（会一并移除系统媒体遥控处理器）。
    func uninstall() {
        queue.sync {
            for (command, token) in targets { command.removeTarget(token) }
            targets.removeAll()
            installed = false
            isActive = nil
            onKey = nil
            onLog = nil
        }
    }
}
