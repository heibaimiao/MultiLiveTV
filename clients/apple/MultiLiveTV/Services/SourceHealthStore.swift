import Foundation

struct SourceRuntimeStatus: Hashable {
    var healthy: Bool
    var lastSuccess: Date?
    var lastFailure: Date?
    var errorCount: Int
    var cooldownUntil: Date?

    static let initial = SourceRuntimeStatus(
        healthy: true,
        lastSuccess: nil,
        lastFailure: nil,
        errorCount: 0,
        cooldownUntil: nil
    )
}

/// Process-local health for collectable sources. Never mutates `Source.enabled`.
/// Unhealthy sources skip fan-out for `cooldownInterval`, then one probe is allowed;
/// success restores, another failure restarts the cooldown.
final class SourceHealthStore: @unchecked Sendable {
    static let shared = SourceHealthStore()
    static let failureThreshold = 5
    /// Applied to play ranking when unhealthy (negative).
    static let unhealthyPenalty = 200
    /// After this window an unhealthy source is probed again.
    static let cooldownInterval: TimeInterval = 60 * 60
    static let probePenalty = 20

    private let lock = NSLock()
    private var statusByNumericId: [Int: SourceRuntimeStatus] = [:]

    init() {}

    func status(for numericId: Int) -> SourceRuntimeStatus {
        lock.lock()
        defer { lock.unlock() }
        return statusByNumericId[numericId] ?? .initial
    }

    func recordSuccess(numericId: Int, at date: Date = Date()) {
        lock.lock()
        defer { lock.unlock() }
        statusByNumericId[numericId] = SourceRuntimeStatus(
            healthy: true,
            lastSuccess: date,
            lastFailure: nil,
            errorCount: 0,
            cooldownUntil: nil
        )
    }

    func recordFailure(numericId: Int, at date: Date = Date()) {
        lock.lock()
        defer { lock.unlock() }
        var current = statusByNumericId[numericId] ?? .initial
        current.errorCount += 1
        current.lastFailure = date
        if current.errorCount >= Self.failureThreshold {
            current.healthy = false
            current.cooldownUntil = date.addingTimeInterval(Self.cooldownInterval)
        }
        statusByNumericId[numericId] = current
    }

    func shouldCollect(numericId: Int, at date: Date = Date()) -> Bool {
        let s = status(for: numericId)
        if s.healthy { return true }
        guard let until = s.cooldownUntil else { return true }
        return date >= until
    }

    /// Drop sources still in cooldown. If every source is cooling, keep the original list
    /// so the home/search UI is never empty.
    func filterCollectable<S: Sequence>(_ sources: S, at date: Date = Date()) -> [S.Element]
        where S.Element: Identifiable, S.Element.ID == Int {
        // Sources use numeric `id`; Apple Source.id == numericId.
        let all = Array(sources)
        let open = all.filter { shouldCollect(numericId: $0.id, at: date) }
        return open.isEmpty ? all : open
    }

    func healthScore(for numericId: Int, at date: Date = Date()) -> Int {
        let s = status(for: numericId)
        if s.healthy {
            if s.errorCount == 0 { return 0 }
            return -min(s.errorCount * 20, Self.unhealthyPenalty - 20)
        }
        if let until = s.cooldownUntil, date >= until {
            return -Self.probePenalty
        }
        return -Self.unhealthyPenalty
    }

    func reset() {
        lock.lock()
        defer { lock.unlock() }
        statusByNumericId.removeAll()
    }
}

struct VodPlayRuntimeStatus: Hashable {
    var healthy: Bool
    var failCount: Int
    var cooldownUntil: Date?

    static let initial = VodPlayRuntimeStatus(healthy: true, failCount: 0, cooldownUntil: nil)
}

/// Process-local play-fail ranking for VOD sources. Separate from catalog `SourceHealthStore`.
/// Three direct-URL failures demote the source for an hour; success or expiry restores ranking.
final class VodPlayHealthStore: @unchecked Sendable {
    static let shared = VodPlayHealthStore()
    static let failureThreshold = 3
    static let unhealthyPenalty = 200
    static let cooldownInterval: TimeInterval = 60 * 60
    static let probePenalty = 20

    private let lock = NSLock()
    private var statusBySourceId: [Int: VodPlayRuntimeStatus] = [:]

    init() {}

    func status(for sourceId: Int) -> VodPlayRuntimeStatus {
        lock.lock()
        defer { lock.unlock() }
        return statusBySourceId[sourceId] ?? .initial
    }

    func recordSuccess(sourceId: Int, at date: Date = Date()) {
        guard sourceId != 0 else { return }
        lock.lock()
        defer { lock.unlock() }
        statusBySourceId[sourceId] = VodPlayRuntimeStatus(
            healthy: true,
            failCount: 0,
            cooldownUntil: nil
        )
    }

    func recordFailure(sourceId: Int, at date: Date = Date()) {
        guard sourceId != 0 else { return }
        lock.lock()
        defer { lock.unlock() }
        var current = statusBySourceId[sourceId] ?? .initial
        current.failCount += 1
        if current.failCount >= Self.failureThreshold {
            current.healthy = false
            current.cooldownUntil = date.addingTimeInterval(Self.cooldownInterval)
        }
        statusBySourceId[sourceId] = current
    }

    func playScore(for sourceId: Int, at date: Date = Date()) -> Int {
        let s = status(for: sourceId)
        if s.healthy { return 0 }
        if let until = s.cooldownUntil, date >= until {
            return -Self.probePenalty
        }
        return -Self.unhealthyPenalty
    }

    func reset() {
        lock.lock()
        defer { lock.unlock() }
        statusBySourceId.removeAll()
    }
}
