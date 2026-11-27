import Foundation

/// One message as the website stores it (GET /api/messages).
struct SyncMessage: Codable, Identifiable, Hashable {
    let id: String
    let deviceId: String
    let address: String
    let body: String
    let timestamp: Double // ms since epoch
    let type: String      // "inbox" or "sent"

    var date: Date { Date(timeIntervalSince1970: timestamp / 1000) }
}

struct MessageList: Codable {
    let messages: [SyncMessage]
    let total: Int
}
