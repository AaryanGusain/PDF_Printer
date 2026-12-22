import SwiftUI

struct DocumentRow: View {
    let item: LibraryItem
    var bordered = false

    var body: some View {
        HStack(spacing: 12) {
            IconTile(name: item.kind == .pdf ? "doc.fill" : "photo.fill", size: 39)
            VStack(alignment: .leading, spacing: 4) {
                Text(item.title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.primary)
                Text("\(item.kind.label) · \(item.modifiedAt.formatted(date: .abbreviated, time: .omitted))")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
            if bordered {
                Image(systemName: "chevron.right")
                    .foregroundStyle(.secondary)
                    .font(.caption.weight(.semibold))
                    .accessibilityHidden(true)
            }
        }
        .padding(bordered ? 12 : 0)
        .frame(minHeight: 46)
        .background {
            if bordered {
                RoundedRectangle(cornerRadius: 16)
                    .fill(Palette.card)
                    .strokeBorderOverlay()
            }
        }
        .contentShape(.rect)
        .accessibilityElement(children: .combine)
    }
}

private extension View {
    func strokeBorderOverlay() -> some View {
        overlay { RoundedRectangle(cornerRadius: 16).strokeBorder(Palette.divider) }
    }
}

struct MyFilesView: View {
    @Environment(DocumentLibrary.self) private var library
    @State private var query = ""
    @State private var renaming: LibraryItem?
    @State private var proposedName = ""
    @State private var deleting: LibraryItem?
    @State private var sharing: ShareRequest?
    @State private var notice: UserNotice?
    let onImport: () -> Void

    private var visibleItems: [LibraryItem] {
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return text.isEmpty ? library.items : library.items.filter { $0.filename.localizedStandardContains(text) }
    }

    var body: some View {
        List {
            ForEach(visibleItems) { item in
                NavigationLink {
                    DocumentDetail(item: item)
                } label: {
                    DocumentRow(item: item)
                }
                .listRowBackground(Palette.card)
                .contextMenu { actions(item) }
                .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                    Button("Delete", systemImage: "trash", role: .destructive) { deleting = item }
                    Button("Rename", systemImage: "pencil") { startRename(item) }.tint(Palette.blue)
                }
            }
        }
        .listStyle(.insetGrouped)
        .scrollContentBackground(.hidden)
        .background(Palette.canvas.ignoresSafeArea())
        .overlay {
            if let error = library.loadError {
                ContentUnavailableView {
                    Label("Couldn’t load files", systemImage: "exclamationmark.folder")
                } description: {
                    Text(error)
                } actions: {
                    Button("Try again") { Task { await library.reload() } }
                }
            } else if visibleItems.isEmpty && !query.isEmpty {
                ContentUnavailableView.search(text: query)
            } else if library.items.isEmpty {
                ContentUnavailableView {
                    Label("No saved files", systemImage: "folder")
                } description: {
                    Text("Imported documents and PDFs you create will appear here.")
                } actions: {
                    Button("Import a file", action: onImport)
                }
            }
        }
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search files")
        .navigationTitle("My Files")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("Import", systemImage: "plus", action: onImport)
            }
        }
        .refreshable { await library.reload() }
        .alert("Rename file", isPresented: showingRename) {
            TextField("File name", text: $proposedName)
            Button("Cancel", role: .cancel) {}
            Button("Save") {
                guard let id = renaming?.id else { return }
                let name = proposedName
                perform { try await library.rename(id, to: name) }
            }
            .disabled(DocumentName.cleaned(proposedName).isEmpty)
        }
        .confirmationDialog("Delete file?", isPresented: showingDelete, titleVisibility: .visible, presenting: deleting) { item in
            Button("Delete \(item.filename)", role: .destructive) {
                perform { try await library.remove(item.id) }
            }
        } message: { item in
            Text("“\(item.filename)” will be removed from My Files.")
        }
        .fileShare($sharing)
        .documentNotice($notice)
    }

    private var showingRename: Binding<Bool> {
        Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })
    }

    private var showingDelete: Binding<Bool> {
        Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } })
    }

    @ViewBuilder private func actions(_ item: LibraryItem) -> some View {
        Button("Rename", systemImage: "pencil") { startRename(item) }
        Button("Share", systemImage: "square.and.arrow.up") { sharing = ShareRequest(files: [item.url]) }
        Button("Print", systemImage: "printer") {
            do {
                try AirPrint.present(item.url) { notice = UserNotice($0, title: "Couldn’t print") }
            } catch {
                notice = UserNotice(error, title: "Couldn’t print")
            }
        }
        Button("Delete", systemImage: "trash", role: .destructive) { deleting = item }
    }

    private func startRename(_ item: LibraryItem) {
        proposedName = item.title
        renaming = item
    }

    private func perform(_ action: @escaping () async throws -> Void) {
        Task {
            do { try await action() }
            catch { notice = UserNotice(error) }
        }
    }
}
