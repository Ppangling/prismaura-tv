var customThemeVars = ["--bg","--surface","--raised","--backdrop","--fg","--muted","--accent","--accent-fg","--accent-soft","--accent-border","--accent-glow","--accent-track","--line","--ok","--bad"];
export function normalizeThemeHue(value){
  var n = Math.round(Number(value));
  if (!isFinite(n)) n = 195;
  return ((n % 360) + 360) % 360;
}
export function customHueName(hue){
  var h = normalizeThemeHue(hue);
  if (h <= 14 || h >= 345) return "玫瑰绯夜";
  if (h <= 44) return "复古赤陶";
  if (h <= 74) return "暖金琥珀";
  if (h <= 134) return "松林微雾";
  if (h <= 174) return "苔青夜雾";
  if (h <= 214) return "深海微光";
  if (h <= 249) return "夜幕冰蓝";
  if (h <= 294) return "暮光星紫";
  return "晚霞玫瑰";
}
export function applyCustomThemeCss(themeName, hue){
  var bodyStyle = document.body.style;
  var rootStyle = document.documentElement.style;
  if (themeName !== "custom"){
    for (var i = 0; i < customThemeVars.length; i++) bodyStyle.removeProperty(customThemeVars[i]);
    rootStyle.removeProperty("background");
    return;
  }
  var h = normalizeThemeHue(hue);
  bodyStyle.setProperty("--bg", "hsl(" + h + ",32%,4.5%)");
  bodyStyle.setProperty("--surface", "hsl(" + h + ",28%,10%)");
  bodyStyle.setProperty("--raised", "hsl(" + h + ",26%,14.5%)");
  bodyStyle.setProperty("--backdrop", "hsl(" + h + ",36%,2.5%)");
  bodyStyle.setProperty("--fg", "hsl(" + h + ",18%,94%)");
  bodyStyle.setProperty("--muted", "hsl(" + h + ",14%,63%)");
  bodyStyle.setProperty("--accent", "hsl(" + h + ",44%,68%)");
  bodyStyle.setProperty("--accent-fg", "hsl(" + h + ",40%,8%)");
  bodyStyle.setProperty("--accent-soft", "hsla(" + h + ",44%,68%,.12)");
  bodyStyle.setProperty("--accent-border", "hsla(" + h + ",44%,68%,.42)");
  bodyStyle.setProperty("--accent-glow", "hsla(" + h + ",34%,52%,.24)");
  bodyStyle.setProperty("--accent-track", "hsla(" + h + ",44%,68%,.28)");
  bodyStyle.setProperty("--line", "hsl(" + h + ",24%,20%)");
  bodyStyle.setProperty("--ok", "#8FBC8F");
  bodyStyle.setProperty("--bad", "#D98C92");
  rootStyle.setProperty("background", "hsl(" + h + ",36%,2.5%)");
}
