import ExpoModulesCore
import UIKit

private let iconPrefix = "DMMIcon_"

private func alternateIconNames() -> Set<String> {
  let icons = Bundle.main.object(forInfoDictionaryKey: "CFBundleIcons") as? [String: Any]
  let alternates = icons?["CFBundleAlternateIcons"] as? [String: Any]
  return Set(alternates?.keys.filter { $0.hasPrefix(iconPrefix) } ?? [])
}

private func onMain<T>(_ read: () -> T) -> T {
  if Thread.isMainThread { return read() }
  return DispatchQueue.main.sync(execute: read)
}

public final class LauncherIconsModule: Module {
  public func definition() -> ModuleDefinition {
    Name("LauncherIcons")

    Function("available") { () -> [String] in
      guard onMain({ UIApplication.shared.supportsAlternateIcons }) else { return [] }
      let names = alternateIconNames()
      guard !names.isEmpty else { return [] }
      return ["classic"] + names.sorted().map { String($0.dropFirst(iconPrefix.count)) }
    }

    Function("selected") { () -> String in
      let name = onMain { UIApplication.shared.alternateIconName }
      guard let name, name.hasPrefix(iconPrefix) else { return "classic" }
      return String(name.dropFirst(iconPrefix.count))
    }

    AsyncFunction("select") { (id: String, promise: Promise) in
      let app = UIApplication.shared
      let target = id == "classic" ? nil : iconPrefix + id
      guard app.supportsAlternateIcons else {
        promise.reject("ERR_ICON_UNSUPPORTED", "Alternate app icons are unavailable.")
        return
      }
      if let target, !alternateIconNames().contains(target) {
        promise.reject("ERR_UNKNOWN_ICON", "Unknown launcher icon.")
        return
      }
      guard app.alternateIconName != target else {
        promise.resolve(nil)
        return
      }
      app.setAlternateIconName(target) { error in
        if let error {
          promise.reject("ERR_ICON_CHANGE_FAILED", error.localizedDescription)
        } else {
          promise.resolve(nil)
        }
      }
    }.runOnQueue(.main)
  }
}
