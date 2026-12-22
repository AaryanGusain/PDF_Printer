import AVFoundation
import PhotosUI
import SwiftUI
import VisionKit

struct ScanWorkflow: View {
    @Environment(\.openURL) private var openURL
    @State private var showCamera = false
    @State private var cameraResult: Result<ScanPages?, Error>?
    @State private var photos: [PhotosPickerItem] = []
    @State private var autoStarted = false
    @State private var task: Task<Void, Never>?
    @State private var completed: ScanReviewData?
    @State private var cameraProblem: CameraProblem?
    @State private var notice: UserNotice?

    private enum CameraProblem {
        case unsupported, accessDenied

        var message: String {
            switch self {
            case .unsupported: "The document camera isn’t available on this device. You can turn photos into a PDF instead."
            case .accessDenied: "Allow camera access in Settings to scan paper, or choose photos to create a PDF."
            }
        }
    }

    var body: some View {
        Group {
            if let completed {
                ScanReview(data: completed) { self.completed = nil; startCamera() }
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 15) {
                        IconTile(name: "text.viewfinder", size: 57)
                        SectionTitle(title: "Scan a document")
                        Text(cameraProblem?.message ?? "Capture one or more pages and save them as a single PDF.")
                            .foregroundStyle(.secondary)
                        if cameraProblem == .accessDenied {
                            PrimaryButton(title: "Open Settings", icon: "gear") {
                                if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                            }
                        }
                        if cameraProblem != .unsupported {
                            Button("Open camera", systemImage: "camera", action: startCamera)
                                .buttonStyle(.bordered)
                                .frame(minHeight: 44)
                        }
                        PhotosPicker(selection: $photos, selectionBehavior: .ordered, matching: .images,
                                     preferredItemEncoding: .current) {
                            ActionRow(title: "Choose photos", subtitle: "Create a PDF from your photo library", icon: "photo")
                        }
                        .buttonStyle(.plain)
                    }
                    .padding(20)
                }
            }
        }
        .navigationTitle(completed == nil ? "Scan" : "Review Scan")
        .navigationBarTitleDisplayMode(.inline)
        .background(Palette.canvas.ignoresSafeArea())
        .disabled(task != nil)
        .overlay {
            if task != nil { WorkOverlay(title: "Creating PDF…") { task?.cancel() } }
        }
        .interactiveDismissDisabled(task != nil)
        .task {
            guard !autoStarted else { return }
            autoStarted = true
            startCamera()
        }
        .fullScreenCover(isPresented: $showCamera, onDismiss: processCameraResult) {
            NativeDocumentCamera { result in
                cameraResult = result
                showCamera = false
            }
            .ignoresSafeArea()
        }
        .onChange(of: photos) { _, selection in
            guard !selection.isEmpty else { return }
            photos = []
            prepare { scratch in
                let files = try await PhotoImport.load(selection, into: scratch)
                return try await DocumentProcessor.imagesToPDF(files, in: scratch, name: DocumentName.dated("Scan"))
            }
        }
        .documentNotice($notice)
        .onDisappear { task?.cancel() }
    }

    private func startCamera() {
        #if targetEnvironment(simulator)
        cameraProblem = .unsupported
        #else
        guard VNDocumentCameraViewController.isSupported else {
            cameraProblem = .unsupported
            return
        }
        Task {
            let status = AVCaptureDevice.authorizationStatus(for: .video)
            let authorized: Bool
            if status == .notDetermined {
                authorized = await AVCaptureDevice.requestAccess(for: .video)
            } else {
                authorized = status == .authorized
            }
            cameraProblem = authorized ? nil : .accessDenied
            if authorized { showCamera = true }
        }
        #endif
    }

    private func processCameraResult() {
        defer { cameraResult = nil }
        switch cameraResult {
        case .success(.some(let scan)):
            prepare { try await DocumentProcessor.scanToPDF(scan, in: $0) }
        case .failure(let error):
            notice = UserNotice(error, title: "Couldn’t scan")
        default: break
        }
    }

    private func prepare(_ create: @escaping (ScratchFolder) async throws -> URL) {
        guard task == nil else { return }
        task = Task {
            defer { task = nil }
            do {
                let scratch = try ScratchFolder()
                let pdf = try await create(scratch)
                try Task.checkCancellation()
                completed = try ScanReviewData(pdf: pdf, scratch: scratch)
            } catch is CancellationError {
                return
            } catch {
                notice = UserNotice(error, title: "Couldn’t create PDF")
            }
        }
    }
}

