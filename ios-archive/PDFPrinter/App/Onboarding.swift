import SwiftUI

struct OnboardingView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var step = Step.documents
    let onFinish: () -> Void

    private enum Step: Int, CaseIterable {
        case documents, printing, preview

        var title: String {
            switch self {
            case .documents: "Scan, edit, and convert PDFs"
            case .printing: "Print from your iPhone"
            case .preview: "Choose a printer with AirPrint"
            }
        }

        var detail: String {
            switch self {
            case .documents: "Turn paper or photos into PDFs, add text, and organize all your pages in one place."
            case .printing: "Send a PDF, scan, or photo to an AirPrint printer right from your phone."
            case .preview: "When you’re ready to print, iOS will show the printers available to you."
            }
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Label("PDF Printer", systemImage: "doc.on.doc.fill")
                    .font(.headline)
                    .foregroundStyle(Palette.iconInk)
                Spacer()
                if step != .documents {
                    Button("Back", systemImage: "chevron.left") { show(step.rawValue - 1) }
                        .font(.subheadline.weight(.semibold))
                        .frame(minHeight: 44)
                }
            }
            .padding(.horizontal, 24)
            .frame(minHeight: 54)

            ScrollView {
                VStack(alignment: .leading, spacing: 21) {
                    if step == .preview {
                        PrinterIllustration(confirmed: true)
                    } else {
                        FallingIcons(printing: step == .printing)
                    }
                    VStack(alignment: .leading, spacing: 10) {
                        if step == .preview {
                            Label("AirPrint preview", systemImage: "play.rectangle")
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(Palette.iconInk)
                        }
                        Text(step.title)
                            .font(.system(.largeTitle, design: .default, weight: .bold))
                            .accessibilityAddTraits(.isHeader)
                            .accessibilityIdentifier("onboarding-title")
                            .accessibilityValue("Step \(step.rawValue + 1) of \(Step.allCases.count)")
                        Text(step.detail)
                            .font(.body)
                            .foregroundStyle(.secondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .id(step)
                .padding(.horizontal, 24)
                .padding(.top, 16)
                .padding(.bottom, 20)
            }
            .scrollBounceBehavior(.basedOnSize)

            VStack(spacing: 17) {
                HStack(spacing: 6) {
                    ForEach(Step.allCases, id: \.self) { item in
                        Capsule()
                            .fill(item == step ? Palette.blue : Palette.softBlue)
                            .frame(width: item == step ? 21 : 7, height: 7)
                    }
                }
                .accessibilityHidden(true)
                PrimaryButton(title: step == .preview ? "See plans" : "Continue", icon: "arrow.right") {
                    if step == .preview { onFinish() } else { show(step.rawValue + 1) }
                }
                .accessibilityIdentifier("onboarding-next")
            }
            .padding(.horizontal, 24)
            .padding(.bottom, 12)
            .padding(.top, 12)
        }
        .background(Palette.canvas.ignoresSafeArea())
    }

    private func show(_ index: Int) {
        guard let next = Step(rawValue: index) else { return }
        withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.20)) { step = next }
    }
}

