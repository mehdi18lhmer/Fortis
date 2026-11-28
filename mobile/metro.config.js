// Metro configuration — Expo defaults plus one fix for three.js.
// https://docs.expo.dev/guides/customizing-metro
const fs = require("fs");
const path = require("path");
const { getDefaultConfig } = require("expo/metro-config");

const config = getDefaultConfig(__dirname);

// three ≥ 0.18x ships its CommonJS entry ("require" condition) only as a shim that calls Node's
// process.emitWarning(), which React Native doesn't have — loading it crashes with
// "undefined is not a function". Point `three` at its ES-module build instead (three's own advice).
const threeCjs = fs.realpathSync(require.resolve("three"));
const THREE_ESM = path.join(path.dirname(threeCjs), "three.module.js");

const upstream = config.resolver.resolveRequest;
config.resolver.resolveRequest = (context, moduleName, platform) => {
  if (moduleName === "three") return { type: "sourceFile", filePath: THREE_ESM };
  return (upstream ?? context.resolveRequest)(context, moduleName, platform);
};

module.exports = config;
