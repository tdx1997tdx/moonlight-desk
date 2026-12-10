// moonlight-focus：盯着 macOS 当前的键盘焦点，焦点进 / 出输入框时通知手机上的定制版 Moonlight。
//
// 协议：TCP 48100，服务端只发不收，一行一个 JSON：
//   {"f":1,"x":0.12,"y":0.40,"w":0.30,"h":0.03}   进了输入框；矩形是相对主屏的 0~1 比例（优先取光标处，取不到用整个输入框）
//   {"f":0}                                         离开输入框
//   {}                                              心跳（10 秒一次）
// 只接受局域网 / Tailscale / 本机来的连接；不接收任何命令，只读焦点状态。
// 需要「辅助功能」权限（系统设置 → 隐私与安全性 → 辅助功能）。

import AppKit
import ApplicationServices
import Foundation
import Network

let PORT: UInt16 = 48100
let POLL_INTERVAL = 0.12

func log(_ s: String) {
    let f = DateFormatter()
    f.dateFormat = "yyyy-MM-dd HH:mm:ss"
    print("[\(f.string(from: Date()))] \(s)")
    fflush(stdout)
}

// ---------------------------------------------------------------- 焦点

func attr(_ e: AXUIElement, _ name: String) -> AnyObject? {
    var v: AnyObject?
    return AXUIElementCopyAttributeValue(e, name as CFString, &v) == .success ? v : nil
}

func rectOf(_ e: AXUIElement) -> CGRect? {
    guard let p = attr(e, kAXPositionAttribute), let s = attr(e, kAXSizeAttribute) else { return nil }
    var pt = CGPoint.zero, sz = CGSize.zero
    AXValueGetValue(p as! AXValue, .cgPoint, &pt)
    AXValueGetValue(s as! AXValue, .cgSize, &sz)
    return CGRect(origin: pt, size: sz)
}

/// 光标（选区）所在的位置；大文本区（终端、编辑器）用它对准比用整个输入框准。
func caretRect(_ e: AXUIElement) -> CGRect? {
    guard let r = attr(e, kAXSelectedTextRangeAttribute) else { return nil }
    var out: AnyObject?
    guard AXUIElementCopyParameterizedAttributeValue(e, kAXBoundsForRangeParameterizedAttribute as CFString, r, &out) == .success,
          let v = out else { return nil }
    var rect = CGRect.zero
    AXValueGetValue(v as! AXValue, .cgRect, &rect)
    return rect.width >= 0 && rect.height > 0 ? rect : nil
}

let TEXT_ROLES: Set<String> = ["AXTextField", "AXTextArea", "AXComboBox", "AXSearchField"]

func isTextInput(_ e: AXUIElement) -> Bool {
    let role = attr(e, kAXRoleAttribute) as? String ?? ""
    if TEXT_ROLES.contains(role) { return true }
    // 网页里的 contenteditable 之类：能设值、带选区
    var settable: DarwinBoolean = false
    if AXUIElementIsAttributeSettable(e, kAXValueAttribute as CFString, &settable) == .success, settable.boolValue,
       attr(e, kAXSelectedTextRangeAttribute) != nil {
        return true
    }
    return false
}

let systemWide = AXUIElementCreateSystemWide()
var enhancedPids = Set<pid_t>()

/// Chrome / Electron 默认不对外暴露辅助功能树，打开它们的开关才拿得到网页里的输入框。
func enableAccessibility(_ app: AXUIElement) {
    var pid: pid_t = 0
    AXUIElementGetPid(app, &pid)
    if enhancedPids.contains(pid) { return }
    enhancedPids.insert(pid)
    AXUIElementSetAttributeValue(app, "AXManualAccessibility" as CFString, kCFBooleanTrue)
    AXUIElementSetAttributeValue(app, "AXEnhancedUserInterface" as CFString, kCFBooleanTrue)
}

struct FocusState: Equatable {
    var focused: Bool
    var rect: CGRect   // 相对主屏 0~1
}

let DEBUG = ProcessInfo.processInfo.environment["MF_DEBUG"] != nil
var lastDebug = ""
func debug(_ s: String) { if DEBUG && s != lastDebug { lastDebug = s; log("调试 " + s) } }

func currentFocus() -> FocusState {
    var appEl: AXUIElement? = nil
    if let appObj = attr(systemWide, kAXFocusedApplicationAttribute) {
        appEl = (appObj as! AXUIElement)
    } else if let front = NSWorkspace.shared.frontmostApplication {
        // 系统级查询拿不到时退回「最前面的应用」
        appEl = AXUIElementCreateApplication(front.processIdentifier)
    }
    guard let app = appEl else { debug("拿不到前台应用"); return FocusState(focused: false, rect: .zero) }
    enableAccessibility(app)
    guard let elObj = attr(app, kAXFocusedUIElementAttribute) else {
        debug("应用 \(NSWorkspace.shared.frontmostApplication?.localizedName ?? "?") 没有焦点元素")
        return FocusState(focused: false, rect: .zero)
    }
    let el = elObj as! AXUIElement
    debug("应用 \(NSWorkspace.shared.frontmostApplication?.localizedName ?? "?") 焦点 \(attr(el, kAXRoleAttribute) as? String ?? "?")/\(attr(el, kAXSubroleAttribute) as? String ?? "-")")
    guard isTextInput(el) else { return FocusState(focused: false, rect: .zero) }
    let screen = CGDisplayBounds(CGMainDisplayID())
    var r = rectOf(el) ?? .zero
    // 输入框比屏幕一半还高（终端、编辑器正文），改用光标附近一行
    if r.height > screen.height * 0.25, let c = caretRect(el) {
        r = CGRect(x: r.minX, y: c.minY - c.height, width: r.width, height: c.height * 3)
    }
    let n = CGRect(x: (r.minX - screen.minX) / screen.width, y: (r.minY - screen.minY) / screen.height,
                   width: r.width / screen.width, height: r.height / screen.height)
    return FocusState(focused: true, rect: n)
}