private struct FallingIcons: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var settled = false
    let printing: Bool

    var body: some View {
        GeometryReader { geometry in
            let scale = min(geometry.size.width / 340, geometry.size.height / 280)
            ZStack {
                IllustrationGrid()
                ZStack {
                    RoundedRectangle(cornerRadius: 25).strokeBorder(.white.opacity(0.22), style: StrokeStyle(lineWidth: 1, dash: [4, 6]))
                        .frame(width: 158, height: 161)
                        .rotationEffect(.degrees(-13))
                        .offset(x: -8, y: 6)
                    icon(printing ? "printer.fill" : "doc.fill", size: 112, tint: .white, ink: Palette.blue, angle: -11)
                        .offset(x: -12, y: settled ? 8 : -155)
                        .animation(motion(delay: 0.03), value: settled)
                    icon(printing ? "photo.fill" : "text.viewfinder", size: 66, tint: Palette.ice, ink: Palette.ink, angle: 14)
                        .offset(x: 97, y: settled ? -62 : -184)
                        .animation(motion(delay: 0.16), value: settled)
                    icon(printing ? "wifi" : "photo.on.rectangle.angled", size: 61, tint: Color(red: 0.77, green: 0.96, blue: 0.86), ink: Palette.ink, angle: -15)
                        .offset(x: -108, y: settled ? -72 : -190)
                        .animation(motion(delay: 0.09), value: settled)
                    icon(printing ? "doc.fill" : "textformat", size: 57, tint: Color(red: 1, green: 0.85, blue: 0.69), ink: Palette.ink, angle: 12)
                        .offset(x: 92, y: settled ? 79 : -205)
                        .animation(motion(delay: 0.21), value: settled)
                    Image(systemName: "sparkle")
                        .font(.system(size: 23, weight: .medium))
                        .foregroundStyle(Palette.ice)
                        .offset(x: -99, y: 71)
                        .opacity(settled ? 1 : 0)
                }
                .frame(width: 340, height: 280)
                .scaleEffect(scale)
                .position(x: geometry.size.width / 2, y: geometry.size.height / 2)
            }
        }
        .frame(height: 282)
        .background {
            RoundedRectangle(cornerRadius: 28)
                .fill(LinearGradient(colors: [Palette.blue, Color(red: 0.17, green: 0.23, blue: 0.67)],
                                     startPoint: .topLeading, endPoint: .bottomTrailing))
        }
        .clipShape(.rect(cornerRadius: 28))
        .accessibilityHidden(true)
        .onAppear { settled = true }
    }

    private func motion(delay: Double) -> Animation? {
        reduceMotion ? nil : .spring(response: 0.57, dampingFraction: 0.72).delay(delay)
    }

    private func icon(_ symbol: String, size: CGFloat, tint: Color, ink: Color, angle: Double) -> some View {
        Image(systemName: symbol)
            .font(.system(size: size * 0.42, weight: .semibold))
            .foregroundStyle(ink)
            .frame(width: size, height: size)
            .background(tint, in: .rect(cornerRadius: size * 0.23))
            .shadow(color: Palette.ink.opacity(0.34), radius: 12, x: 0, y: 8)
            .rotationEffect(.degrees(angle))
    }
}

struct IllustrationGrid: View {
    var body: some View {
        Canvas { context, size in
            var lines = Path()
            for x in stride(from: 0.0, through: size.width, by: 23) {
                lines.move(to: CGPoint(x: x, y: 0))
                lines.addLine(to: CGPoint(x: x, y: size.height))
            }
            for y in stride(from: 0.0, through: size.height, by: 23) {
                lines.move(to: CGPoint(x: 0, y: y))
                lines.addLine(to: CGPoint(x: size.width, y: y))
            }
            context.stroke(lines, with: .color(.white.opacity(0.14)), lineWidth: 0.7)
        }
        .accessibilityHidden(true)
    }
}

