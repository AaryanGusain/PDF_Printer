import Foundation
import Observation
import UniformTypeIdentifiers

enum DocumentKind: String, Hashable, Sendable {
    case pdf, image

    var label: String { self == .pdf ? "PDF" : "Image" }

    init?(url: URL) {
        guard let type = UTType(filenameExtension: url.pathExtension.lowercased()) else { return nil }
        if type.conforms(to: .pdf) {
            self = .pdf
        } else if type.conforms(to: .image) {
            self = .image
        } else {
            return nil
        }
    }
}

struct LibraryItem: Identifiable, Hashable, Sendable {
    let id: UUID
    let url: URL
    let kind: DocumentKind
    let modifiedAt: Date

    var filename: String { url.lastPathComponent }
    var title: String { url.deletingPathExtension().lastPathComponent }
}

enum DocumentError: LocalizedError, Equatable {
    case unsupportedFile, unreadableFile, lockedPDF, restrictedPDF, emptySelection
    case invalidName, fileMissing, writeFailed, printingUnavailable

    var errorDescription: String? {
        switch self {
        case .unsupportedFile: "Choose a PDF or a supported image file."
        case .unreadableFile: "This file couldn’t be opened. It may be damaged."
        case .lockedPDF: "This PDF is password-protected. Open an unlocked copy to continue."
        case .restrictedPDF: "This PDF’s permissions don’t allow that action."
        case .emptySelection: "Choose at least one page or image."
        case .invalidName: "Enter a file name."
        case .fileMissing: "This file is no longer in My Files."
        case .writeFailed: "The file couldn’t be saved. Check your storage and try again."
        case .printingUnavailable: "Printing isn’t available on this device."
        }
    }
}

enum DocumentName {
    static func cleaned(_ name: String, maxBytes: Int = 200) -> String {
        let forbidden = CharacterSet(charactersIn: "/:\\").union(.controlCharacters)
        let cleaned = name.components(separatedBy: forbidden)
            .joined(separator: "-")
            .trimmingCharacters(in: .whitespacesAndNewlines.union(CharacterSet(charactersIn: ".")))
        var bytes = 0
        return String(cleaned.prefix { character in
            bytes += character.utf8.count
            return bytes <= maxBytes
        })
    }

    static func dated(_ prefix: String) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd HH.mm.ss"
        return "\(prefix) \(formatter.string(from: .now))"
    }
}

