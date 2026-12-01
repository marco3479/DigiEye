import { ExpoConfig, ConfigContext } from "expo/config";

export default ({ config }: ConfigContext): ExpoConfig => ({
  ...config,
  name: "DigiEye",
  slug: "digieye",
  extra: {
    aiProvider: process.env.AI_PROVIDER ?? "claude",
  },
});
