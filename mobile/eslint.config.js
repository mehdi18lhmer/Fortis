// https://docs.expo.dev/guides/using-eslint/
const { defineConfig } = require("eslint/config");
const expoConfig = require("eslint-config-expo/flat");

module.exports = defineConfig([
  expoConfig,
  {
    ignores: ["dist/*", ".expo/*"],
  },
  {
    // react-three-fiber JSX uses three.js props (position, geometry, intensity…) unknown to React DOM.
    files: ["src/components/fori/Fori3D.tsx"],
    rules: { "react/no-unknown-property": "off" },
  },
]);
