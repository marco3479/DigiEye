import { requireNativeModule } from "expo-modules-core";

interface ScreenCaptureModuleType {
  requestPermission(): Promise<boolean>;
  captureScreen(): Promise<string>;
  isCapturing(): Promise<boolean>;
}

const ScreenCapture =
  requireNativeModule<ScreenCaptureModuleType>("ScreenCapture");

export default ScreenCapture;
