import Foundation

enum APIError: LocalizedError {
    case invalidUrl
    case unauthorized
    case serverError(String)

    var errorDescription: String? {
        switch self {
        case .invalidUrl: return "服务端 URL 格式无效"
        case .unauthorized: return "API Key 鉴权失败，请检查密钥是否正确"
        case .serverError(let msg): return msg
        }
    }
}

struct MCPToolSpec: Identifiable, Sendable {
    var id: String { name }
    let name: String
    let description: String
    let inputSchemaData: Data
}

final class LaPlaceAPIClient: Sendable {
    let serverUrl: String
    let apiKey: String
    private let session: URLSession

    init(serverUrl: String, apiKey: String) {
        self.serverUrl = serverUrl.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: "/+$", with: "", options: .regularExpression)
        self.apiKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 15
        cfg.waitsForConnectivity = false
        self.session = URLSession(configuration: cfg)
    }

    private func makeRequest(path: String, method: String = "GET", bodyData: Data? = nil, includeAuth: Bool = true) throws -> URLRequest {
        guard let url = URL(string: "\(serverUrl)\(path)") else { throw APIError.invalidUrl }
        var req = URLRequest(url: url)
        req.httpMethod = method
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("gzip", forHTTPHeaderField: "Accept-Encoding")
        if includeAuth {
            req.setValue(apiKey, forHTTPHeaderField: "X-API-Key")
            req.setValue("Bearer \(apiKey)", forHTTPHeaderField: "Authorization")
        }
        if let bodyData {
            req.httpBody = bodyData
        }
        return req
    }

    func send<T: Decodable & Sendable>(_ path: String, method: String = "GET", bodyData: Data? = nil, includeAuth: Bool = true) async throws -> T {
        let req = try makeRequest(path: path, method: method, bodyData: bodyData, includeAuth: includeAuth)
        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else { throw APIError.serverError("网络响应异常") }
        if http.statusCode == 401 { throw APIError.unauthorized }
        if http.statusCode >= 400 {
            if let errObj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               let msg = (errObj["message"] as? String) ?? (errObj["error"] as? String) {
                throw APIError.serverError(msg)
            }
            throw APIError.serverError("HTTP \(http.statusCode)")
        }
        return try JSONDecoder().decode(T.self, from: data)
    }

    func sendDataAck(_ path: String, method: String = "POST", bodyData: Data? = nil) async throws -> MutationAckResponse {
        let req = try makeRequest(path: path, method: method, bodyData: bodyData, includeAuth: true)
        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else { throw APIError.serverError("网络响应异常") }
        if http.statusCode == 401 { throw APIError.unauthorized }
        if http.statusCode >= 400 {
            if let errObj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               let msg = (errObj["message"] as? String) ?? (errObj["error"] as? String) {
                throw APIError.serverError(msg)
            }
            let msg = String(data: data, encoding: .utf8) ?? "HTTP \(http.statusCode)"
            throw APIError.serverError(msg)
        }
        if let ack = try? JSONDecoder().decode(MutationAckResponse.self, from: data) {
            return ack
        }
        return MutationAckResponse(id: nil, syncSeq: nil)
    }

    func sendDataVoid(_ path: String, method: String = "POST", bodyData: Data? = nil) async throws {
        _ = try await sendDataAck(path, method: method, bodyData: bodyData)
    }

    @MainActor
    func sendAck(_ path: String, method: String = "POST", body: [String: Any]? = nil) async throws -> MutationAckResponse {
        let data = try body.map { try JSONSerialization.data(withJSONObject: $0) }
        return try await sendDataAck(path, method: method, bodyData: data)
    }

    @MainActor
    func sendVoid(_ path: String, method: String = "POST", body: [String: Any]? = nil) async throws {
        _ = try await sendAck(path, method: method, body: body)
    }

    func sendJson<T: Decodable & Sendable>(_ path: String, method: String = "POST", payload: [String: String]) async throws -> T {
        let data = try JSONEncoder().encode(payload)
        return try await send(path, method: method, bodyData: data)
    }

    static func testConnection(serverUrl: String, apiKey: String) async throws -> (latencyMs: Int, verify: VerifyResponse) {
        let client = LaPlaceAPIClient(serverUrl: serverUrl, apiKey: apiKey)
        let t0 = Date()
        let _: HealthResponse = try await client.send("/api/v1/health", includeAuth: false)
        let verify: VerifyResponse = try await client.send("/api/v1/auth/verify")
        let ms = max(1, Int(Date().timeIntervalSince(t0) * 1000))
        return (ms, verify)
    }

    func bootstrap() async throws -> BootstrapResponse {
        try await send("/api/v1/bootstrap")
    }

    func statsOverview() async throws -> StatsOverview {
        try await send("/api/v1/stats/overview")
    }

    func activities() async throws -> [ActivityItem] {
        let res: ActivitiesResponse = try await send("/api/v1/activities")
        return res.activities
    }

    func generateSummary(rangeDays: Int) async throws -> String {
        struct Req: Encodable { let rangeDays: Int }
        struct Res: Codable, Sendable { let markdown: String }
        let res: Res = try await send("/api/v1/summary/generate", method: "POST", bodyData: try JSONEncoder().encode(Req(rangeDays: rangeDays)))
        return res.markdown
    }

    // MARK: - Native MCP JSON-RPC 2.0 Client (Auto-mounted from <serverUrl>/mcp)

    @MainActor
    private func sendMcpRpc(method: String, params: [String: Any]? = nil, id: Int? = 1) async throws -> [String: Any] {
        var rpc: [String: Any] = [
            "jsonrpc": "2.0",
            "method": method,
        ]
        if let id { rpc["id"] = id }
        if let params { rpc["params"] = params }

        let reqData = try JSONSerialization.data(withJSONObject: rpc)
        let req = try makeRequest(path: "/mcp", method: "POST", bodyData: reqData, includeAuth: true)
        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else {
            throw APIError.serverError("MCP 网络响应异常")
        }
        if http.statusCode == 401 { throw APIError.unauthorized }
        if http.statusCode >= 400 {
            throw APIError.serverError("MCP HTTP \(http.statusCode)")
        }
        guard let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw APIError.serverError("MCP JSON-RPC 响应格式无效")
        }
        if let err = obj["error"] as? [String: Any], let msg = err["message"] as? String {
            throw APIError.serverError("MCP 错误：\(msg)")
        }
        return (obj["result"] as? [String: Any]) ?? [:]
    }

    @MainActor
    func mcpHandshakeAndListTools() async throws -> (serverName: String, tools: [MCPToolSpec]) {
        let initRes = try await sendMcpRpc(
            method: "initialize",
            params: [
                "protocolVersion": "2024-11-05",
                "capabilities": [:] as [String: Any],
                "clientInfo": ["name": "LaPlaceList-macOS", "version": "2.0.0"],
            ],
            id: 1
        )
        let serverInfo = initRes["serverInfo"] as? [String: Any]
        let srvName = (serverInfo?["name"] as? String) ?? "laplace-list-mcp"

        _ = try? await sendMcpRpc(method: "notifications/initialized", params: nil, id: nil)

        let listRes = try await sendMcpRpc(method: "tools/list", params: [:], id: 2)
        let rawTools = (listRes["tools"] as? [[String: Any]]) ?? []
        var specs: [MCPToolSpec] = []
        for item in rawTools {
            guard let name = item["name"] as? String, !name.isEmpty else { continue }
            let desc = (item["description"] as? String) ?? ""
            let schemaObj = (item["inputSchema"] as? [String: Any]) ?? ["type": "object", "properties": [:] as [String: Any]]
            let schemaData = (try? JSONSerialization.data(withJSONObject: schemaObj)) ?? Data("{\"type\":\"object\"}".utf8)
            specs.append(MCPToolSpec(name: name, description: desc, inputSchemaData: schemaData))
        }
        return (srvName, specs)
    }

    @MainActor
    func mcpCallTool(name: String, arguments: [String: Any]) async throws -> (rawText: String, summary: String?, syncSeq: UInt64?, isError: Bool) {
        let res = try await sendMcpRpc(
            method: "tools/call",
            params: [
                "name": name,
                "arguments": arguments,
            ],
            id: Int.random(in: 10...999_999)
        )
        let isError = (res["isError"] as? Bool) ?? false
        let contents = (res["content"] as? [[String: Any]]) ?? []
        let text = contents.compactMap { $0["text"] as? String }.joined(separator: "\n")

        var summary: String? = nil
        var syncSeq: UInt64? = nil
        if let jsonData = text.data(using: .utf8),
           let parsed = try? JSONSerialization.jsonObject(with: jsonData) as? [String: Any] {
            summary = parsed["summary"] as? String
            if let num = parsed["syncSeq"] as? NSNumber {
                syncSeq = num.uint64Value
            }
        }
        return (text.isEmpty ? "{}" : text, summary, syncSeq, isError)
    }

    func caldavUrl() -> String {
        "\(serverUrl)/caldav/"
    }

    func icsFeedUrl() -> String {
        let q = apiKey.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? apiKey
        return "\(serverUrl)/api/v1/calendar/feed.ics?api_key=\(q)"
    }

    func backupExportUrl() -> String {
        let q = apiKey.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? apiKey
        return "\(serverUrl)/api/v1/backup/export?api_key=\(q)"
    }

    func exportBackupData() async throws -> Data {
        var req = try makeRequest(path: "/api/v1/backup/export", method: "GET", bodyData: nil, includeAuth: true)
        req.timeoutInterval = 60
        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else { throw APIError.serverError("网络响应异常") }
        if http.statusCode == 401 { throw APIError.unauthorized }
        if http.statusCode >= 400 {
            throw APIError.serverError("导出失败 HTTP \(http.statusCode)")
        }
        return data
    }

    func importBackupData(_ rawData: Data, mode: String) async throws -> BackupImportResponse {
        let encodedMode = mode.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? "merge"
        var req = try makeRequest(path: "/api/v1/backup/import?mode=\(encodedMode)", method: "POST", bodyData: rawData, includeAuth: true)
        req.timeoutInterval = 90
        let (data, resp) = try await session.data(for: req)
        guard let http = resp as? HTTPURLResponse else { throw APIError.serverError("网络响应异常") }
        if http.statusCode == 401 { throw APIError.unauthorized }
        if http.statusCode >= 400 {
            if let errObj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               let msg = (errObj["message"] as? String) ?? (errObj["error"] as? String) {
                throw APIError.serverError(msg)
            }
            throw APIError.serverError("导入失败 HTTP \(http.statusCode)")
        }
        return try JSONDecoder().decode(BackupImportResponse.self, from: data)
    }

    func makeWebSocketTask() -> URLSessionWebSocketTask? {
        let wsBase = serverUrl
            .replacingOccurrences(of: "^https://", with: "wss://", options: .regularExpression)
            .replacingOccurrences(of: "^http://", with: "ws://", options: .regularExpression)
        let q = apiKey.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? apiKey
        guard let url = URL(string: "\(wsBase)/ws?api_key=\(q)") else { return nil }
        return session.webSocketTask(with: url)
    }
}
