import Darwin
import Foundation
import UIKit

/// 把启动、未捕获异常和致命信号写进诊断日志。
///
/// 锁屏/后台运行后 App 被系统或崩溃终止时，`Documents/Diagnostics/current.log` 最后一行
/// 就是原因线索（例如 `CRASH 信号 SIGSEGV`、最后一条「后台心跳」），用户导出日志即可回传。
enum CrashLog {
    private static var installed = false
    private static var pathCString: UnsafeMutablePointer<CChar>?
    private static var messages: [Int32: (bytes: UnsafeMutablePointer<UInt8>, count: Int)] = [:]

    static func install() {
        guard !installed else { return }
        installed = true
        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "?"
        let build = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "?"
        let previousTail = LocalDiagnosticLog.lastSavedLine()
        LocalDiagnosticLog.appendSync("App 启动：\(version) (\(build))，iOS \(UIDevice.current.systemVersion)，\(UIDevice.current.model)")
        if let previousTail {
            LocalDiagnosticLog.appendSync("上次运行最后一行：\(previousTail)")
        }
        pathCString = strdup(LocalDiagnosticLog.filePath)
        NSSetUncaughtExceptionHandler { exception in
            // 先取崩溃前的日志尾部，再写入崩溃内容，避免把崩溃行自己混进去两次。
            let recent = LocalDiagnosticLog.savedLogText(maxBytes: 16 * 1024)
            LocalDiagnosticLog.appendSync("CRASH 未捕获异常：\(exception.name.rawValue)：\(exception.reason ?? "无描述")")
            LocalDiagnosticLog.appendSync("CRASH 调用栈帧数：\(exception.callStackSymbols.count)")
            LocalDiagnosticLog.appendSync("CRASH 调用栈（全部）：\n" + exception.callStackSymbols.joined(separator: "\n"))
            if !recent.isEmpty {
                LocalDiagnosticLog.appendSync("CRASH 最近日志：\n" + recent)
            }
        }
        let signals: [(Int32, String)] = [
            (SIGABRT, "CRASH 信号 SIGABRT(6)：程序主动中止，通常是未捕获的 Swift/ObjC 错误"),
            (SIGSEGV, "CRASH 信号 SIGSEGV(11)：非法内存访问"),
            (SIGBUS, "CRASH 信号 SIGBUS(10)：内存总线错误"),
            (SIGILL, "CRASH 信号 SIGILL(4)：非法指令"),
            (SIGFPE, "CRASH 信号 SIGFPE(8)：算术错误"),
            (SIGTRAP, "CRASH 信号 SIGTRAP(5)：调试陷阱"),
        ]
        for (number, text) in signals {
            let bytes = Array("\(text)\n".utf8)
            let buffer = UnsafeMutablePointer<UInt8>.allocate(capacity: bytes.count)
            bytes.withUnsafeBufferPointer { pointer in
                guard let base = pointer.baseAddress else { return }
                buffer.initialize(from: base, count: bytes.count)
            }
            messages[number] = (buffer, bytes.count)
            signal(number, crashSignalHandler)
        }
    }

    fileprivate static func handleSignal(_ number: Int32) {
        // 只使用 async-signal-safe 的 open/write/close；文本在 install() 时已准备好。
        if let path = pathCString, let entry = messages[number] {
            let fd = open(path, O_WRONLY | O_APPEND | O_CREAT, 0o644)
            if fd >= 0 {
                _ = write(fd, entry.bytes, entry.count)
                close(fd)
            }
        }
        signal(number, SIG_DFL)
        raise(number)
    }
}

private func crashSignalHandler(_ number: Int32) {
    CrashLog.handleSignal(number)
}
