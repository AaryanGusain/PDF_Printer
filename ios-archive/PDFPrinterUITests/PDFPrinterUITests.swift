import XCTest

final class PDFPrinterUITests: XCTestCase {
    override func setUp() {
        continueAfterFailure = false
    }

    func testOnboardingOffersAndAccessPersistAcrossRelaunch() {
        let app = launch()
        XCTAssertTrue(app.staticTexts["Scan, edit, and convert PDFs"].waitForExistence(timeout: 8))
        app.buttons["onboarding-next"].tap()
        XCTAssertTrue(app.staticTexts["Print from your iPhone"].waitForExistence(timeout: 4))
        app.buttons["onboarding-next"].tap()
        XCTAssertTrue(app.staticTexts["AirPrint preview"].waitForExistence(timeout: 4))
        app.buttons["onboarding-next"].tap()

        let unlock = app.buttons["unlock-test-access"]
        XCTAssertTrue(unlock.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["plan-weekly"].exists)
        app.buttons["plan-yearly"].tap()
        app.terminate()
        app.launch()
        XCTAssertTrue(unlock.waitForExistence(timeout: 8))
        unlock.tap()
        XCTAssertTrue(app.buttons["home-scan"].waitForExistence(timeout: 5))
        app.terminate()
        app.launch()
        XCTAssertTrue(app.buttons["home-scan"].waitForExistence(timeout: 8))
    }

    func testOnboardingAccessibility() {
        let app = launch()
        XCTAssertTrue(app.buttons["onboarding-next"].waitForExistence(timeout: 8))
        tryAudit(app)
    }

    func testConvertFromMyFilesAndPersistOutput() {
        let app = launch(arguments: ["--start-unlocked", "--seed-library"])
        let tools = app.tabBars.buttons["Tools"]
        XCTAssertTrue(tools.waitForExistence(timeout: 8))
        tools.tap()
        let conversion = button(containing: "PDF to Images", in: app)
        XCTAssertTrue(conversion.waitForExistence(timeout: 4))
        conversion.tap()
        button(containing: "Choose a saved file", in: app).tap()

        let sample = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Sample PDF")).firstMatch
        XCTAssertTrue(sample.waitForExistence(timeout: 8))
        sample.tap()
        XCTAssertTrue(app.navigationBars["Exported Images"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["Share images"].exists)
        XCTAssertTrue(app.staticTexts["2 JPEGs saved to My Files."].exists)

        app.terminate()
        app.launch()
        let library = app.tabBars.buttons["My Files"]
        XCTAssertTrue(library.waitForExistence(timeout: 8))
        library.tap()
        XCTAssertTrue(app.staticTexts["Sample PDF - page 01"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Sample PDF - page 02"].exists)
        XCTAssertTrue(app.staticTexts["Sample PDF"].exists)
    }

    func testEditTextAndSaveCopyInNormalFlow() {
        let app = launch(arguments: ["--start-unlocked", "--seed-library"])
        let files = app.tabBars.buttons["My Files"]
        XCTAssertTrue(files.waitForExistence(timeout: 8))
        files.tap()
        let sample = app.staticTexts["Sample PDF"]
        XCTAssertTrue(sample.waitForExistence(timeout: 8))
        sample.tap()

        let edit = app.buttons["Edit"]
        XCTAssertTrue(edit.waitForExistence(timeout: 5))
        edit.tap()
        let add = app.buttons["Add Text"]
        XCTAssertTrue(add.waitForExistence(timeout: 5))
        add.tap()

        let text = app.descendants(matching: .any).matching(identifier: "pdf-text-input").firstMatch
        XCTAssertTrue(text.waitForExistence(timeout: 5))
        text.tap()
        text.typeText("Reviewed")
        app.buttons["Place"].tap()
        app.buttons["Place in center"].tap()
        app.buttons["Save a Copy"].tap()
        XCTAssertTrue(app.navigationBars["Sample PDF Edited"].waitForExistence(timeout: 10))
        let print = app.buttons["Print"]
        XCTAssertTrue(print.exists)
        print.tap()
        let printOptions = app.staticTexts["Printer"]
        XCTAssertTrue(printOptions.waitForExistence(timeout: 8))
        let close = app.buttons.matching(NSPredicate(format: "label IN %@", ["Close", "Cancel"])).firstMatch
        if close.exists { close.tap() }
    }

    func testCameraFallbackAndPrinterSetup() {
        let app = launch(arguments: ["--start-unlocked"])
        let scan = app.buttons["home-scan"]
        XCTAssertTrue(scan.waitForExistence(timeout: 8))
        scan.tap()
        XCTAssertTrue(button(containing: "Choose photos", in: app).waitForExistence(timeout: 5))
        app.buttons["Done"].tap()
        app.buttons["Print"].tap()
        let setup = button(containing: "Set Up Printer", in: app)
        XCTAssertTrue(setup.waitForExistence(timeout: 5))
        setup.tap()
        XCTAssertTrue(app.buttons["Choose printer"].waitForExistence(timeout: 5))
    }

    private func launch(arguments: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["--ui-test-session", UUID().uuidString] + arguments
        app.launch()
        return app
    }

    private func button(containing text: String, in app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
    }

    private func tryAudit(_ app: XCUIApplication) {
        do {
            try app.performAccessibilityAudit(for: [.hitRegion, .sufficientElementDescription, .textClipped])
        } catch {
            XCTFail("Onboarding accessibility audit failed: \(error.localizedDescription)")
        }
    }
}