actor DocumentRepository {
    private let root: URL
    private let manager = FileManager.default

    init(root: URL) { self.root = root }

    func allItems() throws -> [LibraryItem] {
        try createRoot()
        let batches = try children(of: root)
        var items: [LibraryItem] = []
        for batch in batches where UUID(uuidString: batch.lastPathComponent) != nil {
            for directory in try children(of: batch) {
                guard let id = UUID(uuidString: directory.lastPathComponent),
                      let file = try children(of: directory).first,
                      let kind = DocumentKind(url: file) else { continue }
                let attributes = try file.resourceValues(forKeys: [.isRegularFileKey, .contentModificationDateKey])
                guard attributes.isRegularFile == true else { continue }
                items.append(LibraryItem(id: id, url: file, kind: kind, modifiedAt: attributes.contentModificationDate ?? .distantPast))
            }
        }
        return items.sorted {
            if $0.modifiedAt == $1.modifiedAt { return $0.filename.localizedStandardCompare($1.filename) == .orderedAscending }
            return $0.modifiedAt > $1.modifiedAt
        }
    }

    func insert(_ sources: [URL]) throws -> [LibraryItem] {
        guard !sources.isEmpty else { throw DocumentError.emptySelection }
        try createRoot()
        let batchID = UUID().uuidString
        let stage = root.appendingPathComponent(".\(batchID)", isDirectory: true)
        let batch = root.appendingPathComponent(batchID, isDirectory: true)
        let now = Date.now
        var created: [LibraryItem] = []

        defer { try? manager.removeItem(at: stage) }
        for source in sources {
            try Task.checkCancellation()
            guard let kind = DocumentKind(url: source) else { throw DocumentError.unsupportedFile }
            let id = UUID()
            let directory = stage.appendingPathComponent(id.uuidString, isDirectory: true)
            try manager.createDirectory(at: directory, withIntermediateDirectories: true)
            let base = DocumentName.cleaned(source.deletingPathExtension().lastPathComponent)
            let name = "\(base.isEmpty ? "Document" : base).\(source.pathExtension.lowercased())"
            let stagedFile = directory.appendingPathComponent(name)
            try manager.copyItem(at: source, to: stagedFile)
            try manager.setAttributes([.modificationDate: now], ofItemAtPath: stagedFile.path)
            let destination = batch.appendingPathComponent(id.uuidString, isDirectory: true).appendingPathComponent(name)
            created.append(LibraryItem(id: id, url: destination, kind: kind, modifiedAt: now))
        }
        try Task.checkCancellation()
        try manager.moveItem(at: stage, to: batch)
        return created
    }

    func rename(_ id: UUID, to proposedName: String) throws {
        let base = DocumentName.cleaned(proposedName)
        guard !base.isEmpty else { throw DocumentError.invalidName }
        guard let item = try allItems().first(where: { $0.id == id }) else { throw DocumentError.fileMissing }
        let directory = item.url.deletingLastPathComponent()
        let destination = directory.appendingPathComponent("\(base).\(item.url.pathExtension)")
        guard destination != item.url else { return }
        try manager.moveItem(at: item.url, to: destination)
    }

    func remove(_ id: UUID) throws {
        guard let item = try allItems().first(where: { $0.id == id }) else { throw DocumentError.fileMissing }
        let directory = item.url.deletingLastPathComponent()
        let batch = directory.deletingLastPathComponent()
        try manager.removeItem(at: directory)
        if (try? children(of: batch).isEmpty) == true {
            try? manager.removeItem(at: batch)
        }
    }

    private func createRoot() throws {
        try manager.createDirectory(at: root, withIntermediateDirectories: true)
    }

    private func children(of directory: URL) throws -> [URL] {
        try manager.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil, options: [.skipsHiddenFiles])
    }
}

@MainActor
@Observable
final class DocumentLibrary {
    private let repository: DocumentRepository
    private let defaults: UserDefaults
    private var openedIDs: [String]
    private var revision = 0
    private(set) var items: [LibraryItem] = []
    private(set) var loadError: String?

    var recentItems: [LibraryItem] {
        let byID = Dictionary(uniqueKeysWithValues: items.map { ($0.id.uuidString, $0) })
        let opened = openedIDs.compactMap { byID[$0] }
        let known = Set(opened.map(\.id))
        return Array((opened + items.filter { !known.contains($0.id) }).prefix(5))
    }

    init(root: URL, defaults: UserDefaults) {
        repository = DocumentRepository(root: root)
        self.defaults = defaults
        openedIDs = defaults.stringArray(forKey: "recentDocuments") ?? []
    }

    func reload() async {
        revision += 1
        let request = revision
        do {
            let records = try await repository.allItems()
            guard request == revision else { return }
            items = records
            loadError = nil
        } catch {
            guard request == revision else { return }
            loadError = error.localizedDescription
        }
    }

    @discardableResult
    func add(_ sources: [URL]) async throws -> [LibraryItem] {
        let added = try await repository.insert(sources)
        await reload()
        return added
    }

    func rename(_ id: UUID, to name: String) async throws {
        try await repository.rename(id, to: name)
        await reload()
    }

    func remove(_ id: UUID) async throws {
        try await repository.remove(id)
        openedIDs.removeAll { $0 == id.uuidString }
        defaults.set(openedIDs, forKey: "recentDocuments")
        await reload()
    }

    func markOpened(_ id: UUID) {
        openedIDs.removeAll { $0 == id.uuidString }
        openedIDs.insert(id.uuidString, at: 0)
        openedIDs = Array(openedIDs.prefix(25))
        defaults.set(openedIDs, forKey: "recentDocuments")
    }
}
