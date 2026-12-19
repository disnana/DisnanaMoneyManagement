const { IOSConfig, withDangerousMod, withXcodeProject } = require('expo/config-plugins');
const fs = require('node:fs/promises');
const path = require('node:path');
const catalog = require('../assets/launcher-icons/catalog.json');

const fixedIds = catalog.map(({ id }) => id).filter((id) => id !== 'classic' && !id.endsWith('_auto'));
const assetName = (id) => 'DMMIcon_' + id;
const buildSetting = 'ASSETCATALOG_COMPILER_ALTERNATE_APPICON_NAMES';

module.exports = function withIosLauncherIcons(config) {
  config = withXcodeProject(config, (result) => {
    const project = result.modResults;
    const target = project.getFirstTarget().firstTarget;
    const list = project.pbxXCConfigurationList()[target.buildConfigurationList];
    const configurations = project.pbxXCBuildConfigurationSection();
    for (const { value } of list.buildConfigurations) {
      const settings = configurations[value].buildSettings;
      const existing = String(settings[buildSetting] || '').replace(/^"|"$/g, '').split(/\s+/).filter(Boolean);
      const names = [...new Set([...existing, ...fixedIds.map(assetName)])];
      settings[buildSetting] = '"' + names.join(' ') + '"';
    }
    return result;
  });

  return withDangerousMod(config, ['ios', async (result) => {
    const { projectRoot } = result.modRequest;
    const catalogPath = path.join(IOSConfig.Paths.getSourceRoot(projectRoot), 'Images.xcassets');
    // Resolve the same image utility Expo's iOS prebuild uses under isolated installs too.
    const expo = require.resolve('expo/package.json', { paths: [projectRoot] });
    const cli = require.resolve('@expo/cli/package.json', { paths: [path.dirname(expo)] });
    const prebuild = require.resolve('@expo/prebuild-config/package.json', { paths: [path.dirname(cli)] });
    const { generateImageAsync } = require(require.resolve('@expo/image-utils', { paths: [path.dirname(prebuild)] }));
    for (const id of fixedIds) {
      const dir = path.join(catalogPath, assetName(id) + '.appiconset');
      const { source } = await generateImageAsync(
        { projectRoot, cacheType: 'dmm-ios-alternate-icons' },
        {
          src: path.resolve(__dirname, '../assets/launcher-icons', id + '.png'),
          width: 1024,
          height: 1024,
          resizeMode: 'cover',
          backgroundColor: id.endsWith('_mint') ? '#ACF1DB' : '#124D55',
          removeTransparency: true,
        }
      );
      await fs.mkdir(dir, { recursive: true });
      await fs.writeFile(path.join(dir, 'icon.png'), source);
      await fs.writeFile(path.join(dir, 'Contents.json'), JSON.stringify({
        images: [{ filename: 'icon.png', idiom: 'universal', platform: 'ios', size: '1024x1024' }],
        info: { author: 'xcode', version: 1 },
      }, null, 2) + '\n');
    }
    return result;
  }]);
};
