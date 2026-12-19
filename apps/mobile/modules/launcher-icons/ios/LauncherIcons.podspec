Pod::Spec.new do |s|
  s.name           = 'LauncherIcons'
  s.version        = '1.0.0'
  s.summary        = 'Home screen icon selection for DMM'
  s.description    = 'Exposes UIKit alternate app icons to Expo.'
  s.license        = { :type => 'MIT' }
  s.author         = 'Disnana'
  s.homepage       = 'https://github.com/disnana/DisnanaMoneyManagement'
  s.platforms      = { :ios => '15.1' }
  s.swift_version  = '5.9'
  s.source         = { :git => 'https://github.com/disnana/DisnanaMoneyManagement.git' }
  s.static_framework = true
  s.dependency 'ExpoModulesCore'
  s.source_files   = '**/*.swift'
end
