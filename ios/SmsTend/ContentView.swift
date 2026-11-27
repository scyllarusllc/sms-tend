import SwiftUI

struct ContentView: View {
    @State private var messages: [SyncMessage] = []
    @State private var error: String?
    @State private var search = ""
    @State private var showSettings = false

    private var filtered: [SyncMessage] {
        guard !search.isEmpty else { return messages }
        return messages.filter {
            $0.address.localizedCaseInsensitiveContains(search) ||
            $0.body.localizedCaseInsensitiveContains(search)
        }
    }

    var body: some View {
        NavigationStack {
            List(filtered) { m in
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text(m.type == "sent" ? "→ \(m.address)" : m.address).font(.headline)
                        Spacer()
                        Text(m.date, style: .date).font(.caption).foregroundStyle(.secondary)
                    }
                    Text(m.body).font(.body)
                    Text(m.deviceId).font(.caption2).foregroundStyle(.secondary)
                }
                .padding(.vertical, 2)
            }
            .overlay {
                if let error {
                    ContentUnavailableView("Cannot load messages", systemImage: "exclamationmark.triangle", description: Text(error))
                } else if messages.isEmpty {
                    ContentUnavailableView("No messages yet", systemImage: "message", description: Text("Messages synced from your phone appear here."))
                }
            }
            .searchable(text: $search)
            .refreshable { await load() }
            .navigationTitle("SMS Tend")
            .toolbar {
                Button("Settings", systemImage: "gear") { showSettings = true }
            }
            .sheet(isPresented: $showSettings, onDismiss: { Task { await load() } }) {
                SettingsView()
            }
            .task { await load() }
        }
    }

    private func load() async {
        do {
            messages = try await SyncAPI.fetchMessages()
            error = nil
        } catch {
            self.error = error.localizedDescription
        }
    }
}

#Preview {
    ContentView()
}
