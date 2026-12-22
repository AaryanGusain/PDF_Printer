import ImageIO
import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

enum WorkflowMode: String, Hashable {
    case open, print, imagesToPDF, pdfToImages, editPDF

    var title: String {
        switch self {
        case .open: "Open a File"
        case .print: "Print"
        case .imagesToPDF: "Images to PDF"
        case .pdfToImages: "PDF to Images"
        case .editPDF: "Edit PDF"
        }
    }

    var description: String {
        switch self {
        case .open: "Choose a PDF or photo."
        case .print: "Choose what you want to print."
        case .imagesToPDF: "Select images in the order you want them to appear."
        case .pdfToImages: "Choose a PDF to save its pages as JPEGs."
        case .editPDF: "Choose the PDF you want to edit."
        }
    }

    var acceptsImages: Bool { self == .open || self == .print || self == .imagesToPDF }
    var multiple: Bool { self == .imagesToPDF }

    var types: [UTType] {
        switch self {
        case .open, .print: [.pdf, .image]
        case .imagesToPDF: [.image]
        case .pdfToImages, .editPDF: [.pdf]
        }
    }

    func accepts(_ kind: DocumentKind) -> Bool {
        kind == .image ? acceptsImages : self != .imagesToPDF
    }
}

enum PhotoImport {
    static func load(_ items: [PhotosPickerItem], into scratch: ScratchFolder) async throws -> [URL] {
        guard !items.isEmpty else { throw DocumentError.emptySelection }
        var files: [URL] = []
        for (index, item) in items.enumerated() {
            try Task.checkCancellation()
            guard let bytes = try await item.loadTransferable(type: Data.self),
                  let source = CGImageSourceCreateWithData(bytes as CFData, nil),
                  let identifier = CGImageSourceGetType(source),
                  let type = UTType(identifier as String),
                  let filenameExtension = type.preferredFilenameExtension else {
                throw DocumentError.unreadableFile
            }
            let base = items.count == 1 ? DocumentName.dated("Photo") : "Photo \(index + 1)"
            let url = scratch.file("\(base).\(filenameExtension)")
            try bytes.write(to: url, options: .atomic)
            files.append(url)
        }
        return files
    }
}

struct SourceWorkflow: View {
    private enum Input {
        case library([LibraryItem]), files([URL]), photos([PhotosPickerItem])
    }

    private enum Output: Hashable {
        case document(LibraryItem), editor(LibraryItem), images([LibraryItem])
    }

    @Environment(\.dismiss) private var dismiss
    @Environment(DocumentLibrary.self) private var library
    @State private var filePicker = false
    @State private var libraryPicker = false
    @State private var pickedItems: [LibraryItem] = []
    @State private var photos: [PhotosPickerItem] = []
    @State private var task: Task<Void, Never>?
    @State private var notice: UserNotice?
    @State private var output: Output?
    @State private var ranPreset = false
    let mode: WorkflowMode
    var preset: LibraryItem? = nil

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 10) {
                    if let preset {
                        DocumentRow(item: preset, bordered: true)
                        PrimaryButton(title: mode.title) { run(.library([preset])) }
                            .padding(.top, 8)
                    } else {
                        sourceOptions
                    }
                }
                .padding(20)
            }
            .background(Palette.canvas.ignoresSafeArea())
            .navigationTitle(mode.title)
            .navigationBarTitleDisplayMode(.inline)
            .disabled(task != nil)
            .overlay {
                if task != nil {
                    WorkOverlay(title: mode == .print ? "Preparing to print…" : "Preparing files…") { task?.cancel() }
                }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Done") {
                        task?.cancel()
                        dismiss()
                    }
                }
            }
            .navigationDestination(item: $output) { destination in
                switch destination {
                case .document(let item): DocumentDetail(item: item)
                case .editor(let item): PDFEditor(item: item)
                case .images(let files): ImageResultsView(files: files)
                }
            }
        }
        .interactiveDismissDisabled(task != nil)
        .fileImporter(isPresented: $filePicker, allowedContentTypes: mode.types, allowsMultipleSelection: mode.multiple) { result in
            switch result {
            case .success(let urls) where !urls.isEmpty: run(.files(urls))
            case .failure(let error): notice = UserNotice(error, title: "Couldn’t open files")
            default: break
            }
        }
        .sheet(isPresented: $libraryPicker, onDismiss: useLibrarySelection) {
            LibrarySourcePicker(mode: mode) { pickedItems = $0 }
        }
        .onChange(of: photos) { _, selection in
            guard !selection.isEmpty else { return }
            run(.photos(selection))
            photos = []
        }
        .task {
            if let preset, !ranPreset {
                ranPreset = true
                run(.library([preset]))
            }
        }
        .documentNotice($notice)
    }

    @ViewBuilder private var sourceOptions: some View {
        Text(mode.description)
            .font(.subheadline)
            .foregroundStyle(.secondary)
            .padding(.bottom, 6)
        Button {
            libraryPicker = true
        } label: {
            ActionRow(title: "My Files", subtitle: "Choose a saved file", icon: "folder")
        }
        .buttonStyle(.plain)
        Button {
            filePicker = true
        } label: {
            ActionRow(title: "Browse Files", subtitle: "Open the iOS file picker", icon: "folder.badge.plus")
        }
        .buttonStyle(.plain)
        if mode.acceptsImages {
            PhotosPicker(selection: $photos, maxSelectionCount: mode.multiple ? nil : 1,
                         selectionBehavior: .ordered, matching: .images, preferredItemEncoding: .current) {
                ActionRow(title: "Photos", subtitle: "Choose from your photo library", icon: "photo.on.rectangle")
            }
            .buttonStyle(.plain)
        }
        if mode == .print {
            NavigationLink {
                ScanWorkflow()
            } label: {
                ActionRow(title: "Scan to Print", subtitle: "Capture a paper document", icon: "viewfinder")
            }
            .buttonStyle(.plain)
            NavigationLink {
                PrinterSetupView()
            } label: {
                ActionRow(title: "Set Up Printer", subtitle: "Choose an AirPrint printer", icon: "printer")
            }
            .buttonStyle(.plain)
            .padding(.top, 8)
        }
    }

    private func useLibrarySelection() {
        guard !pickedItems.isEmpty else { return }
        let selection = pickedItems
        pickedItems = []
        run(.library(selection))
    }

    private func run(_ input: Input) {
        guard task == nil else { return }
        task = Task {
            defer { task = nil }
            do {
                let scratch = try ScratchFolder()
                let urls: [URL]
                let stored: [LibraryItem]
                switch input {
                case .library(let items):
                    stored = items
                    urls = items.map(\.url)
                case .files(let sources):
                    stored = []
                    urls = try await DocumentProcessor.copyFromFiles(sources, into: scratch)
                case .photos(let items):
                    stored = []
                    urls = try await PhotoImport.load(items, into: scratch)
                }
                try Task.checkCancellation()
                guard let first = urls.first else { throw DocumentError.emptySelection }

                switch mode {
                case .open, .editPDF:
                    let item: LibraryItem
                    if let existing = stored.first {
                        item = existing
                    } else {
                        guard let imported = try await library.add([first]).first else { throw DocumentError.writeFailed }
                        item = imported
                    }
                    output = mode == .open ? .document(item) : .editor(item)
                case .print:
                    try AirPrint.present(first, retaining: scratch) { notice = UserNotice($0, title: "Couldn’t print") }
                case .imagesToPDF:
                    let pdf = try await DocumentProcessor.imagesToPDF(urls, in: scratch, name: DocumentName.dated("Photos"))
                    guard let item = try await library.add([pdf]).first else { throw DocumentError.writeFailed }
                    output = .document(item)
                case .pdfToImages:
                    let files = try await DocumentProcessor.pdfToImages(first, in: scratch)
                    output = .images(try await library.add(files))
                }
            } catch is CancellationError {
                return
            } catch {
                notice = UserNotice(error, title: mode == .print ? "Couldn’t print" : "Couldn’t prepare files")
            }
        }
    }
}

