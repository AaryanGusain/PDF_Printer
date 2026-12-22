import PDFKit
import UIKit

struct PDFTextBox: Identifiable, Equatable, Sendable {
    let id: UUID
    var text: String
    var bounds: CGRect

    init(id: UUID = UUID(), text: String, bounds: CGRect) {
        self.id = id
        self.text = text
        self.bounds = bounds
    }

    // PDFKit preserves the author field when writing a PDF, but drops the annotation name.
    private static let annotationPrefix = "PDF Printer "
    private static let font = UIFont(name: "Helvetica", size: 13) ?? .systemFont(ofSize: 13)

    init?(annotation: PDFAnnotation) {
        guard annotation.type == "FreeText",
              let name = annotation.userName,
              name.hasPrefix(Self.annotationPrefix),
              let id = UUID(uuidString: String(name.dropFirst(Self.annotationPrefix.count))),
              let text = annotation.contents else { return nil }
        self.init(id: id, text: text, bounds: annotation.bounds)
    }

    func makeAnnotation() -> PDFAnnotation {
        let annotation = PDFAnnotation(bounds: bounds, forType: .freeText, withProperties: nil)
        annotation.userName = Self.annotationPrefix + id.uuidString
        annotation.contents = text
        annotation.font = Self.font
        annotation.fontColor = UIColor(red: 0.11, green: 0.20, blue: 0.48, alpha: 1)
        annotation.color = UIColor(red: 0.91, green: 0.94, blue: 1, alpha: 0.96)
        annotation.alignment = .left
        annotation.shouldDisplay = true
        annotation.shouldPrint = true
        return annotation
    }

    static func placement(for text: String, centeredAt point: CGPoint, in page: CGRect) -> CGRect {
        let width = min(220, page.width * 0.86)
        let textSize = (text as NSString).boundingRect(
            with: CGSize(width: max(1, width - 12), height: .greatestFiniteMagnitude),
            options: [.usesLineFragmentOrigin, .usesFontLeading],
            attributes: [.font: Self.font],
            context: nil
        )
        let height = min(max(32, ceil(textSize.height) + 14), page.height * 0.90)
        let left = max(page.minX, min(point.x - width / 2, page.maxX - width))
        let bottom = max(page.minY, min(point.y - height / 2, page.maxY - height))
        return CGRect(x: left, y: bottom, width: width, height: height)
    }
}

struct EditablePDFPage: Identifiable, Equatable, Sendable {
    let sourceIndex: Int
    var rotation: Int
    var textBoxes: [PDFTextBox]

    var id: Int { sourceIndex }

    init(index: Int, page: PDFPage) {
        sourceIndex = index
        rotation = page.rotation
        textBoxes = page.annotations.compactMap(PDFTextBox.init(annotation:))
    }

    func updateAnnotations(on page: PDFPage) {
        for annotation in page.annotations where PDFTextBox(annotation: annotation) != nil {
            page.removeAnnotation(annotation)
        }
        for box in textBoxes {
            page.addAnnotation(box.makeAnnotation())
        }
    }
}

struct PDFEdits: Sendable {
    let originalPages: [EditablePDFPage]
    var pages: [EditablePDFPage]

    init(document: PDFDocument) {
        originalPages = (0..<document.pageCount).compactMap { index in
            document.page(at: index).map { EditablePDFPage(index: index, page: $0) }
        }
        pages = originalPages
    }

    var hasChanges: Bool { pages != originalPages }

    func apply(to document: PDFDocument) throws {
        guard !pages.isEmpty else { throw DocumentError.emptySelection }
        guard document.pageCount == originalPages.count else { throw DocumentError.unreadableFile }

        let pageOrderChanged = pages.map(\.sourceIndex) != originalPages.map(\.sourceIndex)
        for change in pages {
            try Task.checkCancellation()
            guard let original = originalPages.first(where: { $0.sourceIndex == change.sourceIndex }),
                  let page = document.page(at: change.sourceIndex) else { throw DocumentError.unreadableFile }
            if change.rotation != original.rotation {
                guard document.allowsDocumentAssembly else { throw DocumentError.restrictedPDF }
                page.rotation = change.rotation
            }
            if change.textBoxes != original.textBoxes {
                guard document.allowsCommenting else { throw DocumentError.restrictedPDF }
                change.updateAnnotations(on: page)
            }
        }

        guard pageOrderChanged else { return }
        guard document.allowsDocumentAssembly else { throw DocumentError.restrictedPDF }
        var order = originalPages.map(\.sourceIndex)
        for (destination, page) in pages.enumerated() where order[destination] != page.sourceIndex {
            try Task.checkCancellation()
            guard let source = order.firstIndex(of: page.sourceIndex) else { throw DocumentError.unreadableFile }
            document.exchangePage(at: source, withPageAt: destination)
            order.swapAt(source, destination)
        }
        while document.pageCount > pages.count {
            try Task.checkCancellation()
            document.removePage(at: document.pageCount - 1)
        }
    }
}
