import Observation
import PDFKit
import SwiftUI

@MainActor
@Observable
private final class PDFEditSession {
    let document: PDFDocument
    var edits: PDFEdits
    var lastSaved: [EditablePDFPage]
    var selectedID: Int

    var currentIndex: Int { edits.pages.firstIndex { $0.id == selectedID } ?? 0 }
    var currentPage: EditablePDFPage { edits.pages[currentIndex] }
    var canAnnotate: Bool { document.allowsCommenting }
    var canChangePages: Bool { document.allowsDocumentAssembly }
    var dirty: Bool { edits.pages != lastSaved }

    init(url: URL) throws {
        let opened = try DocumentProcessor.readPDF(url)
        let initial = PDFEdits(document: opened)
        guard let firstPage = initial.pages.first else { throw DocumentError.unreadableFile }
        document = opened
        edits = initial
        selectedID = firstPage.id
        lastSaved = initial.pages
    }

    func select(_ index: Int) {
        if edits.pages.indices.contains(index) { selectedID = edits.pages[index].id }
    }

    func rotate() {
        guard canChangePages else { return }
        edits.pages[currentIndex].rotation = (currentPage.rotation + 90) % 360
    }

    func movePages(_ offsets: IndexSet, to offset: Int) {
        guard canChangePages else { return }
        edits.pages.move(fromOffsets: offsets, toOffset: offset)
    }

    func deletePages(_ offsets: IndexSet) {
        guard canChangePages, offsets.count < edits.pages.count else { return }
        let index = currentIndex
        edits.pages.remove(atOffsets: offsets)
        if !edits.pages.contains(where: { $0.id == selectedID }) {
            select(min(index, edits.pages.count - 1))
        }
    }

    func updateText(_ box: PDFTextBox, at point: CGPoint) {
        guard canAnnotate, let page = document.page(at: currentPage.sourceIndex) else { return }
        var adjusted = box
        adjusted.bounds = PDFTextBox.placement(for: box.text, centeredAt: point, in: page.bounds(for: .cropBox))
        let pageIndex = currentIndex
        if let index = edits.pages[pageIndex].textBoxes.firstIndex(where: { $0.id == box.id }) {
            edits.pages[pageIndex].textBoxes[index] = adjusted
        } else {
            edits.pages[pageIndex].textBoxes.append(adjusted)
        }
    }

    func removeText(_ box: PDFTextBox) {
        guard canAnnotate else { return }
        edits.pages[currentIndex].textBoxes.removeAll { $0.id == box.id }
    }
}

struct PDFEditor: View {
    private enum Panel: Identifiable {
        case pages, text(PDFTextBox?)

        var id: String {
            switch self {
            case .pages: "pages"
            case .text(let box): box?.id.uuidString ?? "new-text"
            }
        }
    }

    @Environment(\.dismiss) private var dismiss
    @Environment(DocumentLibrary.self) private var library
    @State private var session: PDFEditSession?
    @State private var loadError: String?
    @State private var panel: Panel?
    @State private var placing: PDFTextBox?
    @State private var task: Task<Void, Never>?
    @State private var notice: UserNotice?
    @State private var savedCopy: LibraryItem?
    @State private var confirmDiscard = false
    let item: LibraryItem

