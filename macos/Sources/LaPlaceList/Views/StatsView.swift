import Charts
import LaPlaceUI
import SwiftUI

struct StatsView: View {
    @EnvironmentObject var store: AppStore
    @LPAmbient private var ambient

    @State private var stats: StatsOverview?
    @State private var activities: [ActivityItem] = []
    @State private var loading: Bool = false
    @State private var failed: Bool = false

    /// Score per level as computed by the server.
    private let pointsPerLevel = 500

    var body: some View {
        VStack(spacing: 0) {
            LPWorkspaceHeader(
                title: "统计",
                subtitle: stats.map { "等级 \($0.level) · \($0.levelTitle)" } ?? "",
                useLargeTitle: false
            ) {
                LPIconButton(symbol: "arrow.clockwise", help: "刷新数据", action: load)
                    .disabled(loading)
            }

            Group {
                if let s = stats {
                    ScrollView {
                        VStack(alignment: .leading, spacing: LPTheme.Space.l) {
                            metricsRow(s)
                            levelCard(s)
                            trendCard(s)
                            HStack(alignment: .top, spacing: LPTheme.Space.l) {
                                byListCard(s)
                                medalsCard(s)
                            }
                            activityCard
                        }
                        .padding(LPListTheme.pagePadding)
                        .frame(maxWidth: 960, alignment: .leading)
                        .frame(maxWidth: .infinity)
                    }
                    .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .top)
                } else if failed {
                    LPEmptyState(
                        systemImage: "chart.bar",
                        title: "无法加载统计",
                        message: "",
                        actionTitle: "重试",
                        action: load
                    )
                } else {
                    ProgressView()
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
        }
        .lpCanvasBackground()
        .onAppear(perform: load)
    }

    // MARK: - Bento KPI Row

    private func metricsRow(_ s: StatsOverview) -> some View {
        let todoCount = s.todoTasks ?? max(0, s.totalTasks - s.doneTasks)
        let eventCount = s.calendarEvents ?? (store.data?.calendarEvents?.count ?? 0)

        return HStack(spacing: LPTheme.Space.m) {
            LPMetricCard(
                value: "\(s.completionRate)%",
                label: "任务完成率",
                subtitle: "共 \(s.totalTasks) 项任务",
                systemImage: "chart.pie.fill",
                tint: ambient.accent,
                useAccentValue: true
            )

            LPMetricCard(
                value: "\(s.doneTasks)",
                label: "已完成任务",
                systemImage: "checkmark.circle.fill",
                tint: LPTheme.success
            )

            LPMetricCard(
                value: "\(todoCount)",
                label: "待推进任务",
                subtitle: (s.overdueTasks ?? 0) > 0 ? "含 \(s.overdueTasks ?? 0) 项逾期" : nil,
                systemImage: "checklist",
                tint: LPTheme.warning
            )

            LPMetricCard(
                value: "\(eventCount)",
                label: "日历日程",
                systemImage: "calendar",
                tint: LPTheme.info
            )
        }
    }

    // MARK: - Level Progress

    private func levelCard(_ s: StatsOverview) -> some View {
        let remainder = s.achievementScore % pointsPerLevel
        let progress = Double(remainder) / Double(pointsPerLevel)

        return LPSoftCard(padding: LPTheme.Space.l) {
            HStack(spacing: LPTheme.Space.l) {
                LPIconTile("trophy.fill", tint: LPTheme.warning, size: 36, circular: true)

                VStack(alignment: .leading, spacing: LPTheme.Space.s) {
                    HStack {
                        Text("等级 \(s.level) · \(s.levelTitle)")
                            .font(LPTheme.Typography.calloutEmphasis)
                        Spacer()
                        Text("\(s.achievementScore) 分")
                            .font(LPTheme.Typography.numeric(12.5, weight: .semibold))
                            .foregroundStyle(ambient.accent)
                    }

                    LPProgressCapsule(progress: progress, height: 6)
                }
            }
        }
    }

    // MARK: - 7-Day Trend Chart

    private func trendCard(_ s: StatsOverview) -> some View {
        LPSoftCard(padding: LPTheme.Space.l) {
            VStack(alignment: .leading, spacing: LPTheme.Space.m) {
                LPSectionHeader("近 7 天完成趋势", systemImage: "chart.bar.fill")

                Chart(s.dailyTrend) { d in
                    BarMark(
                        x: .value("日期", d.label),
                        y: .value("完成任务", d.completedTasks),
                        width: .ratio(0.46)
                    )
                    .foregroundStyle(
                        ambient.eInk
                            ? AnyShapeStyle(Color.primary)
                            : AnyShapeStyle(ambient.accentGradient)
                    )
                    .cornerRadius(6)
                }
                .chartYAxis {
                    AxisMarks(position: .leading) { _ in
                        AxisGridLine(stroke: StrokeStyle(lineWidth: 0.5))
                            .foregroundStyle(ambient.hairline)
                        AxisValueLabel()
                            .font(LPTheme.Typography.numeric(11, weight: .regular))
                    }
                }
                .chartXAxis {
                    AxisMarks { _ in
                        AxisValueLabel()
                            .font(LPTheme.Typography.caption)
                    }
                }
                .frame(height: 196)
            }
        }
    }

    // MARK: - List Distribution & Medals

    private func byListCard(_ s: StatsOverview) -> some View {
        let items = Array(s.byList.filter { $0.count > 0 }.prefix(8))
        return LPSoftCard(padding: LPTheme.Space.l) {
            VStack(alignment: .leading, spacing: LPTheme.Space.m) {
                LPSectionHeader("清单分布", systemImage: "list.bullet")

                if items.isEmpty {
                    Text("暂无任务数据")
                        .font(LPTheme.Typography.callout)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, minHeight: 132)
                } else {
                    Chart(Array(items.enumerated()), id: \.element.id) { idx, item in
                        let barColor: Color = item.color.trimmingCharacters(in: .whitespaces).isEmpty
                            ? LPTheme.chartPalette[idx % LPTheme.chartPalette.count]
                            : Color(hexString: item.color)
                        BarMark(
                            x: .value("任务数", item.count),
                            y: .value("清单", item.name)
                        )
                        .foregroundStyle(ambient.tint(barColor))
                        .cornerRadius(5)
                        .annotation(position: .trailing, alignment: .leading) {
                            Text("\(item.count)")
                                .font(LPTheme.Typography.numeric(11.5, weight: .medium))
                                .foregroundStyle(.secondary)
                        }
                    }
                    .chartXAxis(.hidden)
                    .chartYAxis {
                        AxisMarks { _ in
                            AxisValueLabel()
                                .font(LPTheme.Typography.caption)
                        }
                    }
                    .frame(height: max(132, CGFloat(items.count) * 30))
                }
            }
        }
        .frame(maxWidth: .infinity)
    }

