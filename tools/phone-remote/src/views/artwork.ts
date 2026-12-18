import type { RemoteSnapshot } from "../api/snapshot";
import { $, esc } from "./dom";

// Use the browser's parsed host as a final check before assigning an image URL.
function artworkUrl(raw?: string): string {
  if (!raw || !/^https?:\/\//i.test(raw) || /[\s"'<>\\]/.test(raw)) return "";
  try {
    var url = new URL(raw);
    var host = url.hostname.replace(/\.+$/, "");
    if (url.username || url.password || host.indexOf(".") < 0 ||
        /(?:^|\.)(?:local|lan|localhost)$/.test(host) || /^[\d.]+$/.test(host) || host.indexOf(":") >= 0) return "";
    return url.href;
  } catch (e) { return ""; }
}

export function thumbnailImage(raw?: string, fallback?: string){
  var primary = artworkUrl(raw);
  var original = artworkUrl(fallback);
  if (!primary && !original) return "";
  var backup = primary && original && original !== primary ? ' data-fallback-src="' + esc(original) + '"' : "";
  return '<img alt="" loading="lazy" decoding="async" referrerpolicy="no-referrer"' + backup + ' src="' + esc(primary || original) + '">';
}

interface ArtworkRequest {
  urls: string[];
  index: number;
  retry: number;
}

var requests = new WeakMap<HTMLImageElement, ArtworkRequest>();
var nowKey = "";

export function renderNowArtwork(s: RemoteSnapshot | null){
  var img = $("now-cover-img") as HTMLImageElement;
  var box = $("now-cover");
  var urls = s ? [s.artwork, s.artworkFallback].concat(s.artworkAlternates || []) : [];
  var key = JSON.stringify([s?.songKey, urls]);
  if (key === nowKey) return;
  nowKey = key;
  var previous = requests.get(img);
  if (previous) clearTimeout(previous.retry);
  var candidates = Array.from(new Set(urls.map(artworkUrl).filter(Boolean)));
  requests.set(img, {urls:candidates, index:0, retry:0});
  if (candidates.length && img.classList.contains("loaded") && img.getAttribute("src") === candidates[0]) return;
  img.classList.remove("loaded");
  box.classList.remove("has-art");
  box.classList.toggle("art-pending", !!candidates.length);
  img.hidden = !candidates.length;
  if (candidates.length) img.setAttribute("src", candidates[0]);
  else img.removeAttribute("src");
}

function settleArtwork(event: Event){
  var img = event.target as HTMLImageElement;
  if (img.tagName !== "IMG" || img.hidden) return;
  var box = img.parentElement;
  if (!box || !box.matches(".now-cover,.result-cover,.feed-playlist-mono")) return;
  if (event.type === "load"){
    img.classList.add("loaded");
    box.classList.remove("art-pending");
    box.classList.add("has-art");
    return;
  }

  var request = requests.get(img);
  if (!request){
    // Lazy thumbnails only need request state if the first download fails.
    var urls = [img.getAttribute("src"), img.getAttribute("data-fallback-src")].map(artworkUrl).filter(Boolean);
    request = {urls:urls, index:0, retry:0};
    requests.set(img, request);
  }
  if (++request.index < request.urls.length){
    img.setAttribute("src", request.urls[request.index]);
    return;
  }
  // Retry the preferred size once after a transient failure. Polling never resets this budget.
  if (!request.retry && request.urls.length){
    request.retry = window.setTimeout(function(){
      if (img.isConnected && requests.get(img) === request) img.setAttribute("src", request.urls[0]);
    }, 800);
    return;
  }
  img.hidden = true;
  img.classList.remove("loaded");
  box.classList.remove("art-pending", "has-art");
}

export function bindArtworkEvents(){
  document.addEventListener("load", settleArtwork, true);
  document.addEventListener("error", settleArtwork, true);
}
