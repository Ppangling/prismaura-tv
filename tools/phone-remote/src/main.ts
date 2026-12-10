import { bindBackupDiagnosticsEvents } from "./views/backup-diagnostics";
import { bindNavigationEvents } from "./events/navigation";
import { bindCloudEvents } from "./events/cloud";
import { bindSourcesEvents } from "./events/sources";
import { bindControlsEvents } from "./events/controls";
import { bindPreferencesEvents } from "./events/preferences";
import { bindOverlaysEvents } from "./events/overlays";
import { bindImportsEvents } from "./events/imports";
import { bindSnapshotReceiver, poll } from "./api/client";
import { sessionState } from "./store/state";
import { landFromLink, render, showTab, startProgress } from "./views/player";

bindSnapshotReceiver(render);
bindBackupDiagnosticsEvents();
bindNavigationEvents();
bindCloudEvents();
bindSourcesEvents();
bindControlsEvents();
bindPreferencesEvents();
bindOverlaysEvents();
bindImportsEvents();

document.addEventListener("visibilitychange", function(){
  startProgress();
  if (!document.hidden && !sessionState.sessionExpired) poll();
  else { clearTimeout(sessionState.pollTimer); sessionState.pollTimer = 0; }
});
if (landFromLink()) sessionState.booted = true;
else showTab("play");
poll();
