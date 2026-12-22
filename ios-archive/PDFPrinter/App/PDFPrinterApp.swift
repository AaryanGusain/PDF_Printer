import Observation
import SwiftUI
#if DEBUG
import UIKit
#endif

@MainActor
protocol AccessProviding {
    var hasAccess: Bool { get }
    func unlockPreview()
}

struct PreviewAccessProvider: AccessProviding {
    let defaults: UserDefaults

    var hasAccess: Bool { defaults.bool(forKey: "previewAccessUnlocked") }

    func unlockPreview() { defaults.set(true, forKey: "previewAccessUnlocked") }
}

@MainActor
@Observable
final class AppAccess {
    enum Phase { case onboarding, offer, workspace }

    private let defaults: UserDefaults
    private let provider: any AccessProviding
    private(set) var phase: Phase

    init(defaults: UserDefaults, provider: any AccessProviding) {
        self.defaults = defaults
        self.provider = provider
        if provider.hasAccess {
            phase = .workspace
        } else {
            phase = defaults.bool(forKey: "finishedOnboarding") ? .offer : .onboarding
        }
    }

    func finishOnboarding() {
        defaults.set(true, forKey: "finishedOnboarding")
        phase = .offer
    }

    func enterPreview() {
        provider.unlockPreview()
        if provider.hasAccess { phase = .workspace }
    }
}

@main
struct PDFPrinterApp: App {
    @State private var access: AppAccess
    @State private var library: DocumentLibrary
    #if DEBUG
    private var testFixtureDefaults: UserDefaults?
    #endif

    init() {
        var defaults = UserDefaults.standard
        var root = URL.applicationSupportDirectory.appendingPathComponent("PDFPrinter/Library", isDirectory: true)
        #if DEBUG
        let args = ProcessInfo.processInfo.arguments
        if let flag = args.firstIndex(of: "--ui-test-session"), args.indices.contains(flag + 1),
           let identifier = UUID(uuidString: args[flag + 1]),
           let testDefaults = UserDefaults(suiteName: "PDFPrinter.UITests.\(identifier)") {
            defaults = testDefaults
            root = URL.temporaryDirectory.appendingPathComponent("TestLibrary-\(identifier)", isDirectory: true)
            if args.contains("--seed-library") { testFixtureDefaults = testDefaults }
            if args.contains("--start-unlocked") { PreviewAccessProvider(defaults: defaults).unlockPreview() }
        }
        #endif
        _library = State(initialValue: DocumentLibrary(root: root, defaults: defaults))
        _access = State(initialValue: AppAccess(defaults: defaults, provider: PreviewAccessProvider(defaults: defaults)))
    }

    #if DEBUG
    private func testDocument(in scratch: ScratchFolder) throws -> URL {
        let url = scratch.file("Sample PDF.pdf")
        let renderer = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 420, height: 550))
        try renderer.writePDF(to: url) { context in
            for page in 1...2 {
                context.beginPage()
                ("Sample document • page \(page)" as NSString).draw(
                    at: CGPoint(x: 35, y: 42), withAttributes: [.font: UIFont.systemFont(ofSize: 24)]
                )
            }
        }
        return url
    }
    #endif

    var body: some Scene {
        WindowGroup {
            Group {
                switch access.phase {
                case .onboarding:
                    OnboardingView(onFinish: access.finishOnboarding)
                case .offer:
                    OfferView(onUnlock: access.enterPreview)
                case .workspace:
                    AppWorkspace()
                }
            }
            .environment(library)
            .tint(Palette.blue)
            .task {
                await library.reload()
                #if DEBUG
                if let defaults = testFixtureDefaults, !defaults.bool(forKey: "seeded") {
                    do {
                        let scratch = try ScratchFolder()
                        let pdf = try testDocument(in: scratch)
                        try await library.add([pdf])
                        defaults.set(true, forKey: "seeded")
                    } catch {
                        assertionFailure("Could not create UI test fixture: \(error)")
                    }
                }
                #endif
            }
        }
    }
}
