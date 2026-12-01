import { AppRegistry } from "react-native";
import Phone from "./modules/accessibility-capture";
import { registerRootComponent } from 'expo';

import {errorDetails} from "./server/error-details.cjs";
import App from './App';

// Keep React Native's crash handling. Persist the diagnostic synchronously because
// the process may terminate as soon as the original handler runs.
type RuntimeHandler = (error: Error, fatal?: boolean) => void;
const runtime = globalThis as typeof globalThis & {ErrorUtils?: {
  getGlobalHandler():RuntimeHandler; setGlobalHandler(handler:RuntimeHandler):void
}, digiEyeErrorHandler?:RuntimeHandler};
const original = runtime.ErrorUtils?.getGlobalHandler();
if (original && original !== runtime.digiEyeErrorHandler) {
  const handler:RuntimeHandler = (error,fatal) => {
    try { Phone.saveRuntimeError(JSON.stringify({stage:"javascript.uncaught",fatal:!!fatal,error:errorDetails(error)})); }
    catch { /* The runtime may already have torn down the native bridge. */ }
    original(error,fatal);
  };
  runtime.ErrorUtils?.setGlobalHandler(handler);
  runtime.digiEyeErrorHandler = handler;
}

// registerRootComponent calls AppRegistry.registerComponent('main', () => App);
// It also ensures that whether you load the app in Expo Go or in a native build,
// the environment is set up appropriately
registerRootComponent(App);

AppRegistry.registerHeadlessTask("DigiEyeHandsFree", () => async ({ generation }) => {
  await Phone.waitForHandsFreeEnd(generation);
});