struct PrinterIllustration: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var appeared = false
    let confirmed: Bool
    var height: CGFloat = 248

    var body: some View {
        GeometryReader { geometry in
            let scale = min(geometry.size.width / 320, geometry.size.height / 224)
            ZStack {
                IllustrationGrid()
                ZStack {
                    Circle()
                        .strokeBorder(.white.opacity(0.54), style: StrokeStyle(lineWidth: 1.3, dash: [4, 6]))
                        .frame(width: 179, height: 179)
                    paper(lines: 2)
                        .frame(width: 101, height: 84)
                        .rotationEffect(.degrees(-7))
                        .offset(y: appeared || reduceMotion ? -49 : -13)
                    RoundedRectangle(cornerRadius: 25)
                        .fill(Palette.ink)
                        .frame(width: 189, height: 96)
                        .offset(y: 14)
                    RoundedRectangle(cornerRadius: 24)
                        .fill(LinearGradient(colors: [.white, Palette.ice], startPoint: .top, endPoint: .bottom))
                        .frame(width: 189, height: 82)
                        .offset(y: 8)
                    Capsule()
                        .fill(Palette.ink)
                        .frame(width: 107, height: 13)
                        .offset(y: 32)
                    paper(lines: 3)
                        .frame(width: 94, height: 61)
                        .offset(y: appeared || reduceMotion ? 58 : 38)
                        .scaleEffect(x: 1, y: appeared || reduceMotion ? 1 : 0.18, anchor: .top)
                    Circle()
                        .fill(Palette.blue)
                        .frame(width: 8)
                        .offset(x: 70, y: -13)
                    Image(systemName: confirmed ? "checkmark" : "wifi")
                        .font(.system(size: 20, weight: .bold))
                        .foregroundStyle(Palette.ink)
                        .frame(width: 44, height: 44)
                        .background(Color(red: 0.76, green: 0.96, blue: 0.87), in: .circle)
                        .scaleEffect(appeared || reduceMotion ? 1 : 0.35)
                        .opacity(appeared || reduceMotion ? 1 : 0)
                        .offset(x: 99, y: -64)
                }
                .frame(width: 320, height: 224)
                .scaleEffect(scale)
                .position(x: geometry.size.width / 2, y: geometry.size.height / 2)
            }
        }
        .frame(height: height)
        .background(LinearGradient(colors: [Palette.blue, Color(red: 0.29, green: 0.51, blue: 0.94)],
                                   startPoint: .bottomLeading, endPoint: .topTrailing), in: .rect(cornerRadius: 28))
        .clipShape(.rect(cornerRadius: 28))
        .accessibilityHidden(true)
        .onAppear {
            withAnimation(reduceMotion ? nil : .spring(response: 0.61, dampingFraction: 0.72).delay(0.15)) {
                appeared = true
            }
        }
    }

    private func paper(lines: Int) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            ForEach(0..<lines, id: \.self) { line in
                Capsule().fill(Palette.blue.opacity(line == 0 ? 0.82 : 0.27))
                    .frame(width: line == lines - 1 ? 36 : 58, height: 4)
            }
        }
        .padding(11)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
        .background(.white, in: .rect(cornerRadius: 9))
        .shadow(color: Palette.ink.opacity(0.18), radius: 4, y: 2)
    }
}

struct OfferView: View {
    enum Plan: String, CaseIterable, Identifiable {
        case weekly = "Weekly"
        case yearly = "Yearly"

        var id: Self { self }
        var subtitle: String {
            switch self {
            case .weekly: "3-day trial for eligible subscribers, then billed weekly"
            case .yearly: "Billed yearly, starting at purchase"
            }
        }
    }

    @State private var selected: Plan = .weekly
    let onUnlock: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                PrinterIllustration(confirmed: false, height: 170)
                VStack(alignment: .leading, spacing: 10) {
                    Text("Subscription preview")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(Palette.iconInk)
                    Text("Scan, edit, and print in one app")
                        .font(.system(.largeTitle, weight: .bold))
                        .accessibilityAddTraits(.isHeader)
                    Label("Scan paper into multipage PDFs", systemImage: "viewfinder")
                    Label("Edit pages and convert images", systemImage: "doc")
                    Label("Print PDFs and photos with AirPrint", systemImage: "printer")
                }
                .font(.subheadline)

                VStack(spacing: 9) {
                    ForEach(Plan.allCases) { plan in
                        planRow(plan)
                    }
                }
            }
            .padding(.horizontal, 24)
            .padding(.vertical, 16)
        }
        .scrollBounceBehavior(.basedOnSize)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: 7) {
                PrimaryButton(title: "Unlock test access", action: onUnlock)
                    .accessibilityIdentifier("unlock-test-access")
                Text("Test access is free. No subscription starts.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
            .padding(.horizontal, 24)
            .padding(.vertical, 12)
            .background(Palette.canvas)
        }
        .background(Palette.canvas.ignoresSafeArea())
    }

    private func planRow(_ plan: Plan) -> some View {
        Button {
            selected = plan
        } label: {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(plan.rawValue).font(.headline)
                    Text(plan.subtitle).font(.subheadline).foregroundStyle(.secondary)
                }
                Spacer(minLength: 0)
                Image(systemName: selected == plan ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(selected == plan ? Palette.iconInk : Color.secondary)
                    .accessibilityHidden(true)
            }
            .padding(13)
            .background(selected == plan ? Palette.softBlue : Palette.card, in: .rect(cornerRadius: 16))
            .overlay { RoundedRectangle(cornerRadius: 16).strokeBorder(selected == plan ? Palette.iconInk : Palette.divider) }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(selected == plan ? .isSelected : [])
        .accessibilityIdentifier("plan-\(plan.rawValue.lowercased())")
    }
}
