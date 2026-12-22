import PDFKit
import UIKit
import XCTest
@testable import PDFPrinter

final class DocumentWorkflowTests: XCTestCase {
    func testOrderedImagesRoundTripThroughPDFAndJPEG() async throws {
        let inputs = try ScratchFolder()
        let first = inputs.file("First.png")
        let second = inputs.file("Second.png")
        try writeImage(.red, size: CGSize(width: 320, height: 180), to: first)
        try writeImage(.green, size: CGSize(width: 180, height: 320), to: second)

        let output = try ScratchFolder()
        let converted = try await DocumentProcessor.imagesToPDF([second, first], in: output, name: "Ordered")
        let pdf = try DocumentProcessor.readPDF(converted)
        XCTAssertEqual(pdf.pageCount, 2)
        XCTAssertEqual(pdf.page(at: 0)?.bounds(for: .mediaBox).size, CGSize(width: 612, height: 792))
        XCTAssertEqual(pdf.page(at: 1)?.bounds(for: .mediaBox).size, CGSize(width: 792, height: 612))

        let pages = try await DocumentProcessor.pdfToImages(converted, in: output)
        XCTAssertEqual(pages.map(\.lastPathComponent), ["Ordered - page 01.jpg", "Ordered - page 02.jpg"])
        let green = try centerPixel(of: pages[0])
        let red = try centerPixel(of: pages[1])
        XCTAssertGreaterThan(green[1], 200)
        XCTAssertLessThan(green[0], 30)
        XCTAssertGreaterThan(red[0], 200)
        XCTAssertLessThan(red[1], 30)
    }

    func testEditedCopyRetainsOrderRotationAndEditableText() async throws {
        let folder = try ScratchFolder()
        let source = folder.file("Original.pdf")
        try writePDF(["First page", "Second page", "Third page"], to: source)
        let originalBytes = try Data(contentsOf: source)
        let document = try DocumentProcessor.readPDF(source)

        var edits = PDFEdits(document: document)
        edits.pages.swapAt(0, 1)
        edits.pages.removeLast()
        edits.pages[0].rotation = 90
        let box = PDFTextBox(text: "Reviewed", bounds: CGRect(x: 120, y: 180, width: 160, height: 44))
        edits.pages[0].textBoxes.append(box)
        let firstCopy = try await DocumentProcessor.savePDFEdit(edits, original: source, in: folder)

        let reopened = try DocumentProcessor.readPDF(firstCopy)
        XCTAssertEqual(reopened.pageCount, 2)
        XCTAssertTrue(reopened.page(at: 0)?.string?.contains("Second page") == true)
        XCTAssertTrue(reopened.page(at: 1)?.string?.contains("First page") == true)
        XCTAssertEqual(reopened.page(at: 0)?.rotation, 90)
        let reopenedEdits = PDFEdits(document: reopened)
        XCTAssertEqual(reopenedEdits.pages[0].textBoxes, [box])
        XCTAssertTrue(reopened.page(at: 0)?.annotations.first?.shouldPrint == true)

        var secondEdits = reopenedEdits
        secondEdits.pages[0].textBoxes.removeAll()
        let secondCopy = try await DocumentProcessor.savePDFEdit(secondEdits, original: firstCopy, in: folder)
        XCTAssertTrue(PDFEdits(document: try DocumentProcessor.readPDF(secondCopy)).pages[0].textBoxes.isEmpty)
        XCTAssertEqual(try Data(contentsOf: source), originalBytes)
    }

    func testDamagedLockedAndUnsupportedInputs() throws {
        let folder = try ScratchFolder()
        let damaged = folder.file("Damaged.pdf")
        try Data("not a document".utf8).write(to: damaged)
        XCTAssertThrowsError(try DocumentProcessor.validate(damaged)) {
            XCTAssertEqual($0 as? DocumentError, .unreadableFile)
        }

        let input = folder.file("Input.pdf")
        let locked = folder.file("Locked.pdf")
        try writePDF(["Password protected"], to: input)
        let document = try DocumentProcessor.readPDF(input)
        XCTAssertTrue(document.write(to: locked, withOptions: [.ownerPasswordOption: "Owner", .userPasswordOption: "Reader"]))
        XCTAssertThrowsError(try DocumentProcessor.validate(locked)) {
            XCTAssertEqual($0 as? DocumentError, .lockedPDF)
        }

        XCTAssertThrowsError(try DocumentProcessor.validate(folder.file("Spreadsheet.xlsx"))) {
            XCTAssertEqual($0 as? DocumentError, .unsupportedFile)
        }
    }

