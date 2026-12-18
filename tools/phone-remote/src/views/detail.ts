import { navigationState, sheetsState } from "../store/state";
import { $ } from "./dom";

var current = "";
var previousScroll = 0;
var returnButton: HTMLElement | null = null;

export function detailParent(id: string){
  if (id === "import-source" || id === "import-sheet") return "sources";
  if (/^settings-(playback|display|discovery|data)$/.test(id)) return "settings";
  return "";
}

export function showDetail(id: string){
  if (id === current) return;
  var main = document.querySelector(".main");
  if (current) $(current).hidden = true;
  if (id){
    if (!current) previousScroll = main.scrollTop;
    document.body.setAttribute("data-detail", id);
    $(id).hidden = false;
    main.scrollTop = 0;
    $(id).querySelector<HTMLElement>("h2").focus({preventScroll:true});
  } else {
    document.body.removeAttribute("data-detail");
    main.scrollTop = previousScroll;
    if (returnButton) returnButton.focus({preventScroll:true});
    returnButton = null;
  }
  current = id;
}

export function bindDetailEvents(){
  function goBack(){
    if (!current) return;
    if (history.state && history.state.prismDetail === current) history.back();
    else {
      history.replaceState(null, "", "#" + detailParent(current));
      showDetail("");
    }
  }
  document.querySelectorAll<HTMLElement>("[data-open]").forEach(function(button){
    button.addEventListener("click", function(){
      var id = button.getAttribute("data-open");
      if (detailParent(id) !== navigationState.tab) return;
      returnButton = button;
      history.replaceState(null, "", "#" + navigationState.tab);
      history.pushState({prismDetail:id}, "", "#" + id);
      showDetail(id);
    });
  });
  document.querySelectorAll("[data-back]").forEach(function(button){ button.addEventListener("click", goBack); });
  document.addEventListener("keydown", function(event){
    if (event.key === "Escape" && current && !sheetsState.sheetOpen && $("plugin-replacement").hidden) goBack();
  });
}
