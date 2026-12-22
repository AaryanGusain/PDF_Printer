import PDFKit
import SwiftUI

struct PDFReader: UIViewRepresentable {
    let document: PDFDocument

    func makeUIView(context: Context) -> PDFView {
        let view = PDFView()
        view.displayMode = .singlePageContinuous
        view.displayDirection = .vertical
        view.backgroundColor = UIColor.secondarySystemGroupedBackground
        view.pageBreakMargins = UIEdgeInsets(top: 7, left: 7, bottom: 7, right: 7)
        view.autoScales = true
        view.document = document
        return view
    }

    func updateUIView(_ view: PDFView, context: Context) {
        if view.document !== document { view.document = document }
    }
}

enum PreviewContent {
    case pdf(PDFDocument), image(UIImage)

    init(url: URL) throws {
        if DocumentKind(url: url) == .pdf {
            self = .pdf(try DocumentProcessor.readPDF(url))
        } else {
            self = .image(try DocumentProcessor.imagePreview(url))
        }
    }

    var detail: String {
        switch self {
        case .pdf(let document): document.pageCount == 1 ? "1 page" : "\(document.pageCount) pages"
        case .image: "Image"
        }
    }
}

struct DocumentPreview: View {
    let content: PreviewContent

    var body: some View {
        switch content {
        case .pdf(let document):
            PDFReader(document: document)
                .accessibilityLabel("PDF document")
        case .image(let image):
            Image(uiImage: image)
                .resizable()
                .scaledToFit()
                .padding(15)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .accessibilityLabel("Image preview")
        }
    }
}

struct DocumentDetail: View {
    @Environment(DocumentLibrary.self) private var library
    @State private var content: PreviewContent?
    @State private var previewError: String?
    @State private var notice: UserNotice?
    @State private var share: ShareRequest?
    @State private var converting = false
    let item: LibraryItem

    var body: some View {
        Group {
            if let content {
                DocumentPreview(content: content)
                    .safeAreaInset(edge: .bottom, spacing: 0) {
                        VStack(spacing: 8) {
                            ViewThatFits(in: .horizontal) {
                                HStack(spacing: 12) { fileActions }
                                VStack(spacing: 6) { fileActions }
                            }
                            Text(content.detail)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        .padding(.horizontal, 15)
                        .padding(.vertical, 9)
                        .frame(maxWidth: .infinity)
                        .background(Palette.card)
                    }
            } else if let previewError {
                ContentUnavailableView("Couldn’t open document", systemImage: "exclamationmark.triangle", description: Text(previewError))
            } else {
                ProgressView("Opening file…")
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Palette.canvas.ignoresSafeArea())
        .navigationTitle(item.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if content != nil {
                ToolbarItem(placement: .topBarTrailing) {
                    Menu("More actions", systemImage: "ellipsis.circle") {
                        Button(item.kind == .pdf ? "Export to Images" : "Convert to PDF",
                               systemImage: item.kind == .pdf ? "photo" : "doc") {
                            converting = true
                        }
                    }
                }
            }
        }
        .task(id: item.url) {
            do {
                content = try PreviewContent(url: item.url)
                library.markOpened(item.id)
            } catch {
                previewError = error.localizedDescription
            }
        }
        .fileShare($share)
        .documentNotice($notice)
        .sheet(isPresented: $converting) {
            SourceWorkflow(mode: item.kind == .pdf ? .pdfToImages : .imagesToPDF, preset: item)
        }
    }

    @ViewBuilder private var fileActions: some View {
        Button {
            do {
                try AirPrint.present(item.url) { notice = UserNotice($0, title: "Couldn’t print") }
            } catch {
                notice = UserNotice(error, title: "Couldn’t print")
            }
        } label: {
            Label("Print", systemImage: "printer").frame(maxWidth: .infinity, minHeight: 44)
        }
        .buttonStyle(.borderedProminent)
        Button {
            share = ShareRequest(files: [item.url])
        } label: {
            Label("Share", systemImage: "square.and.arrow.up").frame(maxWidth: .infinity, minHeight: 44)
        }
        .buttonStyle(.bordered)
        if item.kind == .pdf {
            NavigationLink {
                PDFEditor(item: item)
            } label: {
                Label("Edit", systemImage: "pencil").frame(maxWidth: .infinity, minHeight: 44)
            }
            .buttonStyle(.bordered)
        }
    }
}
