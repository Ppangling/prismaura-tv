import { dismissFeedback, send, submitAction } from "../api/client";
import { focusPluginReplacement, renderPluginReplacement, showSheetImportSource, submitPluginReplacement } from "../sheets/modal";
import { hostName, isAllowedFileType, looksLikeBinaryText, sessionState, sheetsState } from "../store/state";
import { editSearch, submitSearch } from "../views/search";
import { $ } from "../views/dom";

export function bindImportsEvents() {
  $("search-sources").addEventListener("click", function(){ $("tab-sources").click(); });
  $("search-input").addEventListener("input", editSearch);
  $("search-suggestions").addEventListener("click", function(event){
    var choice = (event.target as Element).closest("button");
    if (!choice) return;
    $("search-input").value = choice.getAttribute("data-query") || choice.textContent;
    submitSearch();
  });
  $("search-form").addEventListener("submit", function(event){
    event.preventDefault();
    submitSearch();
  });
  function selectMethod(file: boolean){
    $("method-url").setAttribute("aria-pressed", String(!file));
    $("method-file").setAttribute("aria-pressed", String(file));
    $("import-form").hidden = file;
    $("local-import").hidden = !file;
  }
  $("method-url").addEventListener("click", function(){ selectMethod(false); });
  $("method-file").addEventListener("click", function(){ selectMethod(true); });

  var address = $("import-input");
  function updateAddress(error?: string){
    $("import-clear").hidden = !address.value;
    $("import-hint").textContent = error || "支持插件脚本和订阅清单。";
    $("import-hint").classList.toggle("invalid", !!error);
    address.setAttribute("aria-invalid", String(!!error));
  }
  address.addEventListener("input", function(){ updateAddress(); });
  $("import-clear").addEventListener("click", function(){
    address.value = "";
    dismissFeedback($("import-result"));
    updateAddress();
    address.focus();
  });
  $("import-form").addEventListener("submit", function(event){
    event.preventDefault();
    var url = address.value.trim();
    if (!url || !address.validity.valid || !/^https?:\/\//i.test(url)){
      updateAddress("请填写完整的 http:// 或 https:// 地址");
      address.focus();
      return;
    }
    submitAction(this, "import", url, $("import-result"), function(){
      if (address.value.trim() === url){ address.value = ""; updateAddress(); address.blur(); }
    });
  });

  var picker = $("plugin-file");
  var fileSubmit = $("file-submit");
  function showFile(file?: File, error?: string){
    if (!file) picker.value = "";
    $("file-name").textContent = file ? file.name : "选择本地文件";
    $("file-size").textContent = error || (file ? Math.ceil(file.size / 1024) + " KB · 点击重选" : "插件 .js、.mjs、.cjs 或订阅 .json");
    $("file-size").classList.toggle("invalid", !!error);
    fileSubmit.disabled = !file;
  }
  $("plugin-file-pick").addEventListener("click", function(){ picker.click(); });
  picker.addEventListener("change", function(){
    dismissFeedback($("import-result"));
    var file = picker.files && picker.files[0];
    if (!file){ showFile(); return; }
    if (!isAllowedFileType(file, [".js", ".mjs", ".cjs", ".json"])){
      showFile(null, "请选择插件脚本或 JSON 订阅文件");
      return;
    }
    var snapshot = sessionState.snapshot;
    if (!snapshot || !isFinite(snapshot.maxPluginBytes) || !(snapshot.maxPluginBytes > 0)){ showFile(null, "请先连接" + hostName(snapshot)); return; }
    var limit = /\.json$/i.test(file.name) ? snapshot.maxManifestBytes || 384 * 1024 : snapshot.maxPluginBytes;
    if (!file.size || !isFinite(limit) || file.size > limit){
      showFile(null, !file.size ? "文件为空，请重新选择" : "文件超过 " + Math.round(limit / 1024) + " KB，请重新选择");
      return;
    }
    showFile(file);
  });
  fileSubmit.addEventListener("click", function(){
    var file = picker.files && picker.files[0];
    if (!file || fileSubmit.disabled) return;
    var reader = new FileReader();
    fileSubmit.disabled = true;
    reader.onload = function(){
      if (picker.files[0] !== file || sessionState.snapshot?.partyMode) return;
      var rawText = String(reader.result || "");
      if (looksLikeBinaryText(rawText)){
        showFile(null, "文件包含二进制内容，请选择文本文件");
        return;
      }
      fileSubmit.disabled = false;
      submitAction(fileSubmit, "importFile", JSON.stringify({name:file.name, source:rawText}), $("import-result"), function(){
        if (picker.files[0] === file) showFile();
      });
    };
    reader.onerror = function(){ showFile(null, "文件读取失败，请重新选择"); };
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
