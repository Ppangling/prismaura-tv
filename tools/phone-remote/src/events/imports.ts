import { send, submitAction } from "../api/client";
import { focusPluginReplacement, renderPluginReplacement, showSheetImportSource, submitPluginReplacement } from "../sheets/modal";
import { hostName, isAllowedFileType, looksLikeBinaryText, sessionState, sheetsState } from "../store/state";
import { $, toast } from "../views/dom";

export function bindImportsEvents() {
  $("search-form").addEventListener("submit", function(event){
    event.preventDefault();
    var input = $("search-input"), q = input.value.trim();
    if (!q){ input.focus(); return; }
    send("search", q, function(){ input.blur(); });
  });
  $("import-form").addEventListener("submit", function(event){
    event.preventDefault();
    var input = $("import-input"), url = input.value.trim();
    if (!url){ input.focus(); return; }
    submitAction(this, "import", url, $("import-result"), function(){ if (input.value.trim() === url) input.value = ""; input.blur(); });
  });
  $("plugin-file-pick").addEventListener("click", function(){ $("plugin-file").click(); });
  $("plugin-file").addEventListener("change", function(){
    var input = this;
    var file = input.files && input.files[0];
    if (!file) return;
    if (!isAllowedFileType(file, [".js", ".mjs", ".cjs", ".json"])){
      toast("仅支持导入 .js 插件脚本或 .json 订阅文件");
      input.value = "";
      return;
    }
    var maxPluginBytes = Number(sessionState.snapshot && sessionState.snapshot.maxPluginBytes);
    if (!isFinite(maxPluginBytes) || maxPluginBytes <= 0){ toast("请先连接" + hostName(sessionState.snapshot) + "再导入插件"); input.value = ""; return; }
    var isJsonManifest = /\.json$/i.test(file.name || "");
    var maxAllowedBytes = isJsonManifest ? Number((sessionState.snapshot && sessionState.snapshot.maxManifestBytes) || (384 * 1024)) : maxPluginBytes;
    if (file.size > maxAllowedBytes){
      toast((isJsonManifest ? "订阅文件超过 " : "插件文件超过 ") + Math.round(maxAllowedBytes / 1024) + " KiB");
      input.value = "";
      return;
    }
    var reader = new FileReader();
    reader.onload = function(){
      var rawText = String(reader.result || "");
      if (looksLikeBinaryText(rawText)){
        toast("文件包含二进制内容，请选择 .js 或 .json 文本文件");
        input.value = "";
        return;
      }
      submitAction(null, "importFile", JSON.stringify({name:file.name, source:rawText}), $("import-result"), function(){ input.value = ""; });
    };
    reader.onerror = function(){ toast("无法读取插件文件"); input.value = ""; };
    reader.readAsText(file, "UTF-8");
  });
  $("plugin-replacement-cancel").addEventListener("click", function(){ submitPluginReplacement("cancel", false); });
  $("plugin-replacement-confirm").addEventListener("click", function(){ submitPluginReplacement("replace", false); });
  $("plugin-replacement-new").addEventListener("click", function(){ submitPluginReplacement("new", false); });
  $("plugin-replacement-target").addEventListener("change", function(){ if (sessionState.snapshot) renderPluginReplacement(sessionState.snapshot); });
  $("plugin-replacement-all").addEventListener("change", function(){ if (sessionState.snapshot) renderPluginReplacement(sessionState.snapshot); });

  document.addEventListener("focusin", function(event){
    var modal = $("plugin-replacement");
    if (!modal.hidden && !modal.contains(event.target as Node)) focusPluginReplacement();
  });
  document.addEventListener("keydown", function(event){
    var modal = $("plugin-replacement");
    if (modal.hidden) return;
    if (event.key === "Escape" || event.key === "Esc"){
      event.preventDefault();
      if (!$("plugin-replacement-cancel").disabled) submitPluginReplacement("cancel", true);
    } else if (event.key === "Tab"){
      var buttons = Array.from(modal.querySelectorAll<HTMLElement>("button:not([disabled]),select:not([disabled]),input:not([disabled])")).filter(function(el){ return !el.closest("[hidden]"); });
      if (!buttons.length){ event.preventDefault(); return; }
      var first = buttons[0], last = buttons[buttons.length - 1];
      if (event.shiftKey && document.activeElement === first){ event.preventDefault(); last.focus(); }
      else if (!event.shiftKey && document.activeElement === last){ event.preventDefault(); first.focus(); }
    }
  });
  $("plugin-replacement").addEventListener("click", function(event){
    if (event.target === this){
      if (!$("plugin-replacement-cancel").disabled) submitPluginReplacement("cancel", true);
    }
  });
  $("sheet-source-pick").addEventListener("click", function(){
    if (!this.disabled) showSheetImportSource();
  });
  $("sheet-form").addEventListener("submit", function(event){
    event.preventDefault();
    if ($("sheet-import-btn").disabled) return;
    var input = $("sheet-url"), link = input.value.trim(), name = $("sheet-name").value.trim();
    if (!link){ input.focus(); return; }
    submitAction(this, "importSheet", JSON.stringify({url:link,name:name,sourceId:sheetsState.sheetImportSourceId}), $("sheet-result"), function(){
      if (input.value.trim() === link) input.value = "";
      if ($("sheet-name").value.trim() === name) $("sheet-name").value = "";
      input.blur();
    });
  });
}