private struct NativeDocumentCamera: UIViewControllerRepresentable {
    let onResult: (Result<ScanPages?, Error>) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onResult: onResult) }

    func makeUIViewController(context: Context) -> VNDocumentCameraViewController {
        let controller = VNDocumentCameraViewController()
        controller.delegate = context.coordinator
        return controller
    }

    func updateUIViewController(_ uiViewController: VNDocumentCameraViewController, context: Context) {}

    final class Coordinator: NSObject, VNDocumentCameraViewControllerDelegate {
        let onResult: (Result<ScanPages?, Error>) -> Void

        init(onResult: @escaping (Result<ScanPages?, Error>) -> Void) { self.onResult = onResult }

        func documentCameraViewControllerDidCancel(_ controller: VNDocumentCameraViewController) {
            onResult(.success(nil))
        }

        func documentCameraViewController(_ controller: VNDocumentCameraViewController, didFailWithError error: Error) {
            onResult(.failure(error))
        }

        func documentCameraViewController(_ controller: VNDocumentCameraViewController, didFinishWith scan: VNDocumentCameraScan) {
            onResult(.success(ScanPages(scan)))
        }
    }
}

private struct ScanReviewData {
    let pdf: URL
    let scratch: ScratchFolder
    let preview: PreviewContent

    init(pdf: URL, scratch: ScratchFolder) throws {
        self.pdf = pdf
        self.scratch = scratch
        preview = try PreviewContent(url: pdf)
    }
}

private struct ScanReview: View {
    @Environment(DocumentLibrary.self) private var library
    @State private var saving = false
    @State private var saved: LibraryItem?
    @State private var notice: UserNotice?
    @State private var share: ShareRequest?
    let data: ScanReviewData
    let scanAgain: () -> Void

    private var url: URL { saved?.url ?? data.pdf }

    var body: some View {
        DocumentPreview(content: data.preview)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    if saved != nil { Button("Scan again", action: scanAgain) }
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                VStack(spacing: 7) {
                    Text(data.preview.detail).font(.caption).foregroundStyle(.secondary)
                    if saved == nil {
                        PrimaryButton(title: saving ? "Saving…" : "Save PDF", icon: "arrow.down.doc") { save() }
                            .disabled(saving)
                    } else {
                        Label("Saved to My Files", systemImage: "checkmark.circle")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(Palette.iconInk)
                            .padding(.vertical, 7)
                    }
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 10) { actions }
                        VStack(spacing: 5) { actions }
                    }
                }
                .padding(15)
                .background(Palette.card)
            }
            .fileShare($share)
            .documentNotice($notice)
    }

    @ViewBuilder private var actions: some View {
        Button {
            share = ShareRequest(files: [url], temporaryFiles: data.scratch)
        } label: {
            Label("Share", systemImage: "square.and.arrow.up").frame(maxWidth: .infinity, minHeight: 44)
        }
        .buttonStyle(.bordered)
        Button {
            do {
                try AirPrint.present(url, retaining: data.scratch) { notice = UserNotice($0, title: "Couldn’t print") }
            } catch {
                notice = UserNotice(error, title: "Couldn’t print")
            }
        } label: {
            Label("Print", systemImage: "printer").frame(maxWidth: .infinity, minHeight: 44)
        }
        .buttonStyle(.bordered)
    }

    private func save() {
        guard !saving else { return }
        saving = true
        Task {
            defer { saving = false }
            do {
                guard let item = try await library.add([data.pdf]).first else { throw DocumentError.writeFailed }
                saved = item
            } catch {
                notice = UserNotice(error, title: "Couldn’t save PDF")
            }
        }
    }
}