    func testLibraryPublishesWholeBatchesAndPreservesStableIDs() async throws {
        let sandbox = try ScratchFolder()
        let root = sandbox.file("Library")
        let original = sandbox.file("Sample.pdf")
        try writePDF(["One"], to: original)
        let library = DocumentRepository(root: root)
        let inserted = try await library.insert([original, original])
        XCTAssertEqual(inserted.count, 2)
        XCTAssertNotEqual(inserted[0].id, inserted[1].id)

        do {
            _ = try await library.insert([original, sandbox.file("Missing.pdf")])
            XCTFail("An incomplete batch must fail.")
        } catch {
            let afterFailure = try await library.allItems()
            XCTAssertEqual(Set(afterFailure.map(\.id)), Set(inserted.map(\.id)))
        }

        try FileManager.default.removeItem(at: original)
        try await library.rename(inserted[0].id, to: "Renamed")
        let reopenedLibrary = DocumentRepository(root: root)
        let reopened = try await reopenedLibrary.allItems()
        let renamed = try XCTUnwrap(reopened.first { $0.id == inserted[0].id })
        XCTAssertEqual(renamed.filename, "Renamed.pdf")
        XCTAssertEqual(try DocumentProcessor.readPDF(renamed.url).pageCount, 1)
        try await reopenedLibrary.remove(renamed.id)
        let remaining = try await reopenedLibrary.allItems()
        XCTAssertEqual(remaining.map(\.id), [inserted[1].id])
    }

    func testCancelledConversionDoesNotPublishAFile() async throws {
        let folder = try ScratchFolder()
        let image = folder.file("Photo.png")
        try writeImage(.blue, size: CGSize(width: 200, height: 200), to: image)
        let worker = Task {
            withUnsafeCurrentTask { $0?.cancel() }
            return try await DocumentProcessor.imagesToPDF([image], in: folder, name: "Cancelled")
        }
        do {
            _ = try await worker.value
            XCTFail("Expected conversion to be cancelled.")
        } catch is CancellationError {
            XCTAssertFalse(FileManager.default.fileExists(atPath: folder.file("Cancelled.pdf").path))
        }
    }

    private func writeImage(_ color: UIColor, size: CGSize, to url: URL) throws {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: size, format: format).image {
            color.setFill()
            $0.fill(CGRect(origin: .zero, size: size))
        }
        try XCTUnwrap(image.pngData()).write(to: url)
    }

    private func writePDF(_ pages: [String], to url: URL) throws {
        let renderer = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 420, height: 540))
        try renderer.writePDF(to: url) { context in
            for page in pages {
                context.beginPage()
                (page as NSString).draw(at: CGPoint(x: 35, y: 42), withAttributes: [.font: UIFont.systemFont(ofSize: 24)])
            }
        }
    }

    private func centerPixel(of url: URL) throws -> [UInt8] {
        let image = try XCTUnwrap(UIImage(contentsOfFile: url.path)?.cgImage)
        let pixel = try XCTUnwrap(image.cropping(to: CGRect(x: image.width / 2, y: image.height / 2, width: 1, height: 1)))
        var bytes = [UInt8](repeating: 0, count: 4)
        try bytes.withUnsafeMutableBytes { buffer in
            let context = try XCTUnwrap(CGContext(data: buffer.baseAddress, width: 1, height: 1, bitsPerComponent: 8,
                                                  bytesPerRow: 4, space: CGColorSpaceCreateDeviceRGB(),
                                                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
            context.draw(pixel, in: CGRect(x: 0, y: 0, width: 1, height: 1))
        }
        return bytes
    }
}
