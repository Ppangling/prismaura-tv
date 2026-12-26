import { fetchJson, online, partyClientId, poll } from "../api/client";
import { backupState, hostName, isAllowedFileType, looksLikeBinaryText, sessionState, sourcesState } from "../store/state";
import { base, preview } from "../api/config";
import { $, toast, confirmAction } from "./dom";
import { render } from "./player";

export function bindBackupDiagnosticsEvents() {
  interface MusicFreeImportSummary {
    message?: string;
    favoritesAdded?: number;
    playlistsImported?: number;
    starredAdded?: number;
    songsImported?: number;
    unmatchedSongs?: number;
    unmatchedPlatforms?: string[];
  }

  var SUPPORT_EMAIL = "prism@240524.xyz";
  var feedbackTemplate = "PrismAura 使用反馈\n\n我遇到的问题或建议：\n\n设备型号：\n应用版本：\n操作步骤（如适用）：";
  function copyText(text: string, label: string){
    function fallback(){
      var ta = document.createElement("textarea");
      ta.value = text; ta.setAttribute("readonly", ""); ta.style.position = "fixed"; ta.style.opacity = "0";
      document.body.appendChild(ta); ta.select(); ta.setSelectionRange(0, text.length);
      var ok = false; try { ok = document.execCommand("copy"); } catch (e) {}
      ta.remove();
      toast(ok ? label : "请手动长按上方邮箱复制");
    }
    if (navigator.clipboard && window.isSecureContext){
      navigator.clipboard.writeText(text).then(function(){ toast(label); }, fallback);
    } else fallback();
  }
  /* 微信/QQ/支付宝等内置浏览器对带 ?subject=&body= 的 mailto: 经常把查询串整段塞进收件人，
     这些环境按 UA 降级为纯邮箱地址并在点击时顺手把反馈模板放进剪贴板；正常浏览器保留自动预填。 */
  var mailLink = $("feedback-mail");
  var isInAppBrowser = /MicroMessenger|QQ\/|AlipayClient|DingTalk|Weibo/i.test(navigator.userAgent || "");
  if (mailLink && isInAppBrowser){
    mailLink.setAttribute("href", "mailto:" + SUPPORT_EMAIL);
    mailLink.addEventListener("click", function(){ copyText(feedbackTemplate, "已复制反馈模板，直接粘贴即可"); });
    $("feedback-mail-hint").textContent = "邮箱：" + SUPPORT_EMAIL + "（内置浏览器点击将同时复制模板）";
  }
  $("copy-email").addEventListener("click", function(){ copyText(SUPPORT_EMAIL, "已复制反馈邮箱"); });
  $("copy-feedback-template").addEventListener("click", function(){ copyText(feedbackTemplate, "已复制反馈模板"); });

  function backupName(){
    var d = new Date();
    function two(n: number){ return String(n).padStart(2, "0"); }
    return "prism-backup-" + d.getFullYear() + two(d.getMonth() + 1) + two(d.getDate()) + "-" + two(d.getHours()) + two(d.getMinutes()) + ".json";
  }
  /* Export returns a file payload and has its own pending state, not an ordinary action toast. */
  $("backup-export").addEventListener("click", function(){
    if (preview){ toast("预览模式不生成备份"); return; }
    if (/MicroMessenger/i.test(navigator.userAgent || "")){
      toast("微信内置浏览器不支持直接下载，请点右上角「在浏览器打开」");
      return;
    }
    if (backupState.backupExporting || backupState.restoreSubmitting || backupState.musicFreeImporting || (sessionState.snapshot && sessionState.snapshot.restoreBusy)) return;
    var includeCredentials = !!($("backup-include-credentials") && $("backup-include-credentials").checked);
    backupState.backupExporting = true;
    $("backup-export").disabled = true;
    var host = hostName(sessionState.snapshot);
    $("backup-export").textContent = includeCredentials ? ("请在" + host + "确认…") : "正在导出…";
    $("backup-import").disabled = true;
    if ($("backup-include-credentials")) $("backup-include-credentials").disabled = true;
    $("musicfree-import").disabled = true;
    if (includeCredentials) toast("请在" + host + "按「确认导出」以包含敏感凭据");
    var controller = new AbortController();
    var timer = setTimeout(function(){ controller.abort(); }, 35000);
    fetch(base + "/action", {
      method:"POST", cache:"no-store", signal:controller.signal,
      headers:{"Content-Type":"application/json"},
      body:JSON.stringify({type:"backup", download:true, value:JSON.stringify({includeCredentials:includeCredentials}), cid:partyClientId})
    })
      .then(function(response): Promise<Blob | null>{
        if (response.status === 401 || response.status === 403) throw Object.assign(new Error("expired"), {expired:true});
        if (response.ok && response.headers.get("Content-Type") === "application/octet-stream"){
          var expected = Number(response.headers.get("Content-Length"));
          return response.blob().then(function(blob){
            if (!blob.size || blob.size !== expected) throw new Error("incomplete");
            return blob;
          });
        }
        return response.json().then(function(j){
          if (!response.ok || !j.ok || !j.data){ toast(j.error || "导出失败"); return null; }
          return new Blob([j.data], {type:"application/json"});
        });
      })
      .then(function(blob){
        if (!blob) return;
        var a = document.createElement("a");
        a.href = URL.createObjectURL(blob);
        a.download = backupName();
        document.body.appendChild(a);
        a.click();
        setTimeout(function(){ URL.revokeObjectURL(a.href); a.remove(); }, 4000);
        toast(includeCredentials ? "含敏感凭据的备份已生成，请妥善保管" : "备份已生成（已默认脱敏敏感凭据）");
      })
      .catch(function(err){
        if (err.expired){
          online(false, true);
          toast("连接已失效，请重新扫码");
        } else if (err.name === "AbortError") toast("备份导出超时，请重试");
        else if (err.message === "incomplete") toast("备份文件不完整，请重新导出");
        else toast("备份导出失败，请检查连接后重试");
      })
      .then(function(){
        clearTimeout(timer);
        backupState.backupExporting = false;
        if (sessionState.snapshot) render(sessionState.snapshot, true);
        else {
          $("backup-export").disabled = false;
          $("backup-export").textContent = "导出备份";
          $("backup-import").disabled = false;
          if ($("backup-include-credentials")) $("backup-include-credentials").disabled = false;
          $("musicfree-import").disabled = false;
        }
      });
  });
  $("backup-import").addEventListener("click", function(){ $("backup-file").click(); });
  $("backup-file").addEventListener("change", function(this: HTMLInputElement){
    var file = this.files && this.files[0];
    if (!file) return;
    if (!isAllowedFileType(file, [".json"])){ toast("仅支持 .json 格式的备份文件"); this.value = ""; return; }
    if (file.size > 32 * 1024 * 1024){ toast("备份文件超过 32 MB"); this.value = ""; return; }
    var host = hostName(sessionState.snapshot);
    this.value = "";
    confirmAction("恢复备份", "恢复会覆盖" + host + "上的收藏、音源与设置。继续后还需在" + host + "确认。", function(){
      var reader = new FileReader();
      reader.onload = function(){
        var rawText = String(reader.result || "");
        if (looksLikeBinaryText(rawText)){ toast("文件格式无效，请选择 .json 备份文件"); $("backup-file").value = ""; return; }
        backupState.restoreSubmitting = true; backupState.restoreLocalError = "";
        sourcesState.openConfig = null; sourcesState.sourcesSignature = "";
        if (sessionState.snapshot) render(sessionState.snapshot, true);
        fetchJson("/api/backup/restore?cid=" + encodeURIComponent(partyClientId), {
          method: "POST",
          headers: {"Content-Type": "application/json"},
          body: rawText,
        }, 35000).then(function(result){
          backupState.restoreSubmitting = false;
          $("backup-file").value = "";
          if (!result || !result.ok) {
            var errMsg = (result && result.error) || "请稍后重试";
            backupState.restoreLocalError = "无法开始恢复：" + errMsg;
            toast(errMsg);
          } else if (result.pendingConfirmation && result.message) {
            toast(result.message);
          }
          if (sessionState.snapshot) render(sessionState.snapshot, true);
          poll();
        }).catch(function(err){
          backupState.restoreSubmitting = false;
          $("backup-file").value = "";
          var expired = !!(err && err.expired);
          online(false, expired);
          backupState.restoreLocalError = expired
            ? "当前连接已失效，请在" + hostName(sessionState.snapshot) + "重新扫码连接"
            : "恢复备份请求失败，请检查连接后重试";
          toast(expired ? "连接已失效，请重新扫码" : "恢复请求失败，请检查连接后重试");
          if (sessionState.snapshot) render(sessionState.snapshot, true);
          poll();
        });
      };
      reader.onerror = function(){ toast("无法读取文件"); $("backup-file").value = ""; };
      reader.readAsText(file);
    });
  });
  function formatMusicFreeSummary(j: MusicFreeImportSummary){
    if (j && j.message) return j.message;
    var fav = Number((j && j.favoritesAdded) || 0);
    var sheets = Number((j && j.playlistsImported) || 0);
    var starred = Number((j && j.starredAdded) || 0);
    var songs = Number((j && j.songsImported) || 0);
    var unmatched = Number((j && j.unmatchedSongs) || 0);
    var platforms = (j && Array.isArray(j.unmatchedPlatforms)) ? j.unmatchedPlatforms : [];
    if (!songs && !sheets && !starred) return "导入完成：备份中的歌曲与收藏歌单均已在曲库中，无需重复添加";
    var parts = [];
    if (fav > 0) parts.push("新增收藏 " + fav + " 首");
    if (sheets > 0) parts.push("导入歌单 " + sheets + " 个");
    if (starred > 0) parts.push("新增收藏歌单 " + starred + " 个");
    if (songs > 0 || !starred) parts.push("共新增 " + songs + " 首歌曲");
    var tail = unmatched > 0
      ? "（其中 " + unmatched + " 首来自未安装音源" + (platforms.length ? "：" + platforms.slice(0, 4).join("、") + (platforms.length > 4 ? " 等" : "") : "") + "）"
      : "";
    return "已导入 MusicFree 备份：" + parts.join("，") + tail;
  }
  $("musicfree-import").addEventListener("click", function(){
    if (preview){ toast("预览模式不支持导入 MusicFree 备份"); return; }
    if (backupState.backupExporting || backupState.restoreSubmitting || backupState.musicFreeImporting || (sessionState.snapshot && (sessionState.snapshot.restoreBusy || sessionState.snapshot.partyMode))) return;
    $("musicfree-file").click();
  });
  $("musicfree-file").addEventListener("change", function(this: HTMLInputElement){
    var file = this.files && this.files[0];
    if (!file) return;
    if (!isAllowedFileType(file, [".json"])){ toast("仅支持 .json 格式的 MusicFree 备份文件"); this.value = ""; return; }
    if (file.size > 4 * 1024 * 1024){ toast("备份文件超过 4 MB"); this.value = ""; return; }
    var reader = new FileReader();
    reader.onload = function(){
      var rawText = String(reader.result || "");
      if (looksLikeBinaryText(rawText)){ toast("文件格式无效，请选择 .json 备份文件"); $("musicfree-file").value = ""; return; }
      backupState.musicFreeImporting = true; backupState.restoreLocalError = "";
      if (sessionState.snapshot) render(sessionState.snapshot, true);
      fetchJson("/api/backup/import-musicfree?cid=" + encodeURIComponent(partyClientId), {
        method: "POST",
        headers: {"Content-Type": "application/json"},
        body: rawText,
      }, 35000).then(function(j){
        backupState.musicFreeImporting = false;
        $("musicfree-file").value = "";
        if (j && j.ok){
          var summary = formatMusicFreeSummary(j);
          backupState.restoreLocalError = "";
          if (sessionState.snapshot){
            sessionState.snapshot.restoreMessage = summary;
            sessionState.snapshot.restoreFailed = false;
          }
          toast(summary);
        } else {
          var errMsg = (j && j.error) || "导入失败，请检查文件格式";
          backupState.restoreLocalError = "导入失败：" + errMsg;
          toast(errMsg);
        }
        if (sessionState.snapshot) render(sessionState.snapshot, true);
        poll();
      }).catch(function(err){
        backupState.musicFreeImporting = false;
        $("musicfree-file").value = "";
        var expired = !!(err && err.expired);
        online(false, expired);
        backupState.restoreLocalError = expired
          ? "当前连接已失效，请在" + hostName(sessionState.snapshot) + "重新扫码连接"
          : "导入 MusicFree 备份失败，请检查连接后重试";
        toast(expired ? "连接已失效，请重新扫码" : "导入失败，请检查连接后重试");
        if (sessionState.snapshot) render(sessionState.snapshot, true);
        poll();
      });
    };
    reader.onerror = function(){ toast("无法读取文件"); $("musicfree-file").value = ""; };
    reader.readAsText(file);
  });

  function diagnosticsName(){
    var d = new Date();
    function two(n: number){ return String(n).padStart(2, "0"); }
    return "prismaura-diagnostics-" + d.getFullYear() + two(d.getMonth() + 1) + two(d.getDate()) + "-" + two(d.getHours()) + two(d.getMinutes()) + ".md";
  }
  $("diag-export").addEventListener("click", function(){
    if (preview){ toast("预览模式不生成诊断报告"); return; }
    if (sessionState.snapshot && sessionState.snapshot.partyMode){ toast("聚会点歌模式不支持导出诊断报告"); return; }
    if (backupState.diagExporting) return;
    backupState.diagExporting = true;
    $("diag-export").disabled = true;
    $("diag-export").textContent = "正在生成…";
    var controller = new AbortController();
    var timer = setTimeout(function(){ controller.abort(); }, 15000);
    fetch(base + "/api/diagnostics?cid=" + encodeURIComponent(partyClientId), {method:"GET", cache:"no-store", signal:controller.signal})
      .then(function(r){
        if (r.status === 401 || r.status === 403){
          return r.text().then(function(txt){
            var msg = "会话已失效或当前模式不支持导出";
            var parsed;
            try { parsed = JSON.parse(txt); } catch (e) {}
            if (r.status === 401 || (parsed && parsed.code === "SESSION_EXPIRED")){
              online(false, true);
              msg = "连接已失效，请重新扫码";
            } else if (parsed && parsed.error) msg = parsed.error;
            throw new Error(msg);
          });
        }
        if (!r.ok) throw new Error("获取诊断报告失败");
        return r.text();
      })
      .then(function(text){
        backupState.diagReportText = String(text || "");
        $("diag-preview").textContent = backupState.diagReportText;
        $("diag-preview").hidden = !backupState.diagReportText;
        $("diag-actions").hidden = !backupState.diagReportText;
        toast("诊断报告已生成，提交 Issue 前请快速核对");
      })
      .catch(function(err){
        toast((err && err.message) || "获取诊断报告失败，请检查连接");
      })
      .then(function(){
        clearTimeout(timer);
        backupState.diagExporting = false;
        if (sessionState.snapshot) render(sessionState.snapshot, true);
        else {
          $("diag-export").disabled = false;
          $("diag-export").textContent = "导出诊断报告";
          $("diag-copy").disabled = !backupState.diagReportText;
          $("diag-download").disabled = !backupState.diagReportText;
        }
      });
  });
  $("diag-copy").addEventListener("click", function(){
    if (!backupState.diagReportText) return;
    copyText(backupState.diagReportText, "已复制诊断报告，公开提交 Issue 前请快速核对");
  });
  $("diag-download").addEventListener("click", function(){
    if (!backupState.diagReportText) return;
    if (/MicroMessenger/i.test(navigator.userAgent || "")){
      toast("微信内置浏览器不支持直接下载，请点「一键复制」或在浏览器打开");
      return;
    }
    var blob = new Blob([backupState.diagReportText], {type:"text/markdown;charset=utf-8"});
    var a = document.createElement("a");
    a.href = URL.createObjectURL(blob);
    a.download = diagnosticsName();
    document.body.appendChild(a);
    a.click();
    setTimeout(function(){ URL.revokeObjectURL(a.href); a.remove(); }, 4000);
    toast("诊断报告已下载，公开提交 Issue 前请快速核对");
  });
}
