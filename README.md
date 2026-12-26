# PDF Printer for Android

Native Kotlin and Jetpack Compose app for Android 9 and later. The Play Store build targets Android 16 (API 36).

## Build and test on the SSD

Open this directory as an Android Studio project or use its Gradle wrapper. On this Mac, use the SSD launcher for builds and emulator runs:

    ./tools/ssd-android gradle :app:assembleDebug :app:bundleRelease
    ./tools/ssd-android emulator -port 5584 -no-audio
    ANDROID_SERIAL=emulator-5584 ./tools/ssd-android gradle :app:connectedDebugAndroidTest

The launcher keeps the emulator data, Gradle home, and temporary files beside the project on the external volume. It uses the installed Android 16 Google Play emulator image. Set ANDROID_HOME if the Android SDK is installed in a different location.

The debug APK is in app/build/outputs/apk/debug. The release AAB is in app/build/outputs/bundle/release. Sign the release bundle with the app’s Play upload key before submitting it.

## Document workflows

The app stores documents and runs conversions and PDF edits on-device. Google Play services may download the camera scanner on first use. Photo import is available from the scan screen. Android print services handle printer discovery, selection, and print jobs.

Fill & Sign saves a separate PDF with updated form fields and placed text, dates, checkmarks, or signatures. The fields can be corrected in the copy, here and in other programs. With “Lock the answers” they become part of the pages and nobody can change them any more. Editable exports rebuild document content in DOCX, XLSX, PPTX, TXT, and CSV. Latin-script text recognition runs on-device for scanned pages. Review the reconstructed content and layout before using an export.

In the PDF viewer, tap the page number to jump to any page, or open the thumbnail grid to browse visually. PDFs saved in My Files reopen where you left off. Markup saves highlights, drawings, and comments as PDF annotations in a separate copy. Find searches selectable text, recognizes Latin-script text on image-only pages, and opens a match in the viewer. Save searchable PDF creates a copy with an invisible text layer.

Open or share modern Word, Excel, and PowerPoint files (DOCX, XLSX, and PPTX) to convert them on-device. Text and CSV imports use the same workflow. Preview the converted copy before printing. Some advanced Office layouts, embedded graphics, and formulas without saved results may need review. Web pages use Android’s print sheet to print or save a PDF.

Edit existing content lets you change or remove supported text blocks and replace or remove individual images in a copy. PDFs whose pages are scans can still be marked up or given searchable text.

Prepare print previews the layout, page range, paper, and orientation before opening Android’s print sheet. Photo preparation includes cropping, rotation, filters, and multiple photos per sheet. Print History shows jobs reported by Android, keeps reprint copies, and offers cancellation or restart when the current job supports it. Printer and scanner connections can read supply levels from compatible IPP printers and receive scans from AirScan devices.

The introduction has three pages and can be skipped on each. A file that is opened or shared before there is a plan waits for up to 24 hours. The page with the prices and My Files name it, and it opens once the plan is started or restored.

Long work, such as an export of many pages, goes on while another app is open. A notification shows the page it is at and can cancel it, and another one says when it is finished. After three seconds the window with the progress offers to ask for the permission for notifications. If Android closes the app before the work is finished, the app says so at the next start.

Links and comments in a PDF answer to a tap. A link to another page goes there. A website, an email address or a phone number is shown first and opens after a yes. A comment opens with its replies. Text on a page can’t be selected and copied yet.

My Files supports folders, favorites, and multi-select actions. Files moved to Recently Deleted can be restored to their previous folder until permanently deleted. Existing files appear in My Files without migration.

Open password-protected PDFs with their password. Print and Find follow the PDF’s permissions. Protected copies use AES-256, and print jobs from protected PDFs do not keep a decrypted reprint copy. Passwords are held in memory while needed for the open document.

Permanent redaction creates a separate image-only PDF. It replaces masked pixels before writing the new file and discards the original text layer, attachments, annotations, and source metadata. Redacted copies made from an unlocked password-protected PDF retain password protection.

## Google Play billing

Release builds use the PDF Printer RevenueCat project. Google Play provides localized prices, checkout, and trial eligibility. The `default` RevenueCat offering maps `pdf_printer_premium:weekly` and `pdf_printer_premium:yearly` to the `premium` entitlement. Weekly accepts the Play offer `three-day-trial`. Set the U.S. base prices in Play Console to $6.99/week and $49.99/year.

Debug builds use local test access by default. For a store-backed debug build, set `PDF_PRINTER_REVENUECAT_ANDROID_KEY` to the project's public Google Play SDK key as an environment variable or a Gradle property. Google Play license testers can check checkout on the internal track. RevenueCat manages purchase verification with the app-specific Google service-account connection.

For Google’s reviewers, hold the title “PRINT. SCAN. GET IT DONE.” on the page with the prices for a second. A window asks for the reviewer code. Nothing on the page points to it, because customers have no code. Owner step: write this, together with the code, into Play Console under App content > App access.

Before rolling out, verify checkout and restore with a license tester and confirm all regional prices against the approved Stoic Widgets adjustments.

Owner step for the release: the app uses a foreground service of the type “data sync” for work on local files. Play Console asks for it under App content > Foreground service permissions. Choose the processing of local files, and say that people start the work themselves, for example with “PDF to Images”, and see its progress in the notification. Google also asks for a short video of this.