func encode(_ s: FocusState) -> String {
    if !s.focused { return "{\"f\":0}\n" }
    func f(_ v: CGFloat) -> String { String(format: "%.4f", Double(v)) }
    return "{\"f\":1,\"x\":\(f(s.rect.minX)),\"y\":\(f(s.rect.minY)),\"w\":\(f(s.rect.width)),\"h\":\(f(s.rect.height))}\n"
}

// ---------------------------------------------------------------- 网络

let queue = DispatchQueue(label: "moonlight-focus")
var clients: [ObjectIdentifier: NWConnection] = [:]
var last = FocusState(focused: false, rect: .zero)
var lastSent = ""

func allowed(_ endpoint: NWEndpoint) -> Bool {
    guard case let .hostPort(host, _) = endpoint else { return false }
    switch host {
    case .ipv4(let a):
        let b = [UInt8](a.rawValue)
        return b[0] == 127 || b[0] == 10 || (b[0] == 192 && b[1] == 168) || (b[0] == 172 && (16...31).contains(b[1]))
            || (b[0] == 100 && (64...127).contains(b[1]))   // Tailscale
    case .ipv6(let a):
        let b = [UInt8](a.rawValue)
        if a == .loopback { return true }
        if b[0] == 0xfe && (b[1] & 0xc0) == 0x80 { return true }   // fe80::/10 链路本地
        if (b[0] & 0xfe) == 0xfc { return true }                    // fc00::/7 私有（含 Tailscale fd7a:）
        if b[10] == 0xff && b[11] == 0xff && b[0...9].allSatisfy({ $0 == 0 }) {   // ::ffff:a.b.c.d
            let v4 = Array(b[12...15])
            return v4[0] == 127 || v4[0] == 10 || (v4[0] == 192 && v4[1] == 168) || (v4[0] == 172 && (16...31).contains(v4[1]))
                || (v4[0] == 100 && (64...127).contains(v4[1]))
        }
        return false
    default:
        return false
    }
}

func send(_ c: NWConnection, _ s: String) {
    c.send(content: s.data(using: .utf8), completion: .contentProcessed { err in
        if err != nil { c.cancel() }
    })
}

func broadcast(_ s: String) {
    for c in clients.values { send(c, s) }
}

let params = NWParameters.tcp
params.allowLocalEndpointReuse = true
let listener = try! NWListener(using: params, on: NWEndpoint.Port(rawValue: PORT)!)
listener.newConnectionHandler = { c in
    guard allowed(c.endpoint) else {
        log("拒绝 \(c.endpoint)")
        c.cancel()
        return
    }
    let id = ObjectIdentifier(c)
    c.stateUpdateHandler = { st in
        switch st {
        case .ready:
            clients[id] = c
            log("手机连上 \(c.endpoint)，共 \(clients.count) 个")
            send(c, encode(last))
        case .failed, .cancelled:
            if clients.removeValue(forKey: id) != nil { log("断开 \(c.endpoint)，剩 \(clients.count) 个") }
        default: break
        }
    }
    // 不收数据，但要读，对方关连接时才能察觉
    func drain() {
        c.receive(minimumIncompleteLength: 1, maximumLength: 1024) { _, _, done, err in
            if done || err != nil { c.cancel() } else { drain() }
        }
    }
    drain()
    c.start(queue: queue)
}
listener.stateUpdateHandler = { st in
    if case .failed(let e) = st { log("监听失败：\(e)"); exit(1) }
    if case .ready = st { log("监听 0.0.0.0:\(PORT)") }
}
listener.start(queue: queue)

// ---------------------------------------------------------------- 主循环

if !AXIsProcessTrusted() {
    log("⚠️ 没有辅助功能权限：系统设置 → 隐私与安全性 → 辅助功能，把 \(CommandLine.arguments[0]) 加进去并打开")
}

var lastTrustWarn = Date()
let timer = DispatchSource.makeTimerSource(queue: queue)
timer.schedule(deadline: .now(), repeating: POLL_INTERVAL)
var beat = 0
timer.setEventHandler {
    if !AXIsProcessTrusted() {
        if Date().timeIntervalSince(lastTrustWarn) > 300 { log("⚠️ 仍然没有辅助功能权限"); lastTrustWarn = Date() }
        return
    }
    let s = currentFocus()
    let line = encode(s)
    // 只在进出输入框、或矩形明显变化时发
    if line != lastSent && (s.focused != last.focused || !s.focused ||
        abs(s.rect.minX - last.rect.minX) > 0.01 || abs(s.rect.minY - last.rect.minY) > 0.01) {
        if s.focused != last.focused { log(s.focused ? "进入输入框 \(line.trimmingCharacters(in: .whitespacesAndNewlines))" : "离开输入框") }
        last = s
        lastSent = line
        broadcast(line)
    }
    beat += 1
    if beat >= Int(10 / POLL_INTERVAL) { beat = 0; broadcast("{}\n") }
}
timer.resume()

dispatchMain()