    var body: some View {
        Group {
            if let session {
                workspace(session)
            } else if let loadError {
                ContentUnavailableView("Couldn’t edit this PDF", systemImage: "exclamationmark.triangle", description: Text(loadError))
            } else {
                ProgressView("Opening editor…")
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Palette.canvas.ignoresSafeArea())
        .navigationTitle("Edit PDF")
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(session?.dirty == true)
        .toolbar {
            if let session, session.dirty {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Back", systemImage: "chevron.left") { confirmDiscard = true }
                }
            }
            if let session {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save a Copy") { save(session) }
                        .disabled(!session.dirty || placing != nil || task != nil)
                }
            }
        }
        .overlay {
            if task != nil { WorkOverlay(title: "Saving PDF…") { task?.cancel() } }
        }
        .task {
            guard session == nil else { return }
            do {
                session = try PDFEditSession(url: item.url)
                library.markOpened(item.id)
            } catch {
                loadError = error.localizedDescription
            }
        }
        .sheet(item: $panel) { selected in
            if let session { panelView(selected, session: session) }
        }
        .navigationDestination(item: $savedCopy) { DocumentDetail(item: $0) }
        .confirmationDialog("Discard changes?", isPresented: $confirmDiscard, titleVisibility: .visible) {
            Button("Discard changes", role: .destructive) { dismiss() }
            Button("Keep editing", role: .cancel) {}
        }
        .documentNotice($notice)
        .interactiveDismissDisabled(session?.dirty == true || task != nil)
        .onDisappear { task?.cancel() }
    }

    private func workspace(_ session: PDFEditSession) -> some View {
        PDFEditCanvas(document: session.document, page: session.currentPage) { point in
            if let box = placing {
                session.updateText(box, at: point)
                placing = nil
            } else if let box = session.currentPage.textBoxes.last(where: { $0.bounds.contains(point) }) {
                panel = .text(box)
            }
        }
        .accessibilityLabel("Page preview")
        .safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: 7) {
                if let box = placing {
                    placementControls(box, session: session)
                } else {
                    pageControls(session)
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 8) { editingControls(session) }
                        VStack(spacing: 5) { editingControls(session) }
                    }
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .background(Palette.card)
        }
    }

    private func pageControls(_ session: PDFEditSession) -> some View {
        HStack(spacing: 18) {
            Button("Previous page", systemImage: "chevron.left") { session.select(session.currentIndex - 1) }
                .labelStyle(.iconOnly)
                .frame(minWidth: 44, minHeight: 44)
                .disabled(session.currentIndex == 0)
            Text("Page \(session.currentIndex + 1) of \(session.edits.pages.count)")
                .font(.subheadline.monospacedDigit())
            Button("Next page", systemImage: "chevron.right") { session.select(session.currentIndex + 1) }
                .labelStyle(.iconOnly)
                .frame(minWidth: 44, minHeight: 44)
                .disabled(session.currentIndex == session.edits.pages.count - 1)
        }
        .buttonStyle(.plain)
    }

    @ViewBuilder private func editingControls(_ session: PDFEditSession) -> some View {
        Button {
            panel = .text(nil)
        } label: {
            Label("Add Text", systemImage: "textformat").frame(maxWidth: .infinity, minHeight: 40)
        }
        .buttonStyle(.bordered)
        .disabled(!session.canAnnotate)

        Button {
            panel = .pages
        } label: {
            Label("Pages", systemImage: "square.on.square").frame(maxWidth: .infinity, minHeight: 40)
        }
        .buttonStyle(.bordered)

        Menu {
            Button("Rotate page", systemImage: "rotate.right", action: session.rotate)
                .disabled(!session.canChangePages)
            ForEach(session.currentPage.textBoxes) { box in
                Button(String(box.text.prefix(40)), systemImage: "textformat") { panel = .text(box) }
                    .disabled(!session.canAnnotate)
            }
        } label: {
            Label("Page actions", systemImage: "ellipsis.circle").labelStyle(.iconOnly)
                .frame(minWidth: 44, minHeight: 40)
        }
        .buttonStyle(.bordered)
    }

    private func placementControls(_ box: PDFTextBox, session: PDFEditSession) -> some View {
        VStack(spacing: 6) {
            Text("Tap the page to place your text.")
                .font(.subheadline.weight(.semibold))
            HStack {
                Button("Cancel", role: .cancel) { placing = nil }
                Spacer()
                Button("Place in center") {
                    guard let page = session.document.page(at: session.currentPage.sourceIndex) else { return }
                    let bounds = page.bounds(for: .cropBox)
                    session.updateText(box, at: CGPoint(x: bounds.midX, y: bounds.midY))
                    placing = nil
                }
                .fontWeight(.semibold)
            }
            .frame(minHeight: 44)
        }
    }

    @ViewBuilder private func panelView(_ selected: Panel, session: PDFEditSession) -> some View {
        switch selected {
        case .pages:
            PageList(session: session)
        case .text(let box):
            TextBoxInput(box: box) { change in
                switch change {
                case .place(let newBox): placing = newBox
                case .update(let updated):
                    session.updateText(updated, at: CGPoint(x: updated.bounds.midX, y: updated.bounds.midY))
                case .remove(let removed): session.removeText(removed)
                }
            }
        }
    }

    private func save(_ session: PDFEditSession) {
        guard task == nil else { return }
        let edits = session.edits
        task = Task {
            defer { task = nil }
            do {
                let scratch = try ScratchFolder()
                let result = try await DocumentProcessor.savePDFEdit(edits, original: item.url, in: scratch)
                guard let saved = try await library.add([result]).first else { throw DocumentError.writeFailed }
                session.lastSaved = edits.pages
                savedCopy = saved
            } catch is CancellationError {
                return
            } catch {
                notice = UserNotice(error, title: "Couldn’t save edited PDF")
            }
        }
    }
}

