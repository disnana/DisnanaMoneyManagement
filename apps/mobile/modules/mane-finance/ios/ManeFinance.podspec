Pod::Spec.new do |s|
  s.name = 'ManeFinance'
  s.version = '0.1.0'
  s.summary = 'Development-only adapter for the Mane Rust finance index'
  s.homepage = 'https://github.com/disnana/DisnanaMoneyManagement'
  s.author = 'Disnana'
  s.source = { :git => s.homepage + '.git' }
  s.platforms = { :ios => '16.4' }
  s.swift_version = '5.9'
  s.static_framework = true
  s.dependency 'ExpoModulesCore'
  s.source_files = '*.swift'
  s.vendored_frameworks = 'ManeFinanceCore.xcframework'
  s.pod_target_xcconfig = {
    'DEFINES_MODULE' => 'YES',
    'SWIFT_INCLUDE_PATHS' => '$(inherited) "$(PODS_TARGET_SRCROOT)/include"'
  }
end