    private func medalsCard(_ s: StatsOverview) -> some View {
        LPSoftCard(padding: LPTheme.Space.l) {
            VStack(alignment: .leading, spacing: LPTheme.Space.m) {
                LPSectionHeader("成就勋章", systemImage: "rosette") {
                    Text("\(s.medals.filter(\.unlocked).count)/\(s.medals.count)")
                        .font(LPTheme.Typography.numeric(12.5, weight: .semibold))
                        .foregroundStyle(.secondary)
                }

                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: LPTheme.Space.m), count: 3), spacing: LPTheme.Space.l) {
                    ForEach(s.medals) { m in
                        let sym = LPListTheme.isSFSymbolName(m.icon) ? m.icon : Self.medalSymbol(m.id)
                        VStack(spacing: LPTheme.Space.xs + 2) {
                            LPIconTile(
                                sym,
                                tint: m.unlocked ? ambient.accent : .secondary,
                                size: 42,
                                circular: true
                            )
                            .opacity(m.unlocked ? 1 : 0.45)

                            Text(m.name)
                                .font(LPTheme.Typography.caption)
                                .foregroundStyle(m.unlocked ? .primary : .secondary)
                                .lineLimit(1)
                        }
                        .frame(maxWidth: .infinity)
                        .help(m.desc)
                    }
                }
            }
        }
        .frame(maxWidth: .infinity)
    }

    // MARK: - Activity Timeline

    private var activityCard: some View {
        LPSoftCard(padding: LPTheme.Space.l) {
            VStack(alignment: .leading, spacing: LPTheme.Space.m) {
                LPSectionHeader("最近动态", systemImage: "clock.arrow.circlepath")

                if activities.isEmpty {
                    Text("暂无动态")
                        .font(LPTheme.Typography.callout)
                        .foregroundStyle(.secondary)
                        .padding(.vertical, LPTheme.Space.s)
                } else {
                    let items = Array(activities.prefix(12))
                    VStack(spacing: 0) {
                        ForEach(Array(items.enumerated()), id: \.element.id) { idx, act in
                            HStack(spacing: LPTheme.Space.m - 2) {
                                Image(systemName: Self.activitySymbol(act))
                                    .font(.system(size: 13, weight: .medium))
                                    .foregroundStyle(.secondary)
                                    .frame(width: 18)

                                Text(act.summary)
                                    .font(LPTheme.Typography.callout)
                                    .lineLimit(1)

                                Spacer(minLength: LPTheme.Space.s)

                                Text(Self.activityTime(act.created_at))
                                    .font(LPTheme.Typography.numeric(11.5, weight: .regular))
                                    .foregroundStyle(.tertiary)
                            }
                            .padding(.vertical, 7)

                            if idx < items.count - 1 {
                                Rectangle()
                                    .fill(ambient.hairline)
                                    .frame(height: ambient.hairlineWidth)
                                    .padding(.leading, 28)
                            }
                        }
                    }
                }
            }
        }
    }

    // MARK: - Helpers

    static func medalSymbol(_ id: String) -> String {
        switch id {
        case "m1": return "leaf.fill"
        case "m2": return "timer"
        case "m3": return "flame.fill"
        case "m4": return "book.fill"
        case "m5": return "diamond.fill"
        case "m6": return "bolt.fill"
        default:   return "rosette"
        }
    }

    static func activitySymbol(_ act: ActivityItem) -> String {
        switch act.action {
        case "create":            return "plus.circle"
        case "delete":            return "trash"
        case "complete", "done":  return "checkmark.circle"
        default:                  break
        }
        switch act.entity_type {
        case "task":  return "checklist"
        case "list":  return "list.bullet"
        case "habit": return "flame"
        case "focus": return "timer"
        case "note":  return "note.text"
        default:      return "clock"
        }
    }

    static func activityTime(_ iso: String) -> String {
        let day = DateHelper.datePart(iso)
        let time = DateHelper.timePart(iso)
        let friendly = DateHelper.friendlyDay(day)
        if friendly.isEmpty { return time }
        return time.isEmpty ? friendly : "\(friendly) \(time)"
    }

    private func load() {
        guard let api = store.api else { failed = true; return }
        loading = true
        Task {
            defer { loading = false }
            async let s = api.statsOverview()
            async let a = api.activities()
            let result = try? await s
            if let result { stats = result; failed = false } else if stats == nil { failed = true }
            activities = (try? await a) ?? activities
        }
    }
}