private struct PageList: View {
    @Environment(\.dismiss) private var dismiss
    let session: PDFEditSession

    var body: some View {
        NavigationStack {
            List {
                ForEach(Array(session.edits.pages.enumerated()), id: \.element.id) { index, page in
                    Button {
                        session.select(index)
                        dismiss()
                    } label: {
                        HStack {
                            IconTile(name: "doc", size: 36)
                            Text("Page \(index + 1)")
                            Spacer()
                            if session.selectedID == page.id {
                                Image(systemName: "checkmark").accessibilityLabel("Current page")
                            }
                        }
                        .contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                    .deleteDisabled(!session.canChangePages || session.edits.pages.count == 1)
                    .moveDisabled(!session.canChangePages)
                }
                .onMove(perform: session.movePages)
                .onDelete(perform: session.deletePages)
            }
            .navigationTitle("Pages")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } }
                if session.canChangePages, session.edits.pages.count > 1 {
                    ToolbarItem(placement: .topBarTrailing) { EditButton() }
                }
            }
        }
    }
}

private struct TextBoxInput: View {
    enum Change { case place(PDFTextBox), update(PDFTextBox), remove(PDFTextBox) }

    @Environment(\.dismiss) private var dismiss
    @State private var draft: String
    @FocusState private var focused: Bool
    let box: PDFTextBox?
    let onSubmit: (Change) -> Void

    init(box: PDFTextBox?, onSubmit: @escaping (Change) -> Void) {
        self.box = box
        self.onSubmit = onSubmit
        _draft = State(initialValue: box?.text ?? "")
    }

    private var text: String { draft.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        NavigationStack {
            Form {
                TextField("Text", text: $draft, axis: .vertical)
                    .lineLimit(3...8)
                    .focused($focused)
                    .accessibilityIdentifier("pdf-text-input")
                if let box {
                    Button("Move text box", systemImage: "arrow.up.and.down.and.arrow.left.and.right") {
                        submit(.place(PDFTextBox(id: box.id, text: text, bounds: box.bounds)))
                    }
                    .disabled(text.isEmpty)
                    Button("Remove text box", systemImage: "trash", role: .destructive) { submit(.remove(box)) }
                }
            }
            .navigationTitle(box == nil ? "Add Text" : "Edit Text")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(box == nil ? "Place" : "Save") {
                        if let box {
                            submit(.update(PDFTextBox(id: box.id, text: text, bounds: box.bounds)))
                        } else {
                            submit(.place(PDFTextBox(text: text, bounds: .zero)))
                        }
                    }
                    .disabled(text.isEmpty)
                }
            }
        }
        .onAppear { focused = box == nil }
    }

    private func submit(_ change: Change) {
        onSubmit(change)
        dismiss()
    }
}

private struct PDFEditCanvas: UIViewRepresentable {
    let document: PDFDocument
    let page: EditablePDFPage
    let onTap: (CGPoint) -> Void

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> PDFView {
        let view = PDFView()
        view.displayMode = .singlePage
        view.displaysPageBreaks = false
        view.backgroundColor = UIColor.secondarySystemGroupedBackground
        view.document = document
        view.autoScales = true
        let recognizer = UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.tapped(_:)))
        recognizer.cancelsTouchesInView = false
        recognizer.delegate = context.coordinator
        view.addGestureRecognizer(recognizer)
        return view
    }

    func updateUIView(_ view: PDFView, context: Context) {
        guard let displayed = document.page(at: page.sourceIndex) else { return }
        let coordinator = context.coordinator
        coordinator.onTap = onTap
        let previous = coordinator.rendered
        guard previous != page else { return }
        if displayed.rotation != page.rotation {
            displayed.rotation = page.rotation
            view.layoutDocumentView()
            view.autoScales = true
        }
        if previous?.textBoxes != page.textBoxes || previous?.id != page.id {
            page.updateAnnotations(on: displayed)
            view.annotationsChanged(on: displayed)
        }
        if previous?.id != page.id { view.go(to: displayed) }
        coordinator.rendered = page
    }

    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        var rendered: EditablePDFPage?
        var onTap: ((CGPoint) -> Void)?

        @objc func tapped(_ sender: UITapGestureRecognizer) {
            guard let view = sender.view as? PDFView else { return }
            let point = sender.location(in: view)
            guard let page = view.page(for: point, nearest: false),
                  view.document?.index(for: page) == rendered?.id else { return }
            onTap?(view.convert(point, to: page))
        }

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                               shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer) -> Bool {
            true
        }
    }
}
