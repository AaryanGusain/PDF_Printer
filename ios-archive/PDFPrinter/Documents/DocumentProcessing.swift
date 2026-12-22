import ImageIO
import PDFKit
import UIKit
import VisionKit

final class ScratchFolder: @unchecked Sendable {
    let url: URL

    init() throws {
        url = FileManager.default.temporaryDirectory
            .appendingPathComponent("PDFPrinter-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
    }

    func file(_ name: String) -> URL { url.appendingPathComponent(name) }

    deinit { try? FileManager.default.removeItem(at: url) }
}

struct ScanPages: @unchecked Sendable {
    // The completed scan is read by one export task, one page at a time.
    fileprivate let scan: VNDocumentCameraScan

    init(_ scan: VNDocumentCameraScan) { self.scan = scan }
}

enum DocumentProcessor {
    static func validate(_ url: URL) throws {
        switch DocumentKind(url: url) {
        case .pdf:
            _ = try readPDF(url)
        case .image:
            guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
                  CGImageSourceGetCount(source) > 0,
                  CGImageSourceCopyPropertiesAtIndex(source, 0, nil) != nil else {
                throw DocumentError.unreadableFile
            }
        case nil:
            throw DocumentError.unsupportedFile
        }
    }

    static func readPDF(_ url: URL) throws -> PDFDocument {
        guard let document = PDFDocument(url: url) else { throw DocumentError.unreadableFile }
        guard !document.isLocked else { throw DocumentError.lockedPDF }
        guard document.pageCount > 0 else { throw DocumentError.unreadableFile }
        return document
    }

    static func imagePreview(_ url: URL, maximum: Int = 1800) throws -> UIImage {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: maximum
              ] as CFDictionary) else {
            throw DocumentError.unreadableFile
        }
        return UIImage(cgImage: image)
    }

    static func copyFromFiles(_ sources: [URL], into folder: ScratchFolder) async throws -> [URL] {
        try await perform {
            var staged: [URL] = []
            for (index, source) in sources.enumerated() {
                try Task.checkCancellation()
                let directory = folder.file(String(index))
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: false)
                let destination = directory.appendingPathComponent(source.lastPathComponent)
                let accessing = source.startAccessingSecurityScopedResource()
                defer { if accessing { source.stopAccessingSecurityScopedResource() } }
                var coordinationError: NSError?
                var copyError: Error?
                NSFileCoordinator().coordinate(readingItemAt: source, options: [], error: &coordinationError) { readableURL in
                    do {
                        try FileManager.default.copyItem(at: readableURL, to: destination)
                    } catch {
                        copyError = error
                    }
                }
                if let coordinationError { throw coordinationError }
                if let copyError { throw copyError }
                try validate(destination)
                staged.append(destination)
            }
            return staged
        }
    }

    static func imagesToPDF(_ images: [URL], in folder: ScratchFolder, name: String) async throws -> URL {
        try await perform {
            let output = folder.file("\(name).pdf")
            return try writeImagePDF(count: images.count, to: output) { index in
                try imagePreview(images[index], maximum: 2500)
            }
        }
    }

    static func scanToPDF(_ pages: ScanPages, in folder: ScratchFolder) async throws -> URL {
        try await perform {
            let output = folder.file("\(DocumentName.dated("Scan")).pdf")
            return try writeImagePDF(count: pages.scan.pageCount, to: output) { index in
                pages.scan.imageOfPage(at: index)
            }
        }
    }

    static func pdfToImages(_ source: URL, in folder: ScratchFolder) async throws -> [URL] {
        try await perform {
            let document = try readPDF(source)
            guard document.allowsCopying else { throw DocumentError.restrictedPDF }
            let base = DocumentName.cleaned(source.deletingPathExtension().lastPathComponent, maxBytes: 165)
            let digits = max(2, String(document.pageCount).count)
            var result: [URL] = []

            for index in 0..<document.pageCount {
                try Task.checkCancellation()
                let output = try autoreleasepool {
                    guard let page = document.page(at: index) else { throw DocumentError.unreadableFile }
                    let size = try imageSize(for: page)
                    let image = page.thumbnail(of: size, for: .cropBox)
                    guard let data = image.jpegData(compressionQuality: 0.88) else { throw DocumentError.writeFailed }
                    let suffix = String(format: "%0*d", digits, index + 1)
                    let file = folder.file("\(base) - page \(suffix).jpg")
                    try data.write(to: file, options: .atomic)
                    return file
                }
                result.append(output)
            }
            return result
        }
    }

    static func savePDFEdit(_ edits: PDFEdits, original: URL, in folder: ScratchFolder) async throws -> URL {
        try await perform {
            let document = try readPDF(original)
            try edits.apply(to: document)
            let base = DocumentName.cleaned(original.deletingPathExtension().lastPathComponent, maxBytes: 165)
            let output = folder.file("\(base) Edited.pdf")
            guard document.write(to: output) else { throw DocumentError.writeFailed }
            _ = try readPDF(output)
            return output
        }
    }

    private static func imageSize(for page: PDFPage) throws -> CGSize {
        let size = page.bounds(for: .cropBox).size
        let longestSide = max(size.width, size.height)
        guard longestSide.isFinite, min(size.width, size.height) > 0 else { throw DocumentError.unreadableFile }
        let scale = min(2, 2200 / longestSide)
        return CGSize(width: max(1, (size.width * scale).rounded()), height: max(1, (size.height * scale).rounded()))
    }

    private static func writeImagePDF(count: Int, to output: URL, imageAt: (Int) throws -> UIImage) throws -> URL {
        guard count > 0 else { throw DocumentError.emptySelection }
        let defaultPage = CGRect(x: 0, y: 0, width: 612, height: 792)
        let renderer = UIGraphicsPDFRenderer(bounds: defaultPage)
        var renderingError: Error?

        do {
            try renderer.writePDF(to: output) { context in
                for index in 0..<count {
                    do {
                        try autoreleasepool {
                            try Task.checkCancellation()
                            let image = try imageAt(index)
                            guard image.size.width > 0, image.size.height > 0 else {
                                throw DocumentError.unreadableFile
                            }
                            let page = image.size.width > image.size.height
                                ? CGRect(x: 0, y: 0, width: 792, height: 612)
                                : defaultPage
                            let available = page.insetBy(dx: 18, dy: 18)
                            let scale = min(available.width / image.size.width, available.height / image.size.height)
                            let size = CGSize(width: image.size.width * scale, height: image.size.height * scale)
                            let frame = CGRect(x: page.midX - size.width / 2, y: page.midY - size.height / 2,
                                               width: size.width, height: size.height)
                            context.beginPage(withBounds: page, pageInfo: [:])
                            context.cgContext.setFillColor(UIColor.white.cgColor)
                            context.cgContext.fill(page)
                            image.draw(in: frame)
                        }
                    } catch {
                        renderingError = error
                        break
                    }
                }
            }
            if let renderingError { throw renderingError }
            return output
        } catch {
            try? FileManager.default.removeItem(at: output)
            throw error
        }
    }

    private static func perform<Result: Sendable>(_ work: @escaping @Sendable () throws -> Result) async throws -> Result {
        try Task.checkCancellation()
        let worker = Task.detached(priority: .userInitiated, operation: work)
        return try await withTaskCancellationHandler {
            try await worker.value
        } onCancel: {
            worker.cancel()
        }
    }
}