private struct LibrarySourcePicker: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(DocumentLibrary.self) private var library
    @State private var selection: [LibraryItem] = []
    let mode: WorkflowMode
    let onChoose: ([LibraryItem]) -> Void

    private var candidates: [LibraryItem] { library.items.filter { mode.accepts($0.kind) } }

    var body: some View {
        NavigationStack {
            List(candidates) { item in
                Button {
                    if mode.multiple {
                        if let index = selection.firstIndex(where: { $0.id == item.id }) {
                            selection.remove(at: index)
                        } else {
                            selection.append(item)
                        }
                    } else {
                        choose([item])
                    }
                } label: {
                    HStack {
                        DocumentRow(item: item)
                        if let index = selection.firstIndex(where: { $0.id == item.id }) {
                            Text("\(index + 1)")
                                .font(.caption.weight(.bold))
                                .frame(width: 26, height: 26)
                                .foregroundStyle(Palette.iconInk)
                                .background(Palette.softBlue, in: .circle)
                                .accessibilityLabel("Selected as image \(index + 1)")
                        }
                    }
                    .contentShape(.rect)
                }
                .buttonStyle(.plain)
            }
            .overlay {
                if candidates.isEmpty {
                    ContentUnavailableView("No matching files", systemImage: "folder", description: Text("Choose another source to browse your device."))
                }
            }
            .navigationTitle("My Files")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                if mode.multiple {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Select") { choose(selection) }.disabled(selection.isEmpty)
                    }
                }
            }
        }
    }

    private func choose(_ items: [LibraryItem]) {
        onChoose(items)
        dismiss()
    }
}

private struct ImageResultsView: View {
    @State private var sharing: ShareRequest?
    let files: [LibraryItem]

    var body: some View {
        List {
            Section {
                ForEach(files) { item in
                    NavigationLink {
                        DocumentDetail(item: item)
                    } label: {
                        DocumentRow(item: item)
                    }
                }
            } footer: {
                Text(files.count == 1 ? "1 JPEG saved to My Files." : "\(files.count) JPEGs saved to My Files.")
            }
        }
        .navigationTitle("Exported Images")
        .navigationBarTitleDisplayMode(.inline)
        .safeAreaInset(edge: .bottom) {
            PrimaryButton(title: "Share images", icon: "square.and.arrow.up") {
                sharing = ShareRequest(files: files.map(\.url))
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 8)
            .background(.regularMaterial)
        }
        .fileShare($sharing)
    }
}

struct WorkOverlay: View {
    let title: String
    let cancel: () -> Void

    var body: some View {
        ZStack {
            Palette.canvas.opacity(0.94).ignoresSafeArea()
            VStack(spacing: 15) {
                ProgressView(title)
                Button("Cancel", role: .cancel, action: cancel)
                    .frame(minHeight: 44)
            }
            .padding(25)
            .background(Palette.card, in: .rect(cornerRadius: 20))
        }
    }
}
