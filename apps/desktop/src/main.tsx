import { createRoot } from "react-dom/client";
import { App } from "./App";
import { HandOverlay } from "./components/hand";
import "./index.css";
import { isHandWindow } from "./lib/bridge";
import { useTheme } from "./screens/Settings";
import { start } from "./store";

function HandWindow() {
  useTheme();
  return <HandOverlay />;
}

if (isHandWindow) document.documentElement.dataset.window = "hand";
else void start();
createRoot(document.getElementById("root")!).render(isHandWindow ? <HandWindow /> : <App />);
