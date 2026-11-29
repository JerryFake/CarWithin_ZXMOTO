import Foundation

/// Bounded, on-device diagnostics. No network upload; exclude logs from backups.
enum LocalDiagnosticLog {
    private static let queue = DispatchQueue(label: "CarWithin.diagnostic-log", qos: .utility)
    private static let maximumBytes = 1024 * 1024
    private static var directory: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("Diagnostics", isDirectory: true)
    }
    static func append(_ line: String) {
        queue.async { write(line) }
    }

    /// 同步写一行，供崩溃处理器等不能排队的场景使用。
    static func appendSync(_ line: String) {
        write(line)
    }

    /// `current.log` 的绝对路径（崩溃信号处理器用 C 字符串预先打开它）。
    static var filePath: String { directory.appendingPathComponent("current.log").path }

    /// 已写入文件的日志尾部（本次 + 上次运行）。App 被系统终止后重启仍可读取。
    static func savedLogText(maxBytes: Int = 256 * 1024) -> String {
        var data = Data()
        for name in ["previous.log", "current.log"] {
            if let part = try? Data(contentsOf: directory.appendingPathComponent(name)) {
                data.append(part)
            }
        }
        guard !data.isEmpty else { return "" }
        let start = max(0, data.count - maxBytes)
        return String(decoding: data.subdata(in: start..<data.count), as: UTF8.self)
    }

    /// 上次运行写入文件的最后一行，用于启动时记录“上次是怎么停的”（崩溃信号 / 后台心跳）。
    static func lastSavedLine(maxBytes: Int = 8192) -> String? {
        guard let data = try? Data(contentsOf: directory.appendingPathComponent("current.log")), !data.isEmpty else { return nil }
        let text = String(decoding: data.suffix(maxBytes), as: UTF8.self)
        return text.split(separator: "\n").last.map(String.init)
    }

    private static func write(_ line: String) {
        do {
            var folder = directory
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            var values = URLResourceValues(); values.isExcludedFromBackup = true
            try? folder.setResourceValues(values)
            let file = folder.appendingPathComponent("current.log")
            if let size = (try? file.resourceValues(forKeys: [.fileSizeKey]))?.fileSize, size >= maximumBytes {
                let previous = folder.appendingPathComponent("previous.log")
                try? FileManager.default.removeItem(at: previous)
                try? FileManager.default.moveItem(at: file, to: previous)
            }
            // Defensive redaction for accidentally interpolated credentials in future logs.
            let clean = line.replacingOccurrences(of: #"(?i)(password|pwd|privateKey|pairingKey)\s*[=:]\s*[^\s,}]+"#, with: "$1=<redacted>", options: .regularExpression)
            let bytes = Data((String(clean.prefix(8192)) + "\n").utf8)
            if !FileManager.default.fileExists(atPath: file.path) {
                try bytes.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            } else {
                let handle = try FileHandle(forWritingTo: file); defer { try? handle.close() }
                try handle.seekToEnd(); try handle.write(contentsOf: bytes)
                try? handle.synchronize()
            }
        } catch { /* Diagnostics must not stop a projection session. */ }
    }

    static func export(_ completion: @escaping (URL?) -> Void) {
        queue.async {
            let content = ["previous.log", "current.log"].compactMap { try? Data(contentsOf: directory.appendingPathComponent($0)) }.reduce(Data(), +)
            let url = FileManager.default.temporaryDirectory.appendingPathComponent("CarWithin-diagnostics.txt")
            do { try content.write(to: url, options: .atomic); DispatchQueue.main.async { completion(url) } }
            catch { DispatchQueue.main.async { completion(nil) } }
        }
    }
}
