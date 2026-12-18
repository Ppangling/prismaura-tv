export type FocusTarget = HTMLElement & { disabled?: boolean };

interface RemoteControls {
  "pick-lyrics": HTMLButtonElement;
  "lyric-source-btn": HTMLButtonElement;
  "backup-file": HTMLInputElement;
  "backup-include-credentials": HTMLInputElement;
  "custom-hue-range": HTMLInputElement;
  "import-input": HTMLInputElement;
  "musicfree-file": HTMLInputElement;
  "party-guest-input": HTMLInputElement;
  "plugin-file": HTMLInputElement;
  "plugin-replacement-all": HTMLInputElement;
  "search-input": HTMLInputElement;
  "sheet-name": HTMLInputElement;
  "sheet-url": HTMLInputElement;
  "backup-export": HTMLButtonElement;
  "backup-import": HTMLButtonElement;
  "cloud-login-nudge-btn": HTMLButtonElement;
  "cloud-refresh": HTMLButtonElement;
  "cloud-settings": HTMLButtonElement;
  "copy-email": HTMLButtonElement;
  "copy-feedback-template": HTMLButtonElement;
  "diag-copy": HTMLButtonElement;
  "diag-download": HTMLButtonElement;
  "diag-export": HTMLButtonElement;
  "fav": HTMLButtonElement;
  "home-shelves": HTMLButtonElement;
  "lyric-fallback-btn": HTMLButtonElement;
  "find-lyrics": HTMLButtonElement;
  "mode": HTMLButtonElement;
  "musicfree-import": HTMLButtonElement;
  "mv": HTMLButtonElement;
  "mv-fill": HTMLButtonElement;
  "mv-loop": HTMLButtonElement;
  "mv-restart": HTMLButtonElement;
  "mv-speed": HTMLButtonElement;
  "nav-player-btn": HTMLButtonElement;
  "next": HTMLButtonElement;
  "next-up-bar": HTMLButtonElement;
  "open-tv-search": HTMLButtonElement;
  "party-guest-pill": HTMLButtonElement;
  "party-guest-save": HTMLButtonElement;
  "pick-sources": HTMLButtonElement;
  "play": HTMLButtonElement;
  "player-btn": HTMLButtonElement;
  "plugin-file-pick": HTMLButtonElement;
  "plugin-replacement-cancel": HTMLButtonElement;
  "plugin-replacement-confirm": HTMLButtonElement;
  "plugin-replacement-new": HTMLButtonElement;
  "prev": HTMLButtonElement;
  "quality": HTMLButtonElement;
  "queue": HTMLButtonElement;
  "radio-sources": HTMLButtonElement;
  "search-more": HTMLButtonElement;
  "search-retry": HTMLButtonElement;
  "sheet-close": HTMLButtonElement;
  "sheet-import-btn": HTMLButtonElement;
  "sheet-import-foot": HTMLParagraphElement;
  "sheet-source-pick": HTMLButtonElement;
  "sources-fold": HTMLButtonElement;
  "sources-manage-bar": HTMLDivElement;
  "sources-subs-btn": HTMLButtonElement;
  "sources-update": HTMLButtonElement;
  "tab-cloud": HTMLButtonElement;
  "tab-settings": HTMLButtonElement;
  "tab-sources": HTMLButtonElement;
  "theme-custom": HTMLButtonElement;
  "plugin-replacement-target": HTMLSelectElement;
  "import-form": HTMLFormElement;
  "party-guest-edit": HTMLFormElement;
  "search-form": HTMLFormElement;
  "sheet-form": HTMLFormElement;
  "file-submit": HTMLButtonElement;
  "cloud-switch": HTMLButtonElement;
  "import-submit": HTMLButtonElement;
  "feedback-mail": HTMLAnchorElement;
}

export function $<K extends keyof RemoteControls>(id: K): RemoteControls[K];
export function $(id: string): HTMLElement;
export function $(id: string): HTMLElement { return document.getElementById(id); }
export var tick = '<svg class="tick" viewBox="0 0 24 24"><path d="M5 13l4 4 10-10"/></svg>';

export function esc(value){ return String(value == null ? "" : value).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&#39;"); }

var toastTimer = 0;
export function toast(text: string){ var t = $("toast"); t.textContent = text; t.classList.add("on"); clearTimeout(toastTimer);
  toastTimer = setTimeout(function(){ t.classList.remove("on"); }, 1800); }
export function chip(group, value){
  var nodes = document.querySelectorAll('[data-group="' + group + '"] button');
  for (var i = 0; i < nodes.length; i++){
    var selected = nodes[i].getAttribute("data-value") === value;
    nodes[i].classList.toggle("on", selected);
    nodes[i].setAttribute("aria-pressed", String(selected));
  }
}

/** Keep the underlying sheet and its focus intact while confirming a removal. */
export function confirmAction(action: string, message: string, proceed: () => void){
  var dialog = $("confirm-action") as HTMLDialogElement;
  if (!dialog.showModal){
    if (window.confirm(message)) proceed();
    return;
  }
  if (dialog.open) return;
  $("confirm-title").textContent = action;
  $("confirm-message").textContent = message;
  $("confirm-accept").textContent = action;
  dialog.returnValue = "";
  dialog.onkeydown = function(event){ event.stopPropagation(); };
  function cancel(){ if (dialog.open) dialog.close("cancel"); }
  window.addEventListener("popstate", cancel);
  dialog.onclose = function(){
    window.removeEventListener("popstate", cancel);
    dialog.onclose = null;
    if (dialog.returnValue === "accept") proceed();
  };
  dialog.showModal();
}
