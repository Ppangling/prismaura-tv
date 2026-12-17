import { showLyricSearch } from "../sheets/lyric-search";
import { poll, send } from "../api/client";
import type { ChoicePreferenceKey } from "../api/snapshot";
import { showHomeShelves, showLyricFallbacks, showPreference, showRadioSources } from "../sheets/modal";
import { preferencesState, sessionState } from "../store/state";
import { $ } from "../views/dom";
import { applyCustomThemeCss, customHueName, normalizeThemeHue } from "../views/theme";
import { renderPreferences } from "../views/player";

export function bindPreferencesEvents() {
  document.querySelectorAll(".chips button").forEach(function(button){
    button.addEventListener("click", function(){
      send(button.parentElement.getAttribute("data-group"), button.getAttribute("data-value"));
    });
  });
  (function(){
    var range = $("custom-hue-range");
    if (!range) return;
    function commitHue(h, immediate){
      var normalized = normalizeThemeHue(h);
      preferencesState.pendingHue = normalized;
      preferencesState.pendingHueAt = performance.now();
      if (immediate){
        clearTimeout(preferencesState.hueSyncTimer);
        preferencesState.hueSyncTimer = 0;
        if (preferencesState.lastSentHue !== normalized){
          preferencesState.lastSentHue = normalized;
          send("preference", JSON.stringify({key:"customThemeHue", value:String(normalized)}));
        }
        return;
      }
      if (!preferencesState.hueSyncTimer){
        preferencesState.hueSyncTimer = setTimeout(function(){
          preferencesState.hueSyncTimer = 0;
          if (preferencesState.lastSentHue !== preferencesState.hueDragValue){
            preferencesState.lastSentHue = preferencesState.hueDragValue;
            send("preference", JSON.stringify({key:"customThemeHue", value:String(preferencesState.hueDragValue)}));
          }
        }, 180);
      }
    }
    function beginHueDrag(){
      preferencesState.hueDragging = true;
      preferencesState.hueDragDirty = false;
      preferencesState.hueDragValue = normalizeThemeHue(range.value);
      preferencesState.lastSentHue = preferencesState.hueDragValue;
    }
    function endHueDrag(){
      if (!preferencesState.hueDragging) return;
      var dirty = preferencesState.hueDragDirty;
      preferencesState.hueDragging = false;
      preferencesState.hueDragDirty = false;
      if (dirty) commitHue(preferencesState.hueDragValue, true);
    }
    range.addEventListener("pointerdown", beginHueDrag);
    range.addEventListener("touchstart", beginHueDrag, {passive:true});
    range.addEventListener("input", function(){
      preferencesState.hueDragging = true;
      preferencesState.hueDragDirty = true;
      preferencesState.hueDragValue = normalizeThemeHue(range.value);
      applyCustomThemeCss("custom", preferencesState.hueDragValue);
      $("custom-hue-label").textContent = customHueName(preferencesState.hueDragValue) + " · " + preferencesState.hueDragValue + "°";
      commitHue(preferencesState.hueDragValue, false);
    });
    range.addEventListener("change", function(){
      preferencesState.hueDragValue = normalizeThemeHue(range.value);
      preferencesState.hueDragging = false;
      preferencesState.hueDragDirty = false;
      commitHue(preferencesState.hueDragValue, true);
    });
    range.addEventListener("pointerup", endHueDrag);
    range.addEventListener("pointercancel", endHueDrag);
    range.addEventListener("touchend", endHueDrag);
    range.addEventListener("touchcancel", endHueDrag);
  })();
  function handlePreferenceChange(event: Event){
    var control = event.target as HTMLInputElement;
    var key = control.getAttribute("data-preference");
    var shelf = control.getAttribute("data-shelf");
    if (!key && shelf === null) return;
    var pending = key || "shelf:" + shelf;
    preferencesState.pendingPreferences.add(pending);
    control.disabled = true;
    var value = control.type === "checkbox" ? String(control.checked) : control.value;
    var command = key ? "preference" : "homeShelf";
    var payload = key ? {key:key,value:value} : {id:shelf,visible:control.checked};
    send(command, JSON.stringify(payload)).then(function(result){
      preferencesState.pendingPreferences.delete(pending);
      if (result.ok && sessionState.snapshot){
        if (key) sessionState.snapshot[key] = control.checked;
        else (sessionState.snapshot.homeShelves || []).forEach(function(item){ if (item.id === shelf) item.visible = control.checked; });
      }
      if (sessionState.snapshot) renderPreferences(sessionState.snapshot);
      poll();
    });
  }
  $("panel-settings").addEventListener("change", handlePreferenceChange);
  $("playback-actions").addEventListener("change", handlePreferenceChange);
  $("panel-sources").addEventListener("change", handlePreferenceChange);
  document.querySelectorAll<HTMLDetailsElement>("details.settings-fold[data-settings-group]").forEach(function(node){
    var gid = node.getAttribute("data-settings-group");
    if (gid && Object.prototype.hasOwnProperty.call(preferencesState.settingsGroupStates, gid)){
      node.open = !!preferencesState.settingsGroupStates[gid];
    }
  });
  $("panel-settings").addEventListener("toggle", function(event){
    var target = event.target as HTMLDetailsElement;
    var gid = target && target.getAttribute ? target.getAttribute("data-settings-group") : null;
    if (!gid) return;
    preferencesState.settingsGroupStates[gid] = !!target.open;
    try { sessionStorage.setItem("prism-settings-groups", JSON.stringify(preferencesState.settingsGroupStates)); } catch (e) {}
  }, true);
  $("panel-settings").addEventListener("click", function(event){
    var target = event.target as Element;
    var lyricSearchBtn = target.closest<HTMLButtonElement>("#lyric-search-btn");
    if (lyricSearchBtn) {
      if (!lyricSearchBtn.disabled) showLyricSearch();
      return;
    }
    var fallbackBtn = target.closest<HTMLButtonElement>("[data-lyric-fallback]");
    if (fallbackBtn){
      if (!fallbackBtn.disabled) showLyricFallbacks();
      return;
    }
    var radioBtn = target.closest<HTMLButtonElement>("[data-radio-sources]");
    if (radioBtn){
      if (!radioBtn.disabled) showRadioSources();
      return;
    }
    var shelvesBtn = target.closest<HTMLButtonElement>("[data-home-shelves]");
    if (shelvesBtn){
      if (!shelvesBtn.disabled) showHomeShelves();
      return;
    }
    var control = target.closest<HTMLButtonElement>(".setting-choice");
    var key = control && control.getAttribute("data-preference");
    if (key) showPreference(key as ChoicePreferenceKey);
  });
}
