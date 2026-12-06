import LaPlaceUI
import SwiftUI

/// First-run / disconnected server connection screen styled with LDS 3.0 tokens and `LaPlaceEmblemView`.
struct ConnectView: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient

    @State private var label = ""
    @State private var serverUrl = "http://127.0.0.1:3721"
    @State private var apiKey = ""
    @State private var busy = false
    @State private var resultState: LPSettingsResultState?

    private var canSubmit: Bool {
        !serverUrl.trimmingCharacters(in: .whitespaces).isEmpty
            && !apiKey.trimmingCharacters(in: .whitespaces).isEmpty
            && !busy
    }

    var body: some View {
        ScrollView {
            VStack(spacing: LPTheme.Space.xl) {
                VStack(spacing: LPTheme.Space.m) {
                    ZStack {
                        if !ambient.eInk {
                            Circle()
                                .fill(ambient.accentWash)
                                .frame(width: 112, height: 112)
                                .blur(radius: 18)
                        }
                        LaPlaceEmblemView(size: 64, tint: ambient.accent)
                            .lpShadow(LPTheme.Shadow.raised)
                    }

                    Text("LaPlace List")
                        .lpLargeTitle()
                }
                .padding(.top, LPTheme.Space.xxl)

                LPSoftCard(padding: LPTheme.Space.xl) {
                    VStack(alignment: .leading, spacing: LPTheme.Space.l) {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("服务器地址")
                                .font(LPTheme.Typography.captionEmphasis)
                                .foregroundStyle(.secondary)
                            LPTextField(placeholder: "http://127.0.0.1:3721", text: $serverUrl, symbol: "server.rack")
                        }

                        VStack(alignment: .leading, spacing: 6) {
                            Text("账户密钥")
                                .font(LPTheme.Typography.captionEmphasis)
                                .foregroundStyle(.secondary)
                            LPTextField(placeholder: "lp_live_…", text: $apiKey, symbol: "key", isSecure: true, onSubmit: runConnect)
                        }

                        VStack(alignment: .leading, spacing: 6) {
                            Text("备注名称（可选）")
                                .font(LPTheme.Typography.captionEmphasis)
                                .foregroundStyle(.secondary)
                            LPTextField(placeholder: "备注名称", text: $label, symbol: "tag", onSubmit: runConnect)
                        }

                        if let resultState {
                            LPSettingsResultCard(state: resultState)
                        }

                        HStack(spacing: LPTheme.Space.m) {
                            LPActionButton(title: "测试连接", kind: .secondary, size: .regular, action: runTest)
                                .disabled(!canSubmit)

                            Spacer()

                            LPActionButton(
                                title: busy ? "连接中…" : "连接服务器",
                                symbol: "arrow.right",
                                kind: .primary,
                                size: .regular,
                                minWidth: 132,
                                action: runConnect
                            )
                            .keyboardShortcut(.defaultAction)
                            .disabled(!canSubmit)
                        }
                        .padding(.top, LPTheme.Space.xs)
                    }
                }
                .frame(width: 440)

                if !store.profiles.isEmpty {
                    LPSettingsCard("已保存节点") {
                        ForEach(store.profiles) { p in
                            Button {
                                serverUrl = p.serverUrl
                                apiKey = p.apiKey
                                label = p.label
                                Task { await store.autoConnect(profile: p) }
                            } label: {
                                LPSettingsRow(p.label, subtitle: p.serverUrl, systemImage: "server.rack", tint: ambient.accent) {
                                    Image(systemName: "chevron.right")
                                        .font(.system(size: 11, weight: .semibold))
                                        .foregroundStyle(.tertiary)
                                }
                            }
                            .buttonStyle(.plain)
                            .contextMenu {
                                Button("移除", role: .destructive) { store.deleteProfile(p.id) }
                            }
                        }
                    }
                    .frame(width: 440)
                }

                Spacer(minLength: LPTheme.Space.xl)
            }
            .frame(maxWidth: .infinity)
        }
        .lpCanvasBackground()
        .onAppear {
            if let first = store.profiles.first {
                label = first.label
                serverUrl = first.serverUrl
                apiKey = first.apiKey
            }
        }
    }

    private func runTest() {
        resultState = .running("正在测试连接…")
        busy = true
        Task {
            defer { busy = false }
            do {
                let res = try await LaPlaceAPIClient.testConnection(serverUrl: serverUrl, apiKey: apiKey)
                resultState = .success("连接正常，延迟 \(res.latencyMs) ms")
            } catch {
                resultState = .failure(error.localizedDescription)
            }
        }
    }

    private func runConnect() {
        resultState = .running("正在连接服务器…")
        busy = true
        let cleanUrl = serverUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        let id = "srv_" + String(cleanUrl.utf8.reduce(5381) { (($0 << 5) &+ $0) &+ UInt64($1) }, radix: 16)
        let name = label.trimmingCharacters(in: .whitespaces)
        let fallback = URL(string: cleanUrl)?.host ?? cleanUrl
        let profile = ServerProfile(
            id: id,
            label: name.isEmpty ? fallback : name,
            serverUrl: cleanUrl,
            apiKey: apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        )
        Task {
            defer { busy = false }
            do {
                try await store.connect(profile: profile, testFirst: true)
            } catch {
                resultState = .failure(error.localizedDescription)
            }
        }
    }
}
