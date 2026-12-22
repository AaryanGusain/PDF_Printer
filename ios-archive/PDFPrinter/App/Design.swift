import SwiftUI

enum Palette {
    static let blue = Color(red: 0.24, green: 0.37, blue: 0.96)
    static let ice = Color(red: 0.80, green: 0.88, blue: 1.00)
    static let ink = Color(red: 0.08, green: 0.12, blue: 0.26)

    static let canvas = Color(light: UIColor(red: 0.96, green: 0.96, blue: 0.94, alpha: 1),
                              dark: UIColor(red: 0.08, green: 0.10, blue: 0.15, alpha: 1))
    static let card = Color(light: .white, dark: UIColor(red: 0.13, green: 0.16, blue: 0.22, alpha: 1))
    static let softBlue = Color(light: UIColor(red: 0.89, green: 0.92, blue: 1, alpha: 1),
                                dark: UIColor(red: 0.20, green: 0.24, blue: 0.41, alpha: 1))
    static let iconInk = Color(light: UIColor(red: 0.16, green: 0.26, blue: 0.76, alpha: 1),
                               dark: UIColor(red: 0.69, green: 0.77, blue: 1, alpha: 1))
    static let divider = Color.primary.opacity(0.09)
}

private extension Color {
    init(light: UIColor, dark: UIColor) {
        self.init(uiColor: UIColor { $0.userInterfaceStyle == .dark ? dark : light })
    }
}

struct PrimaryButton: View {
    let title: String
    var icon: String? = nil
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 9) {
                if let icon { Image(systemName: icon).accessibilityHidden(true) }
                Text(title).multilineTextAlignment(.center)
            }
            .font(.headline)
            .frame(maxWidth: .infinity, minHeight: 54)
            .padding(.horizontal, 14)
            .contentShape(.rect)
        }
        .buttonStyle(PrimaryActionStyle())
        .accessibilityLabel(title)
    }
}

private struct PrimaryActionStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(.white)
            .background(Palette.blue, in: .rect(cornerRadius: 17))
            .opacity(isEnabled ? (configuration.isPressed ? 0.82 : 1) : 0.52)
    }
}

struct IconTile: View {
    let name: String
    var size: CGFloat = 44

    var body: some View {
        Image(systemName: name)
            .font(.system(size: size * 0.43, weight: .semibold))
            .foregroundStyle(Palette.iconInk)
            .frame(width: size, height: size)
            .background(Palette.softBlue, in: .rect(cornerRadius: size * 0.28))
            .accessibilityHidden(true)
    }
}

struct ActionRow: View {
    let title: String
    let subtitle: String
    let icon: String
    var trailingIcon = "chevron.right"

    var body: some View {
        HStack(spacing: 14) {
            IconTile(name: icon)
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.headline).foregroundStyle(.primary)
                Text(subtitle).font(.subheadline).foregroundStyle(.secondary)
            }
            Spacer(minLength: 4)
            Image(systemName: trailingIcon)
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)
        }
        .padding(13)
        .frame(minHeight: 68)
        .background(Palette.card, in: .rect(cornerRadius: 19))
        .overlay { RoundedRectangle(cornerRadius: 19).strokeBorder(Palette.divider) }
        .contentShape(.rect)
        .accessibilityElement(children: .combine)
    }
}

struct SectionTitle: View {
    let title: String

    var body: some View {
        Text(title)
            .font(.title3.weight(.semibold))
            .accessibilityAddTraits(.isHeader)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

struct UserNotice: Identifiable {
    let id = UUID()
    let title: String
    let message: String

    init(_ error: Error, title: String = "Something went wrong") {
        self.title = title
        message = error.localizedDescription
    }
}

extension View {
    func documentNotice(_ notice: Binding<UserNotice?>) -> some View {
        alert(item: notice) { notice in
            Alert(title: Text(notice.title), message: Text(notice.message), dismissButton: .default(Text("OK")))
        }
    }
}
