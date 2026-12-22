import PDFKit
import SwiftUI
import UIKit

@MainActor
enum AirPrint {
    static func present(_ url: URL, retaining temporaryFiles: ScratchFolder? = nil,
                        onError: @escaping (Error) -> Void) throws {
        guard UIPrintInteractionController.isPrintingAvailable else { throw DocumentError.printingUnavailable }
        if DocumentKind(url: url) == .pdf {
            let document = try DocumentProcessor.readPDF(url)
            guard document.allowsPrinting else { throw DocumentError.restrictedPDF }
        }
        let printable: Any
        if UIPrintInteractionController.canPrint(url) {
            printable = url
        } else if DocumentKind(url: url) == .image {
            printable = try DocumentProcessor.imagePreview(url, maximum: 2800)
        } else {
            throw DocumentError.unsupportedFile
        }

        let controller = UIPrintInteractionController.shared
        let info = UIPrintInfo(dictionary: nil)
        info.jobName = url.deletingPathExtension().lastPathComponent
        info.outputType = DocumentKind(url: url) == .image ? .photo : .general
        controller.printInfo = info
        controller.printingItem = printable

        let didPresent = controller.present(animated: true) { controller, _, error in
            withExtendedLifetime(temporaryFiles) {
                controller.printingItem = nil
                if let error { onError(error) }
            }
        }
        if !didPresent {
            controller.printingItem = nil
            throw DocumentError.printingUnavailable
        }
    }
}

struct PrinterSetupView: View {
    @AppStorage("savedPrinterURL") private var savedURL = ""
    @AppStorage("savedPrinterName") private var savedName = ""
    @State private var picker: UIPrinterPickerController?
    @State private var notice: UserNotice?
    @State private var justSelected = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                PrinterIllustration(confirmed: justSelected)
                VStack(alignment: .leading, spacing: 8) {
                    if savedName.isEmpty {
                        SectionTitle(title: "Choose an AirPrint printer")
                        Text("Connect your iPhone and printer to the same Wi-Fi network, then open the iOS printer picker.")
                    } else {
                        SectionTitle(title: savedName)
                        Text(justSelected ? "Printer selected. You can change the destination in the iOS print sheet."
                             : "Saved printer. Open the iOS picker to choose a different one.")
                    }
                }
                .foregroundStyle(.secondary)
                PrimaryButton(title: savedName.isEmpty ? "Choose printer" : "Change printer", icon: "printer") {
                    choose()
                }
                .disabled(picker != nil)
                if !savedName.isEmpty {
                    Button("Remove saved printer", role: .destructive) {
                        savedURL = ""
                        savedName = ""
                        justSelected = false
                    }
                    .frame(maxWidth: .infinity, minHeight: 44)
                }
            }
            .padding(20)
        }
        .background(Palette.canvas.ignoresSafeArea())
        .navigationTitle("Set Up Printer")
        .navigationBarTitleDisplayMode(.inline)
        .documentNotice($notice)
    }

    private func choose() {
        guard UIPrintInteractionController.isPrintingAvailable else {
            notice = UserNotice(DocumentError.printingUnavailable)
            return
        }
        let previous = URL(string: savedURL).flatMap { $0.scheme == nil ? nil : UIPrinter(url: $0) }
        let selection = UIPrinterPickerController(initiallySelectedPrinter: previous)
        picker = selection
        let didPresent = selection.present(animated: true) { controller, selected, error in
            picker = nil
            if let error {
                notice = UserNotice(error, title: "Printer picker")
            } else if selected, let printer = controller.selectedPrinter {
                savedURL = printer.url.absoluteString
                savedName = printer.displayName
                justSelected = true
            }
        }
        if !didPresent {
            picker = nil
            notice = UserNotice(DocumentError.printingUnavailable)
        }
    }
}

struct FileShareSheet: UIViewControllerRepresentable {
    let files: [URL]
    var temporaryFiles: ScratchFolder? = nil

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let controller = UIActivityViewController(activityItems: files, applicationActivities: nil)
        let folder = temporaryFiles
        controller.completionWithItemsHandler = { _, _, _, _ in withExtendedLifetime(folder) {} }
        return controller
    }

    func updateUIViewController(_ uiViewController: UIActivityViewController, context: Context) {}
}

struct ShareRequest: Identifiable {
    let id = UUID()
    let files: [URL]
    var temporaryFiles: ScratchFolder? = nil
}

extension View {
    func fileShare(_ request: Binding<ShareRequest?>) -> some View {
        sheet(item: request) { item in
            FileShareSheet(files: item.files, temporaryFiles: item.temporaryFiles)
        }
    }
}
