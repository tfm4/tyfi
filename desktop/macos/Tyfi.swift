import Cocoa
import WebKit
import Darwin

// Native shell only: authentication and financial data stay in the existing local app.
@MainActor
final class TyfiApp: NSObject, NSApplicationDelegate, NSWindowDelegate, WKNavigationDelegate, WKUIDelegate, WKDownloadDelegate {
    private var window: NSWindow!
    private var webView: WKWebView!
    private var status: NSTextField!
    private var progress: NSProgressIndicator!
    private var retryButton: NSButton!
    private var loading: NSView!
    private var starting = false
    private let smokeTest = CommandLine.arguments.contains("--smoke-test")
    private var home = URL(string: "http://127.0.0.1:8080")!
    private var supervisor: Process?
    private var controlURL: URL?
    private var quitting = false
    private var standalone: Bool { Bundle.main.url(forResource: "standalone", withExtension: "jar") != nil }
    private lazy var dataDirectory: URL = {
        if let argument = CommandLine.arguments.first(where: { $0.hasPrefix("--standalone-data=") }) { return URL(fileURLWithPath: String(argument.dropFirst("--standalone-data=".count))) }
        let manager = FileManager.default
        let support = manager.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        let current = support.appendingPathComponent("Tyfi", isDirectory: true)
        let previous = support.appendingPathComponent("Hearth", isDirectory: true)
        if !manager.fileExists(atPath: current.path), manager.fileExists(atPath: previous.path) {
            return previous
        }
        return current
    }()

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.appearance = NSAppearance(named: .darkAqua)
        makeMenu()
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        webView = WKWebView(frame: .zero, configuration: config)
        webView.underPageBackgroundColor = NSColor(calibratedRed: 0.067, green: 0.106, blue: 0.094, alpha: 1)
        webView.navigationDelegate = self
        webView.uiDelegate = self
        webView.allowsBackForwardNavigationGestures = true
        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 1280, height: 850), styleMask: [.titled, .closable, .miniaturizable, .resizable], backing: .buffered, defer: false)
        window.title = "Tyfi — Household Finance"
        window.backgroundColor = NSColor(calibratedRed: 0.067, green: 0.106, blue: 0.094, alpha: 1)
        window.minSize = NSSize(width: 820, height: 640)
        window.isReleasedWhenClosed = false
        window.delegate = self
        window.center()
        window.setFrameAutosaveName("TyfiMainWindow")
        let root = NSView()
        window.contentView = root
        webView.translatesAutoresizingMaskIntoConstraints = false
        root.addSubview(webView)
        NSLayoutConstraint.activate([webView.leadingAnchor.constraint(equalTo: root.leadingAnchor), webView.trailingAnchor.constraint(equalTo: root.trailingAnchor), webView.topAnchor.constraint(equalTo: root.topAnchor), webView.bottomAnchor.constraint(equalTo: root.bottomAnchor)])
        loading = NSView()
        loading.wantsLayer = true
        loading.layer?.backgroundColor = NSColor(calibratedRed: 0.067, green: 0.106, blue: 0.094, alpha: 1).cgColor
        loading.translatesAutoresizingMaskIntoConstraints = false
        root.addSubview(loading)
        NSLayoutConstraint.activate([loading.leadingAnchor.constraint(equalTo: root.leadingAnchor), loading.trailingAnchor.constraint(equalTo: root.trailingAnchor), loading.topAnchor.constraint(equalTo: root.topAnchor), loading.bottomAnchor.constraint(equalTo: root.bottomAnchor)])
        let title = NSTextField(labelWithString: "tyfi.")
        title.font = NSFont(name: "Georgia-Bold", size: 52)
        title.textColor = NSColor(calibratedRed: 0.584, green: 0.788, blue: 0.686, alpha: 1)
        status = NSTextField(wrappingLabelWithString: "Starting your local household workspace…")
        status.alignment = .center
        status.maximumNumberOfLines = 5
        status.preferredMaxLayoutWidth = 470
        progress = NSProgressIndicator()
        progress.style = .spinning
        progress.startAnimation(nil)
        retryButton = NSButton(title: "Try again", target: self, action: #selector(start))
        retryButton.isHidden = true
        let stack = NSStackView(views: [title, progress, status, retryButton])
        stack.orientation = .vertical
        stack.alignment = .centerX
        stack.spacing = 22
        stack.translatesAutoresizingMaskIntoConstraints = false
        loading.addSubview(stack)
        NSLayoutConstraint.activate([stack.centerXAnchor.constraint(equalTo: loading.centerXAnchor), stack.centerYAnchor.constraint(equalTo: loading.centerYAnchor), stack.widthAnchor.constraint(lessThanOrEqualToConstant: 500)])
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
        start()
    }

    private func makeMenu() {
        let bar = NSMenu()
        let appItem = NSMenuItem()
        bar.addItem(appItem)
        let appMenu = NSMenu()
        appItem.submenu = appMenu
        appMenu.addItem(withTitle: "About Tyfi", action: #selector(about), keyEquivalent: "")
        if standalone {
            appMenu.addItem(withTitle: "Configure My Plaid Access…", action: #selector(configurePlaid), keyEquivalent: "")
            appMenu.addItem(withTitle: "Back Up Now", action: #selector(backupNow), keyEquivalent: "")
            appMenu.addItem(withTitle: "Restore or Import Encrypted Backup…", action: #selector(restoreBackup), keyEquivalent: "")
            appMenu.addItem(withTitle: "Reset Household Password…", action: #selector(resetPassword), keyEquivalent: "")
            appMenu.addItem(withTitle: "Show Data and Backups", action: #selector(showData), keyEquivalent: "")
        }
        appMenu.addItem(.separator())
        appMenu.addItem(withTitle: "Quit Tyfi", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        let edit = NSMenuItem(title: "Edit", action: nil, keyEquivalent: "")
        let editMenu = NSMenu(title: "Edit")
        for (title, action, key) in [("Undo", "undo:", "z"), ("Cut", "cut:", "x"), ("Copy", "copy:", "c"), ("Paste", "paste:", "v"), ("Select All", "selectAll:", "a")] {
            editMenu.addItem(withTitle: title, action: Selector(action), keyEquivalent: key)
        }
        edit.submenu = editMenu
        bar.addItem(edit)
        let view = NSMenuItem(title: "View", action: nil, keyEquivalent: "")
        let viewMenu = NSMenu(title: "View")
        viewMenu.addItem(withTitle: "Reload Dashboard", action: #selector(reload), keyEquivalent: "r")
        viewMenu.addItem(withTitle: "Open in Browser", action: #selector(openBrowser), keyEquivalent: "")
        view.submenu = viewMenu
        bar.addItem(view)
        NSApp.mainMenu = bar
    }

    @objc private func about() {
        let alert = NSAlert()
        alert.messageText = "Tyfi \(Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "")"
        alert.informativeText = standalone ? "Local household finance. Java and PostgreSQL are bundled; Docker is not required. Data stays in your Application Support folder. Quitting stops local services; automatic backups run while Tyfi is open." : "Local household finance. Your accounts, login, data and backups remain on this computer. Closing Tyfi leaves Docker services running."
        alert.runModal()
    }
    @objc private func reload() { webView.reload() }
    @objc private func openBrowser() { NSWorkspace.shared.open(home) }

    @objc private func start() {
        guard !starting else { return }
        starting = true
        if standalone { startStandalone(); return }
        loading.isHidden = false
        retryButton.isHidden = true
        progress.startAnimation(nil)
        status.stringValue = "Starting your local household workspace…\nDocker Desktop may take a moment to wake up."
        guard let launcher = Bundle.main.url(forResource: "start-services", withExtension: "sh") else { showFailure("The desktop launcher is incomplete. Reinstall Tyfi from the project."); return }
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/bin/sh")
        process.arguments = [launcher.path]
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        // A launcher failure never prints database passwords or financial records.
        process.terminationHandler = { finished in
            let code = finished.terminationStatus
            Task { @MainActor in
                self.starting = false
                if code == 0 { self.webView.load(URLRequest(url: self.home)) }
                else {
                    let message: String
                    switch code {
                    case 10: message = "Tyfi’s project folder could not be found. Reinstall the desktop app after moving the project."
                    case 11: message = "Docker Desktop is not installed. Install it, then try again."
                    case 12: message = "Docker Desktop did not become ready. Open Docker Desktop, finish any setup it requests, then try again."
                    case 13: message = "Local secrets are missing. Run python3 scripts/setup.py in the Tyfi project, then try again."
                    case 15: message = "The local services did not become healthy. Check Docker Desktop and the project’s Compose status, then try again."
                    default: message = "The local workspace could not start. Check Docker Desktop and the project’s setup instructions, then try again."
                    }
                    self.showFailure(message)
                }
            }
        }
        do { try process.run() } catch { showFailure("The local service launcher could not run. Reinstall the desktop app and try again.") }
    }
    private func choosePassword(title: String) -> String? {
        let alert = NSAlert(); alert.messageText = title
        alert.informativeText = "Username: household. Choose 14 or more characters (at most 72 UTF-8 bytes). Your login stays on this computer."
        alert.addButton(withTitle: "Save password"); alert.addButton(withTitle: "Cancel")
        let first = NSSecureTextField(frame: NSRect(x: 0, y: 40, width: 360, height: 26)); first.placeholderString = "Household password"
        let second = NSSecureTextField(frame: NSRect(x: 0, y: 0, width: 360, height: 26)); second.placeholderString = "Confirm password"
        let box = NSView(frame: NSRect(x: 0, y: 0, width: 360, height: 72)); box.addSubview(first); box.addSubview(second); alert.accessoryView = box
        while alert.runModal() == .alertFirstButtonReturn {
            let value = first.stringValue
            if value == second.stringValue && value == value.trimmingCharacters(in: .whitespacesAndNewlines) && value.count >= 14 && value.utf8.count <= 72 { return value }
            alert.informativeText = "Passwords must match, contain 14+ characters, have no surrounding spaces, and fit 72 UTF-8 bytes."
        }
        return nil
    }
    private func startStandalone() {
        do {
            let folder = dataDirectory
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
            let secrets = folder.appendingPathComponent("secrets", isDirectory: true)
            try FileManager.default.createDirectory(at: secrets, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
            let password = secrets.appendingPathComponent("household_password")
            if !FileManager.default.fileExists(atPath: password.path) {
                if smokeTest { showFailure("Smoke test needs its isolated test password file."); return }
                guard let value = choosePassword(title: "Welcome to Tyfi") else { NSApp.terminate(nil); return }
                try value.write(to: password, atomically: true, encoding: .utf8)
                try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: password.path)
            }
            loading.isHidden = false; retryButton.isHidden = true; progress.startAnimation(nil)
            status.stringValue = "Preparing your private local workspace…"
            guard let resources = Bundle.main.resourceURL else { throw NSError(domain: "Tyfi", code: 1) }
            let process = Process(); supervisor = process
            process.executableURL = resources.appendingPathComponent("java/bin/java")
            process.arguments = ["-Xmx768m", "--add-modules", "jdk.httpserver", "-cp", resources.appendingPathComponent("standalone.jar").path, "local.household.desktop.Standalone", resources.path, folder.path]
            process.standardOutput = FileHandle.nullDevice; process.standardError = FileHandle.nullDevice
            process.terminationHandler = { _ in Task { @MainActor in
                if self.quitting { NSApp.reply(toApplicationShouldTerminate: true) }
                else { self.showFailure("The local workspace stopped. Your data remains saved. Retry, or use Show Data and Backups to locate recovery material.") }
            }}
            try process.run(); pollStandalone(attempt: 0)
        } catch { showFailure("Tyfi could not initialize its private data folder or bundled runtime. Your existing files have been preserved.") }
    }
    private func pollStandalone(attempt: Int) {
        guard !quitting else { return }
        let address = dataDirectory.appendingPathComponent("runtime/address")
        if let text = try? String(contentsOf: address, encoding: .utf8) {
            let lines = text.split(separator: "\n")
            if lines.count == 2, let appURL = URL(string: String(lines[0])), let ctl = URL(string: String(lines[1])), appURL.host == "127.0.0.1", ctl.host == "127.0.0.1", appURL.scheme == "http", ctl.scheme == "http", appURL.port != nil, ctl.port != nil {
                home = appURL; controlURL = ctl; starting = false; webView.load(URLRequest(url: home)); return
            }
        }
        if supervisor?.isRunning == true && attempt < 240 { DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { self.pollStandalone(attempt: attempt + 1) } }
        else { showFailure("The local workspace did not become ready. Data and backups remain in your household data folder. Use Retry after closing another copy of Tyfi.") }
    }
    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        if let process = supervisor, process.isRunning {
            quitting = true; process.terminate()
            DispatchQueue.main.asyncAfter(deadline: .now() + 35) { if self.quitting { NSApp.reply(toApplicationShouldTerminate: true) } }
            return .terminateLater
        }
        return .terminateNow
    }
    @objc private func showData() { NSWorkspace.shared.open(dataDirectory) }
    private func maintenance(_ path: String, fields: [String: String] = [:]) {
        guard let base = controlURL, let token = try? String(contentsOf: dataDirectory.appendingPathComponent("secrets/control_token"), encoding: .utf8) else { return }
        var request = URLRequest(url: base.appendingPathComponent(path)); request.httpMethod = "POST"; request.timeoutInterval = 300
        request.setValue(token.trimmingCharacters(in: .whitespacesAndNewlines), forHTTPHeaderField: "X-Tyfi-Control")
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.httpBody = fields.sorted(by: { $0.key < $1.key }).map { key, value in "\(key.addingPercentEncoding(withAllowedCharacters: .alphanumerics)!)=\(value.addingPercentEncoding(withAllowedCharacters: .alphanumerics)!)" }.joined(separator: "&").data(using: .utf8)
        URLSession.shared.dataTask(with: request) { data, response, error in Task { @MainActor in
            let alert = NSAlert(); alert.messageText = (response as? HTTPURLResponse)?.statusCode == 200 ? "Tyfi maintenance complete" : "Tyfi maintenance needs attention"
            alert.informativeText = data.flatMap { String(data: $0, encoding: .utf8) } ?? "The local operation could not complete. Existing recovery files remain saved."
            alert.runModal(); if (response as? HTTPURLResponse)?.statusCode == 200 { self.webView.reload() }
        }}.resume()
    }
    @objc private func configurePlaid() {
        let alert = NSAlert(); alert.messageText = "Use your own Plaid production access"
        alert.informativeText = "Optional: CSV and manual entry need no provider account. Enter credentials from your own approved Plaid project. Charges and institution access depend on that project. Never use another household’s secret. Saving restarts local services and signs you out. Existing Plaid connections must be disconnected before changing credentials."
        let panel = NSView(frame: NSRect(x: 0, y: 0, width: 380, height: 100))
        let id = NSTextField(frame: NSRect(x: 0, y: 60, width: 380, height: 26)); id.placeholderString = "Production client ID"
        let secret = NSSecureTextField(frame: NSRect(x: 0, y: 20, width: 380, height: 26)); secret.placeholderString = "Production secret"
        panel.addSubview(id); panel.addSubview(secret); alert.accessoryView = panel
        alert.addButton(withTitle: "Save my credentials"); alert.addButton(withTitle: "Cancel")
        if alert.runModal() == .alertFirstButtonReturn { maintenance("plaid", fields: ["clientId": id.stringValue, "secret": secret.stringValue]) }
    }
    @objc private func backupNow() { maintenance("backup") }
    @objc private func resetPassword() { if let password = choosePassword(title: "Reset this household’s password") { maintenance("password", fields: ["password": password]) } }
    private func chooseFile(_ message: String) -> URL? { let panel = NSOpenPanel(); panel.message = message; panel.canChooseDirectories = false; panel.allowsMultipleSelection = false; return panel.runModal() == .OK ? panel.url : nil }
    @objc private func restoreBackup() {
        let alert = NSAlert(); alert.messageText = "Restore or import a trusted Tyfi backup?"
        alert.informativeText = "This replaces this installation’s financial records and login with the backup’s contents. Tyfi first saves an encrypted recovery backup. Choose the backup file, its backup_key, and the original token_key to preserve provider-token access. Never import an untrusted database backup."
        alert.addButton(withTitle: "Choose backup files"); alert.addButton(withTitle: "Cancel")
        guard alert.runModal() == .alertFirstButtonReturn,
            let backup = chooseFile("Select the encrypted household backup"),
            let key = chooseFile("Select the backup_key used to encrypt this backup"),
            let token = chooseFile("Select the original token_key for this household") else { return }
        maintenance("restore", fields: ["confirmation": "RESTORE_HOUSEHOLD", "backup": backup.path, "key": key.path, "tokenKey": token.path])
    }

    private func showFailure(_ message: String) {
        if smokeTest { fputs("Native startup failed.\n", stderr); exit(1) }
        starting = false
        loading.isHidden = false
        progress.stopAnimation(nil)
        status.stringValue = message
        retryButton.isHidden = false
    }
    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        loading.isHidden = true
        if smokeTest { verifyContent(attempt: 0) }
    }
    private func verifyContent(attempt: Int) {
        webView.evaluateJavaScript("document.title.includes('Tyfi') && document.querySelector('#root')?.children.length > 0 && getComputedStyle(document.documentElement).backgroundColor === 'rgb(17, 27, 24)' && getComputedStyle(document.documentElement).colorScheme === 'dark'") { value, error in
            if value as? Bool == true { print("Native WebKit dashboard smoke test passed."); NSApplication.shared.terminate(nil) }
            else if attempt < 20 { DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { self.verifyContent(attempt: attempt + 1) } }
            else { fputs("Native WebKit content did not render.\n", stderr); exit(1) }
        }
    }
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { if (error as NSError).code != NSURLErrorCancelled { showFailure("The local dashboard could not be reached. Try again to restart the workspace.") } }
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { webView.reload() }
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool { window.makeKeyAndOrderFront(nil); return true }
    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { true }

    private func isLocal(_ url: URL) -> Bool { url.scheme == "http" && url.host == "127.0.0.1" && url.port == home.port && url.user == nil && url.password == nil }
    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        guard let url = action.request.url else { decisionHandler(.cancel); return }
        let local = isLocal(url)
        let localBlob = url.scheme == "blob" && URL(string: String(url.absoluteString.dropFirst(5))).map(isLocal) == true
        if local || localBlob {
            decisionHandler(action.shouldPerformDownload ? .download : .allow)
        } else {
            if action.navigationType == .linkActivated && url.scheme == "https" { NSWorkspace.shared.open(url) }
            decisionHandler(.cancel)
        }
    }
    func webView(_ webView: WKWebView, decidePolicyFor response: WKNavigationResponse, decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void) {
        let attachment = (response.response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Content-Disposition")?.lowercased().hasPrefix("attachment") == true
        decisionHandler(attachment || !response.canShowMIMEType ? .download : .allow)
    }
    func webView(_ webView: WKWebView, navigationAction: WKNavigationAction, didBecome download: WKDownload) { download.delegate = self }
    func webView(_ webView: WKWebView, navigationResponse: WKNavigationResponse, didBecome download: WKDownload) { download.delegate = self }
    func download(_ download: WKDownload, decideDestinationUsing response: URLResponse, suggestedFilename: String, completionHandler: @escaping (URL?) -> Void) {
        let panel = NSSavePanel()
        panel.title = "Export financial records"
        panel.nameFieldStringValue = (suggestedFilename as NSString).lastPathComponent
        panel.beginSheetModal(for: window) { result in
            guard result == .OK, let url = panel.url else { completionHandler(nil); return }
            // WebKit requires a new destination. Never silently replace existing financial exports.
            if FileManager.default.fileExists(atPath: url.path) {
                completionHandler(nil)
                let alert = NSAlert()
                alert.messageText = "Choose a new export filename"
                alert.informativeText = "That file already exists. Export again with a different name to preserve it."
                alert.beginSheetModal(for: self.window)
            } else { completionHandler(url) }
        }
    }
    func download(_ download: WKDownload, didFailWithError error: Error, resumeData: Data?) {
        if (error as NSError).code == NSURLErrorCancelled { return }
        let alert = NSAlert(); alert.messageText = "Export could not finish"; alert.informativeText = "Try again and choose a writable destination."; alert.beginSheetModal(for: window)
    }
    func webView(_ webView: WKWebView, runOpenPanelWith parameters: WKOpenPanelParameters, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping ([URL]?) -> Void) {
        let panel = NSOpenPanel(); panel.canChooseFiles = true; panel.canChooseDirectories = false; panel.allowsMultipleSelection = parameters.allowsMultipleSelection
        panel.beginSheetModal(for: window) { result in completionHandler(result == .OK ? panel.urls : nil) }
    }
    func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping () -> Void) {
        let alert = NSAlert(); alert.messageText = "Tyfi"; alert.informativeText = message; alert.beginSheetModal(for: window) { _ in completionHandler() }
    }
    func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (Bool) -> Void) {
        let alert = NSAlert(); alert.messageText = "Tyfi"; alert.informativeText = message; alert.addButton(withTitle: "Continue"); alert.addButton(withTitle: "Cancel"); alert.beginSheetModal(for: window) { result in completionHandler(result == .alertFirstButtonReturn) }
    }
    func webView(_ webView: WKWebView, runJavaScriptTextInputPanelWithPrompt prompt: String, defaultText: String?, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (String?) -> Void) {
        let alert = NSAlert(); alert.messageText = "Tyfi"; alert.informativeText = prompt; alert.addButton(withTitle: "Save"); alert.addButton(withTitle: "Cancel")
        let input = NSTextField(string: defaultText ?? ""); input.frame = NSRect(x: 0, y: 0, width: 360, height: 26); alert.accessoryView = input
        alert.beginSheetModal(for: window) { result in completionHandler(result == .alertFirstButtonReturn ? input.stringValue : nil) }
    }
}

@main
struct TyfiMain {
    @MainActor static func main() {
        umask(0o077)
        let application = NSApplication.shared
        let delegate = TyfiApp()
        application.setActivationPolicy(.regular)
        application.delegate = delegate
        withExtendedLifetime(delegate) { application.run() }
    }
}
