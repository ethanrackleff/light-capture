#!/bin/sh
# All credential input and QR rendering happen inside this local window.
if [ "$#" -gt 1 ] || { [ "$#" -eq 1 ] && [ "$1" != "--self-test" ]; }; then
    echo "Usage: sh pair.command [--self-test]" >&2
    exit 2
fi
exec /usr/bin/swift - "$@" <<'SWIFT'
import AppKit
import CoreImage

func pairingImage(_ payload: String) -> CGImage? {
    guard let filter = CIFilter(name: "CIQRCodeGenerator") else { return nil }
    filter.setValue(Data(payload.utf8), forKey: "inputMessage")
    filter.setValue("M", forKey: "inputCorrectionLevel")
    guard let code = filter.outputImage else { return nil }
    // Use the generator's bitmap directly when the GPU renderer is unavailable.
    guard let raw = code.cgImage ?? CIContext().createCGImage(code, from: code.extent) else { return nil }
    let factor = 300 / (raw.width + 8)
    let side = (raw.width + 8) * factor
    guard factor > 0, let canvas = CGContext(data: nil, width: side, height: side,
        bitsPerComponent: 8, bytesPerRow: side, space: CGColorSpaceCreateDeviceGray(),
        bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return nil }
    canvas.interpolationQuality = .none
    canvas.setFillColor(gray: 1, alpha: 1)
    canvas.fill(CGRect(x: 0, y: 0, width: side, height: side))
    canvas.draw(raw, in: CGRect(x: 4 * factor, y: 4 * factor,
                                width: raw.width * factor, height: raw.height * factor))
    return canvas.makeImage()
}

