export type FocusTarget = HTMLElement & { disabled?: boolean };

interface RemoteControls {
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
  "import-fold": HTMLDetailsElement;
  "settings-data-fold": HTMLDetailsElement;
  "sheet-import-fold": HTMLDetailsElement;
  "feedback-mail": HTMLAnchorElement;
}

export function $<K extends keyof RemoteControls>(id: K): RemoteControls[K];
export function $(id: string): HTMLElement;
export function $(id: string): HTMLElement { return document.getElementById(id); }
export var tick = '<svg class="tick" viewBox="0 0 24 24"><path d="M5 13l4 4 10-10"/></svg>';

// Use the browser's parsed host as a final check before assigning an image URL.
export function artworkUrl(raw?: string): string {
  if (!raw || !/^https?:\/\//i.test(raw) || /[\s"'<>\\]/.test(raw)) return "";
  try {
    var url = new URL(raw);
    var host = url.hostname.replace(/\.+$/, "");
    if (url.username || url.password || host.indexOf(".") < 0 ||
        /(?:^|\.)(?:local|lan|localhost)$/.test(host) || /^[\d.]+$/.test(host) || host.indexOf(":") >= 0) return "";
    return url.href;
  } catch (e) { return ""; }
}

export function thumbnailImage(url: string){
  return url ? '<img alt="" loading="lazy" decoding="async" referrerpolicy="no-referrer" src="' + esc(url) + '">' : "";
}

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
