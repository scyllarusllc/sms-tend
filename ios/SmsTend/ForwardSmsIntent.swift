import AppIntents
import Foundation

/// A Shortcuts action. Use it in a personal automation ("When I get a message")
/// to forward each incoming SMS to the website, since iOS gives apps no SMS access.
struct ForwardSmsIntent: AppIntent {
    static let title: LocalizedStringResource = "Forward SMS to SMS Tend"
    static let description = IntentDescription("Sends one message to your SMS Tend website.")

    @Parameter(title: "Sender")
    var sender: String

    @Parameter(title: "Message")
    var message: String

    func perform() async throws -> some IntentResult {
        try await SyncAPI.upload(address: sender, body: message)
        return .result()
    }
}

struct SmsTendShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: ForwardSmsIntent(),
            phrases: ["Forward SMS with \(.applicationName)"],
            shortTitle: "Forward SMS",
            systemImageName: "paperplane"
        )
    }
}