func validToken(_ value: String) -> Bool {
    value.range(of: #"\A(?:ntn_|secret_)[A-Za-z0-9_-]{32,256}\z"#, options: .regularExpression) != nil
}

func notionPageID(_ input: String) -> String? {
    let value = input.trimmingCharacters(in: .whitespacesAndNewlines)
    let uuid = #"(?:[0-9A-Fa-f]{32}|[0-9A-Fa-f]{8}(?:-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12})"#
    func normalize(_ id: String) -> String? {
        guard id.range(of: "\\A\(uuid)\\z", options: .regularExpression) != nil else { return nil }
        return id.replacingOccurrences(of: "-", with: "").lowercased()
    }
    if let id = normalize(value) { return id }
    guard let url = URLComponents(string: value),
          ["https", "notion"].contains(url.scheme?.lowercased() ?? ""),
          let host = url.host?.lowercased(),
          ["notion.so", "notion.com", "notion.site"].contains(where: { host == $0 || host.hasSuffix("." + $0) }),
          url.user == nil, url.password == nil else { return nil }
    // When a page is open inside a database, p identifies the page. v is just a view.
    let pages = (url.queryItems ?? []).filter { $0.name == "p" }
    if !pages.isEmpty {
        guard pages.count == 1, let page = pages[0].value else { return nil }
        return normalize(page)
    }
    guard let slug = url.path.split(separator: "/").last,
          let range = slug.range(of: "(?:\\A|(?<=-))\(uuid)\\z", options: .regularExpression) else { return nil }
    return normalize(String(slug[range]))
}

func pairingPayload(page: String, token: String) -> String? {
    guard validToken(token) else { return nil }
    guard let id = notionPageID(page) else { return nil }
    return "capture:v1:\(id):\(token)"
}

if CommandLine.arguments.contains("--self-test") {
    let id = "0123456789abcdef0123456789abcdef"
    let dashed = "01234567-89AB-CDEF-0123-456789ABCDEF"
    let key = "ntn_" + String(repeating: "a", count: 48)
    let base = "https://www.notion.so/"
    let other = String(repeating: "1", count: 32)
    for page in [id, "  \(dashed)\n", "\(base)Workspace/Ideas-\(id)?pvs=4#\(other)",
                 "https://app.notion.com/\(dashed)/", "https://demo.notion.site/My-Notes-\(id)",
                 "notion://www.notion.so/\(id)", "\(base)\(other)?v=\(other)&p=\(id)"] {
        precondition(pairingPayload(page: page, token: key) == "capture:v1:\(id):\(key)")
    }
    for page in ["", key, id + "0", "Notes-" + id, "\(base)notes?v=\(id)", "\(base)\(id)?p=bad",
                 "https://notion.so.example.org/\(id)", "https://example.org/\(id)"] {
        precondition(pairingPayload(page: page, token: key) == nil)
    }
    for token in ["", "ntn_short", key + "\n", key + ":malformed"] {
        precondition(pairingPayload(page: id, token: token) == nil)
    }
    precondition(validToken("secret_" + String(repeating: "a", count: 32)))
    precondition(pairingImage("capture:v1:\(id):\(key)") != nil)
    print("Pairing checks passed.")
    exit(0)
}

final class Pairing: NSObject, NSApplicationDelegate, NSWindowDelegate, NSTextFieldDelegate {
    let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 464, height: 500),
                          styleMask: [.titled, .closable], backing: .buffered, defer: false)
    let page = NSTextField()
    let field = NSSecureTextField()
    let feedback = NSTextField(labelWithString: "The code gives access to your connection.")
    let image = NSImageView()
    let countdown = NSTextField(labelWithString: "")
    var expiry: Date?
    var timer: Timer?

    func applicationDidFinishLaunching(_ notification: Notification) {
        // A standalone Swift script has no default menu for keyboard shortcuts.
        let menu = NSMenu()
        let appMenu = NSMenu()
        appMenu.addItem(withTitle: "Quit", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        menu.addItem(withTitle: "Capture", action: nil, keyEquivalent: "").submenu = appMenu
        let edit = NSMenu(title: "Edit")
        edit.addItem(withTitle: "Paste", action: #selector(NSText.paste(_:)), keyEquivalent: "v")
        edit.addItem(withTitle: "Select All", action: #selector(NSText.selectAll(_:)), keyEquivalent: "a")
        menu.addItem(withTitle: "Edit", action: nil, keyEquivalent: "").submenu = edit
        NSApp.mainMenu = menu

        window.title = "Capture"
        window.delegate = self
        window.isReleasedWhenClosed = false
        window.sharingType = .none
        window.isRestorable = false
        window.center()
        page.placeholderString = "Notion page link or page ID"
        field.placeholderString = "Internal connection token (ntn_… or secret_…)"
        for input in [page, field] {
            input.controlSize = .large
            input.delegate = self
            input.widthAnchor.constraint(equalToConstant: 376).isActive = true
        }
        feedback.font = .systemFont(ofSize: 13)
        feedback.textColor = .secondaryLabelColor
        let title = NSTextField(labelWithString: "Connect to Notion")
        title.font = .systemFont(ofSize: 26, weight: .semibold)
        let prompt = "Copy the link to your destination page in Notion. Then paste the token for a connection with insert access to that page."
        let instructions = NSTextField(wrappingLabelWithString:
            prompt + " This Mac creates the code offline. Turn off screen sharing first.")
        instructions.widthAnchor.constraint(equalToConstant: 376).isActive = true
        instructions.alignment = .center
        instructions.font = .systemFont(ofSize: 15)
        let submit = NSButton(title: "Show QR Code", target: self, action: #selector(showCode))
        submit.keyEquivalent = "\r"
        submit.controlSize = .large
        render([title, instructions, page, field, submit, feedback])
        window.makeKeyAndOrderFront(nil)
        window.makeFirstResponder(page)
        NSApp.activate(ignoringOtherApps: true)
    }

    func render(_ views: [NSView]) {
        let container = NSView(frame: window.contentLayoutRect)
        let stack = NSStackView(views: views)
        stack.orientation = .vertical
        stack.alignment = .centerX
        stack.spacing = 18
        stack.translatesAutoresizingMaskIntoConstraints = false
        container.addSubview(stack)
        stack.centerXAnchor.constraint(equalTo: container.centerXAnchor).isActive = true
        stack.centerYAnchor.constraint(equalTo: container.centerYAnchor).isActive = true
        window.contentView = container
    }

    func controlTextDidChange(_ notification: Notification) {
        let token = field.stringValue.trimmingCharacters(in: .whitespacesAndNewlines)
        feedback.stringValue = "The code gives access to your connection."
        guard validToken(token) else { return }
        if notification.object as? NSTextField === field {
            // Clear only this pasted credential, leaving unrelated clipboard contents alone.
            let board = NSPasteboard.general
            let change = board.changeCount
            if board.string(forType: .string)?.trimmingCharacters(in: .whitespacesAndNewlines) == token,
               board.changeCount == change {
                board.clearContents()
            }
        }
        if notionPageID(page.stringValue) != nil {
            feedback.stringValue = "Ready. Show the code when your phone is ready."
        }
        timer?.invalidate()
        timer = Timer.scheduledTimer(timeInterval: 600, target: self,
                                     selector: #selector(quit), userInfo: nil, repeats: false)
    }

    @objc func showCode() {
        let token = field.stringValue.trimmingCharacters(in: .whitespacesAndNewlines)
        guard validToken(token) else {
            feedback.stringValue = "Paste just the token starting with ntn_ or secret_."
            window.makeFirstResponder(field)
            return
        }
        guard let payload = pairingPayload(page: page.stringValue, token: token) else {
            feedback.stringValue = "Use Copy link on the Notion page or paste its page ID."
            window.makeFirstResponder(page)
            return
        }
        field.stringValue = ""
        guard let bitmap = pairingImage(payload) else {
            feedback.stringValue = "Couldn’t make a QR code. Paste the token again."
            return
        }
        page.stringValue = ""
        timer?.invalidate()
        image.image = NSImage(cgImage: bitmap, size: NSSize(width: bitmap.width, height: bitmap.height))
        image.imageScaling = .scaleNone
        let title = NSTextField(labelWithString: "Scan in Capture on your phone")
        title.font = .systemFont(ofSize: 20, weight: .semibold)
        let done = NSButton(title: "Hide and Quit", target: self, action: #selector(quit))
        done.keyEquivalent = "\r"
        expiry = Date().addingTimeInterval(90)
        update()
        render([title, image, countdown, done])
        timer = Timer.scheduledTimer(timeInterval: 1, target: self,
                                     selector: #selector(update), userInfo: nil, repeats: true)
    }

    @objc func update() {
        let remaining = Int(ceil(expiry?.timeIntervalSinceNow ?? 0))
        if remaining <= 0 { quit(); return }
        countdown.stringValue = "Code hides in \(remaining) seconds"
    }

    @objc func quit() {
        timer?.invalidate()
        image.image = nil
        field.stringValue = ""
        NSApp.terminate(nil)
    }

    func applicationDidResignActive(_ notification: Notification) {
        if image.image != nil { quit() }
    }

    func windowWillClose(_ notification: Notification) { quit() }
}

let app = NSApplication.shared
let pairing = Pairing()
app.delegate = pairing
app.setActivationPolicy(.regular)
app.run()
SWIFT
