import ExpoModulesCore
import Foundation
import ManeFinanceCore

private struct FinanceOperationError: Error {}

public final class ManeFinanceModule: Module {
  private let worker = DispatchQueue(label: "com.disnana.mane.finance", qos: .userInitiated)
  private let lock = NSLock()
  private var handles = Set<Int64>()
  private var alive = true

  public func definition() -> ModuleDefinition {
    Name("ManeFinance")

    AsyncFunction("open") { (packet: Data) throws -> String in
      let handle = packet.withUnsafeBytes { bytes in
        mane_finance_open(bytes.bindMemory(to: UInt8.self).baseAddress, bytes.count)
      }
      guard handle != 0 else { throw FinanceOperationError() }
      self.lock.lock()
      defer { self.lock.unlock() }
      guard self.alive else {
        mane_finance_close(handle)
        throw FinanceOperationError()
      }
      self.handles.insert(handle)
      return String(handle)
    }.runOnQueue(worker)

    AsyncFunction("search") { (handle: String, query: String, kind: UInt8, from: String, through: String,
                                offset: UInt32, limit: UInt32) throws -> [UInt32] in
      let id = try self.owned(handle)
      let queryBytes = Array(query.utf8)
      let fromBytes = Array(from.utf8)
      let throughBytes = Array(through.utf8)
      var count = 0
      guard let rows = mane_finance_search(id, queryBytes, queryBytes.count, kind, fromBytes, fromBytes.count,
                                           throughBytes, throughBytes.count, offset, limit, &count) else {
        throw FinanceOperationError()
      }
      defer { mane_finance_search_free(rows, count) }
      return Array(UnsafeBufferPointer(start: rows, count: count))
    }.runOnQueue(worker)

    AsyncFunction("cashFlow") { (handle: String, from: String, through: String) throws -> [String] in
      let id = try self.owned(handle)
      let fromBytes = Array(from.utf8)
      let throughBytes = Array(through.utf8)
      var totals = [Int64](repeating: 0, count: 3)
      guard mane_finance_cash_flow(id, fromBytes, fromBytes.count, throughBytes, throughBytes.count, &totals) else {
        throw FinanceOperationError()
      }
      return totals.map { String($0) }
    }.runOnQueue(worker)

    AsyncFunction("close") { (handle: String) in
      guard let id = Int64(handle) else { return }
      self.lock.lock()
      let removed = self.handles.remove(id) != nil
      self.lock.unlock()
      if removed { mane_finance_close(id) }
    }.runOnQueue(worker)

    OnDestroy {
      self.lock.lock()
      self.alive = false
      let pending = self.handles
      self.handles.removeAll()
      self.lock.unlock()
      pending.forEach(mane_finance_close)
    }
  }

  private func owned(_ handle: String) throws -> Int64 {
    lock.lock()
    defer { lock.unlock() }
    guard let id = Int64(handle), handles.contains(id) else { throw FinanceOperationError() }
    return id
  }
}
