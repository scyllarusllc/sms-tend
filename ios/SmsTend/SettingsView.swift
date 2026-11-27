import SwiftUI

struct SettingsView: View {
    @AppStorage(SyncAPI.serverURLKey) private var serverURL = "http://localhost:8120"
    @AppStorage(SyncAPI.tokenKey) private var token = ""
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                Section("Website") {
                    TextField("URL", text: $serverURL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                    SecureField("Sync token", text: $token)
                }
                Section("Forward SMS from this iPhone") {
                    Text("iOS does not let apps read SMS. To forward incoming messages, create a personal automation in the Shortcuts app: When I get a message → run the “Forward SMS to SMS Tend” action with the sender and message content.")
                        .font(.footnote)
                }
            }
            .navigationTitle("Settings")
            .toolbar {
                Button("Done") { dismiss() }
            }
        }
    }
}
