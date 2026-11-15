import type { NextConfig } from "next";

const config: NextConfig = {
  transpilePackages: ["@fortis/contracts", "@fortis/i18n"],
};

export default config;
