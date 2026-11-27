import Foundation

/// Talks to the website. Settings live in UserDefaults (shared with @AppStorage).
enum SyncAPI {
    static let serverURLKey = "serverURL"
    static let tokenKey = "token"

    static var serverURL: String {
        UserDefaults.standard.string(forKey: serverURLKey) ?? "http://localhost:8120"
    }
    static var token: String {
        UserDefaults.standard.string(forKey: tokenKey) ?? ""
    }

    enum APIError: LocalizedError {
        case badURL, http(Int)
        var errorDescription: String? {
            switch self {
            case .badURL: "The website URL is not valid."
            case .http(401): "Wrong sync token."
            case .http(let code): "Server returned HTTP \(code)."
            }
        }
    }

    private static func request(_ path: String) throws -> URLRequest {
        let base = serverURL.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        guard let url = URL(string: base + path) else { throw APIError.badURL }
        var req = URLRequest(url: url)
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        return req
    }

    private static func check(_ response: URLResponse) throws {
        let code = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else { throw APIError.http(code) }
    }

    static func fetchMessages() async throws -> [SyncMessage] {
        let (data, response) = try await URLSession.shared.data(for: request("/api/messages"))
        try check(response)
        return try JSONDecoder().decode(MessageList.self, from: data).messages
    }

    /// Uploads one message. Used by the Shortcuts action (iOS cannot read the SMS inbox).
    static func upload(address: String, body: String, date: Date = .now) async throws {
        var req = try request("/api/messages")
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        let payload: [String: Any] = [
            "deviceId": "iPhone (Shortcuts)",
            "address": address,
            "body": body,
            "timestamp": Int(date.timeIntervalSince1970 * 1000),
            "type": "inbox",
        ]
        req.httpBody = try JSONSerialization.data(withJSONObject: payload)
        let (_, response) = try await URLSession.shared.data(for: req)
        try check(response)
    }
}
