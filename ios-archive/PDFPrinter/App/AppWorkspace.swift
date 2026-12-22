import SwiftUI

enum WorkspaceSheet: Identifiable {
    case source(WorkflowMode), scan

    var id: String {
        switch self {
        case .source(let mode): mode.rawValue
        case .scan: "scan"
        }
    }
}

struct AppWorkspace: View {
    private enum Tab { case home, files, tools }

    @State private var tab: Tab = .home
    @State private var sheet: WorkspaceSheet?

    var body: some View {
        TabView(selection: $tab) {
            NavigationStack {
                HomeView(present: { sheet = $0 }, openFiles: { tab = .files })
            }
            .tag(Tab.home)
            .tabItem { Label("Home", systemImage: "house") }

            NavigationStack {
                MyFilesView(onImport: { sheet = .source(.open) })
            }
            .tag(Tab.files)
            .tabItem { Label("My Files", systemImage: "folder") }

            NavigationStack {
                ToolsView(present: { sheet = $0 })
            }
            .tag(Tab.tools)
            .tabItem { Label("Tools", systemImage: "square.grid.2x2") }
        }
        .sheet(item: $sheet) { flow in
            switch flow {
            case .source(let mode):
                SourceWorkflow(mode: mode)
            case .scan:
                NavigationStack {
                    ScanWorkflow()
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) {
                                Button("Done") { sheet = nil }
                            }
                        }
                }
            }
        }
    }
}

private struct HomeView: View {
    @Environment(DocumentLibrary.self) private var library
    let present: (WorkspaceSheet) -> Void
    let openFiles: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 23) {
                Label("PDF Printer", systemImage: "doc.on.doc.fill")
                    .font(.headline)
                    .foregroundStyle(Palette.iconInk)
                    .accessibilityIdentifier("home-brand")

                Button { present(.scan) } label: {
                    scanCard
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("home-scan")

                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 10) { quickActions }
                    VStack(spacing: 10) { quickActions }
                }

                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        SectionTitle(title: "Recent files")
                        if !library.recentItems.isEmpty {
                            Button("See all", action: openFiles)
                                .font(.subheadline.weight(.semibold))
                                .fixedSize()
                                .frame(minHeight: 44)
                        }
                    }
                    if library.recentItems.isEmpty {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("No recent files").font(.headline)
                            Text("Scan a document or open a file to get started.")
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        }
                        .padding(17)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(Palette.card, in: .rect(cornerRadius: 19))
                        .overlay { RoundedRectangle(cornerRadius: 19).strokeBorder(Palette.divider) }
                    } else {
                        ForEach(library.recentItems) { item in
                            NavigationLink {
                                DocumentDetail(item: item)
                            } label: {
                                DocumentRow(item: item, bordered: true)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 13)
            .padding(.bottom, 20)
        }
        .background(Palette.canvas.ignoresSafeArea())
        .toolbar(.hidden, for: .navigationBar)
    }

    private var scanCard: some View {
        ZStack(alignment: .leading) {
            IllustrationGrid()
                .opacity(0.60)
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 9) {
                    Text("Scan document")
                        .font(.system(.title, weight: .bold))
                    Text("Turn paper into a PDF.")
                        .font(.subheadline)
                        .foregroundStyle(.white.opacity(0.89))
                    Image(systemName: "arrow.right")
                        .font(.subheadline.weight(.semibold))
                        .frame(width: 35, height: 35)
                        .background(.white.opacity(0.17), in: .circle)
                        .padding(.top, 6)
                        .accessibilityHidden(true)
                }
                Spacer(minLength: 0)
                DocumentMotif()
            }
            .padding(20)
        }
        .frame(minHeight: 159)
        .foregroundStyle(.white)
        .background(LinearGradient(colors: [Palette.blue, Color(red: 0.22, green: 0.31, blue: 0.78)],
                                   startPoint: .topLeading, endPoint: .bottomTrailing), in: .rect(cornerRadius: 23))
        .clipShape(.rect(cornerRadius: 23))
        .contentShape(.rect)
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder private var quickActions: some View {
        Button { present(.source(.open)) } label: {
            QuickAction(title: "Open", icon: "folder")
        }
        .buttonStyle(.plain)
        Button { present(.source(.print)) } label: {
            QuickAction(title: "Print", icon: "printer")
        }
        .buttonStyle(.plain)
    }
}

private struct DocumentMotif: View {
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        if !typeSize.isAccessibilitySize {
            ZStack {
                RoundedRectangle(cornerRadius: 13)
                    .strokeBorder(.white.opacity(0.60), style: StrokeStyle(lineWidth: 1, dash: [3, 4]))
                    .frame(width: 77, height: 97)
                    .rotationEffect(.degrees(-15))
                    .offset(x: -5, y: 4)
                Image(systemName: "text.viewfinder")
                    .font(.system(size: 34, weight: .medium))
                    .foregroundStyle(Palette.blue)
                    .frame(width: 72, height: 88)
                    .background(.white, in: .rect(cornerRadius: 13))
                    .rotationEffect(.degrees(11))
                    .offset(x: 6, y: -3)
            }
            .frame(width: 97, height: 116)
            .accessibilityHidden(true)
        }
    }
}

private struct QuickAction: View {
    let title: String
    let icon: String

    var body: some View {
        HStack(spacing: 9) {
            IconTile(name: icon, size: 36)
            Text(title).font(.headline)
            Spacer(minLength: 4)
            Image(systemName: "chevron.right")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)
        }
        .padding(12)
        .frame(minHeight: 60)
        .background(Palette.card, in: .rect(cornerRadius: 17))
        .overlay { RoundedRectangle(cornerRadius: 17).strokeBorder(Palette.divider) }
        .contentShape(.rect)
        .accessibilityElement(children: .combine)
    }
}

private struct ToolsView: View {
    let present: (WorkspaceSheet) -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 21) {
                VStack(alignment: .leading, spacing: 9) {
                    SectionTitle(title: "Convert")
                    tool(.imagesToPDF, subtitle: "Combine photos into one PDF", icon: "photo.on.rectangle")
                    tool(.pdfToImages, subtitle: "Save each PDF page as a JPEG", icon: "photo")
                }
                VStack(alignment: .leading, spacing: 9) {
                    SectionTitle(title: "Edit")
                    tool(.editPDF, subtitle: "Add text and organize pages", icon: "square.and.pencil")
                }
            }
            .padding(20)
        }
        .background(Palette.canvas.ignoresSafeArea())
        .navigationTitle("Tools")
    }

    private func tool(_ mode: WorkflowMode, subtitle: String, icon: String) -> some View {
        Button { present(.source(mode)) } label: {
            ActionRow(title: mode.title, subtitle: subtitle, icon: icon)
        }
        .buttonStyle(.plain)
    }
}
