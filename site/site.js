(function () {
  "use strict";

  document.documentElement.classList.add("has-js");

  var motionPreference = window.matchMedia("(prefers-reduced-motion: reduce)");
  var connection = navigator.connection || {};
  var dataSaver = connection.saveData === true || /(^|-)2g$/.test(connection.effectiveType || "");
  var canAutoplay = function () { return !motionPreference.matches && !dataSaver; };

  /* 1. Live Clock for Ambient Gallery Hero Scene & Story Monitor */
  function updateGalleryClock() {
    var clockEls = document.querySelectorAll("[data-live-clock]");
    var dateEls = document.querySelectorAll("[data-live-date]");
    if (!clockEls.length && !dateEls.length) return;
    var now = new Date();
    var hh = String(now.getHours()).padStart(2, "0");
    var mm = String(now.getMinutes()).padStart(2, "0");
    var timeStr = hh + ":" + mm;
    var weekdays = ["星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"];
    var dateStr = (now.getMonth() + 1) + "月" + now.getDate() + "日 · " + weekdays[now.getDay()];
    clockEls.forEach(function (el) { el.textContent = timeStr; });
    dateEls.forEach(function (el) { el.textContent = dateStr; });
  }
  updateGalleryClock();
  setInterval(updateGalleryClock, 15000);

  /* 2. Hero Cinema Scene Switcher (syncs wall ambient light + video pause/resume) */
  var dockButtons = Array.prototype.slice.call(document.querySelectorAll("[data-switch-scene]"));
  var heroScenes = Array.prototype.slice.call(document.querySelectorAll("[data-hero-scene]"));
  var heroVideo = document.getElementById("hero-video");

  function setHeroScene(name) {
    document.documentElement.setAttribute("data-scene", name);
    dockButtons.forEach(function (btn) {
      var on = btn.getAttribute("data-switch-scene") === name;
      btn.classList.toggle("is-active", on);
      btn.setAttribute("aria-selected", String(on));
    });
    heroScenes.forEach(function (panel) {
      var on = panel.getAttribute("data-hero-scene") === name;
      panel.hidden = !on;
      panel.classList.toggle("is-active", on);
    });
    if (heroVideo) {
      if (name === "lyrics" && canAutoplay()) {
        var p = heroVideo.play();
        if (p && typeof p.catch === "function") p.catch(function () {});
      } else if (name !== "lyrics") {
        heroVideo.pause();
      }
    }
  }
  dockButtons.forEach(function (btn) {
    btn.addEventListener("click", function () {
      setHeroScene(btn.getAttribute("data-switch-scene"));
    });
  });

  /* 3. Scroll-Driven Sticky Story Monitor + Interactive Party Jukebox Demo */
  var chapters = Array.prototype.slice.call(document.querySelectorAll(".chapter[data-chapter]"));
  var storyImg = document.getElementById("story-monitor-img");
  var storyGalleryLive = document.getElementById("story-gallery-live");
  var storyLabel = document.getElementById("story-monitor-label");
  var storyCaption = document.getElementById("story-monitor-caption");
  var storyStep = document.getElementById("story-monitor-step");

  function activateChapter(el) {
    if (!el) return;
    chapters.forEach(function (c) { c.classList.toggle("is-active", c === el); });
    var isGallery = el.getAttribute("data-chapter") === "gallery";
    if (storyGalleryLive) storyGalleryLive.hidden = !isGallery;
    if (storyImg) {
      storyImg.hidden = isGallery;
      var nextSrc = el.getAttribute("data-img");
      if (!isGallery && nextSrc && storyImg.getAttribute("src") !== nextSrc) {
        storyImg.classList.add("is-fading");
        setTimeout(function () {
          storyImg.setAttribute("src", nextSrc);
          storyImg.classList.remove("is-fading");
        }, 140);
      }
    }
    if (storyLabel) storyLabel.textContent = el.getAttribute("data-label") || "";
    if (storyCaption) storyCaption.textContent = el.getAttribute("data-caption") || "";
    if (storyStep) storyStep.textContent = el.getAttribute("data-step") || "";
  }

  chapters.forEach(function (ch) {
    ch.addEventListener("click", function () { activateChapter(ch); });
  });
  if ("IntersectionObserver" in window && chapters.length) {
    var chapterObserver = new IntersectionObserver(function (entries) {
      entries.forEach(function (entry) {
        if (entry.isIntersecting) activateChapter(entry.target);
      });
    }, { rootMargin: "-35% 0px -45% 0px", threshold: 0.01 });
    chapters.forEach(function (ch) { chapterObserver.observe(ch); });
  }

  var storyToast = document.getElementById("story-live-toast");
  var storyToastWho = document.getElementById("story-toast-who");
  var storyToastTrack = document.getElementById("story-toast-track");
  var tryPhoneStatus = document.getElementById("try-phone-status");
  var toastTimer = 0;

  document.querySelectorAll("[data-demo-song]").forEach(function (btn) {
    btn.addEventListener("click", function (event) {
      event.stopPropagation();
      var partyChapter = document.querySelector('.chapter[data-chapter="party"]');
      if (partyChapter) activateChapter(partyChapter);
      var song = btn.getAttribute("data-demo-song");
      var who = btn.getAttribute("data-demo-who");
      if (storyToastWho) storyToastWho.textContent = who;
      if (storyToastTrack) storyToastTrack.textContent = song;
      if (storyToast) storyToast.classList.add("is-shown");
      if (tryPhoneStatus) tryPhoneStatus.textContent = "已发送至电视：" + song;
      var oldText = btn.textContent;
      btn.textContent = "已发送 ✓";
      setTimeout(function () { btn.textContent = oldText; }, 1200);
      clearTimeout(toastTimer);
      toastTimer = setTimeout(function () {
        if (storyToast) storyToast.classList.remove("is-shown");
      }, 3200);
    });
  });

  /* 4. Live Page-Wide Theme Switcher */
  var themeButtons = Array.prototype.slice.call(document.querySelectorAll("[data-pick-theme]"));
  themeButtons.forEach(function (btn) {
    btn.addEventListener("click", function () {
      var theme = btn.getAttribute("data-pick-theme");
      document.documentElement.setAttribute("data-room-theme", theme);
      themeButtons.forEach(function (b) {
        var on = b === btn;
        b.classList.toggle("is-active", on);
        b.setAttribute("aria-pressed", String(on));
      });
    });
  });

  /* 5. Real App Screens Gallery (Keyboard & Click) */
  var screens = {
    home: {
      src: "./images/experience-home.webp",
      alt: "PrismAura 首页：继续播放、最近播放与音乐内容卡片",
      tag: "TV · HOME",
      title: "回到首页，接着听。",
      description: "继续播放、最近播放与极光电台从这里开始，正在播放的曲目始终留在视线焦点。",
      note: "首页内容随你的本机播放记录变化。",
      portrait: false
    },
    discover: {
      src: "./images/experience-discover.webp",
      alt: "PrismAura 发现页：分类入口、歌单与音乐榜单",
      tag: "TV · DISCOVER",
      title: "从分类和榜单找下一首。",
      description: "浏览歌单、常听歌手和音乐榜单，用方向键继续探索。",
      note: "推荐结果由已安装的音源提供，内容会因插件而异。",
      portrait: false
    },
    library: {
      src: "./images/experience-library.webp",
      alt: "PrismAura 我的页面：歌曲收藏与最近播放分类",
      tag: "TV · LIBRARY",
      title: "收藏和最近播放，分区收好。",
      description: "歌曲、专辑、歌手、歌单、最近播放与已登录音源的云端内容各自归类，长按即可打开对应操作。",
      note: "本机收藏、历史和歌单保存在设备上。",
      portrait: false
    },
    cloud: {
      src: "./images/experience-cloud.webp",
      alt: "PrismAura 云端界面，多个音源，分别登录。",
      tag: "TV · CLOUD LIBRARY",
      title: "多个音源，分别登录。",
      description: "在「我的 → 云端」切换音源，查看这个账号的歌单、每日推荐和私人雷达。手机遥控也有相同的音源切换入口。",
      note: "可用内容取决于各音源的账号能力和登录状态。",
      portrait: false
    },
    radio: {
      src: "./images/experience-radio.webp",
      alt: "PrismAura 电台界面，让极光电台接着选歌。",
      tag: "TV · AURA RADIO",
      title: "让极光电台接着选歌。",
      description: "在首页打开极光电台，从收藏和常听曲目出发，穿插不同音源的每日推荐和私人雷达。",
      note: "推荐内容不足时，还会从推荐歌单和榜单补充歌曲。",
      portrait: false
    },
    search: {
      src: "./images/experience-search.webp",
      alt: "PrismAura 搜索界面，一次搜索，看看不同版本。",
      tag: "TV · SEARCH",
      title: "一次搜索，看看不同版本。",
      description: "输入歌名或歌手，查看多个音源的结果。可单独选择一个音源，也能勾选几个一起搜。",
      note: "搜索结果和可播放范围由音源提供。",
      portrait: false
    },
    alternates: {
      src: "./images/experience-alternates.webp",
      alt: "PrismAura 换源界面，保留原曲，换个音源听。",
      tag: "TV · SOURCES",
      title: "保留原曲，换个音源听。",
      description: "打开「其他音源」，在相同版本和相似版本里选择。切换后，收藏和队列里仍是原来的那首歌。",
      note: "相同版本保留进度，相似版本从头试听。",
      portrait: false
    },
    lyrics: {
      src: "./images/experience-lyrics.webp",
      alt: "PrismAura 找歌词界面，哪一版歌词，跟得上现场？",
      tag: "TV · LYRIC SEARCH",
      title: "哪一版歌词，跟得上现场？",
      description: "在播放菜单里打开「搜索歌词」，按歌名查找并选择与当前录音匹配的版本。也可以用手机操作。",
      note: "需音源支持歌词搜索。手动选择仅对本次播放生效。",
      portrait: false
    },
    quiet: {
      src: "./images/experience-quiet.webp",
      alt: "PrismAura 纯音乐界面，纯音乐，静听此刻。",
      tag: "TV · INSTRUMENTAL",
      title: "纯音乐，静听此刻。",
      description: "没有歌词时封面自动居中，柔和的环境光晕随画面缓缓呼吸；切入沉浸模式也同样克制耐看。",
      note: "纯音乐与无歌词曲目会按当前播放状态显示相应提示。",
      portrait: false
    },
    settings: {
      src: "./images/experience-settings.webp",
      alt: "PrismAura 设置页：主题选择与播放界面偏好",
      tag: "TV · SETTINGS",
      title: "常用偏好，遥控器可达。",
      description: "切换主题、护屏与画框、启动自动续播、音质与音源偏好，全部围绕遥控器操作安排。",
      note: "截图展示外观设置。",
      portrait: false
    },
    qr: {
      src: "./images/experience-qr.webp",
      alt: "PrismAura 手机遥控二维码弹窗预览，演示二维码指向官网主页",
      tag: "LOCAL · QR",
      title: "扫码，让手机接上电视。",
      description: "在顶栏打开扫码弹窗即可连接手机遥控或一键开关聚会点歌模式，搜索、输入和管理音源更省心。",
      note: "为保护本机连接信息，演示图中的二维码指向官网主页（不含内网地址）。",
      portrait: false
    },
    phone: {
      src: "./images/experience-phone.webp",
      alt: "PrismAura 手机协同双模式实景：左侧全功能手机遥控，右侧多人聚会扫码点歌台",
      tag: "MOBILE · REMOTE",
      title: "输入交给手机，播放留在大屏。",
      description: "微信或浏览器扫码即用：日常切换全功能手机遥控与音源配置；朋友做客开启聚会点歌台，多人同时搜歌排队、查看播放歌单，锁死切歌与设置权限。",
      note: "左右并排展示全功能遥控与聚会点歌台真实界面。",
      portrait: false
    }
  };

  var tabs = Array.prototype.slice.call(document.querySelectorAll(".screen-tab"));
  var panel = document.getElementById("screen-panel");
  var image = document.getElementById("screen-image");
  var frame = document.querySelector(".screen-panel__frame");
  var tag = document.getElementById("screen-tag");
  var index = document.getElementById("screen-index");
  var heading = document.getElementById("screen-heading");
  var description = document.getElementById("screen-description");
  var note = document.getElementById("screen-note");
  var screenSelection = 0;

  function selectScreen(tab, moveFocus) {
    var data = screens[tab && tab.dataset.screen];
    if (!data || !image || !frame) return;
    var selection = ++screenSelection;

    tabs.forEach(function (item) {
      var selected = item === tab;
      item.classList.toggle("is-active", selected);
      item.setAttribute("aria-selected", String(selected));
      item.tabIndex = selected ? 0 : -1;
    });
    if (moveFocus) tab.focus();

    image.classList.add("is-changing");
    var next = new Image();
    function apply() {
      if (selection !== screenSelection) return;
      frame.href = data.src;
      image.src = data.src;
      image.alt = data.alt;
      frame.classList.toggle("is-portrait", Boolean(data.portrait));
      image.classList.remove("is-changing");
    }
    next.onload = apply;
    next.onerror = apply;
    next.src = data.src;

    if (tag) tag.textContent = data.tag;
    if (index) index.textContent = String(tabs.indexOf(tab) + 1).padStart(2, "0") + " / " + tabs.length;
    if (heading) heading.textContent = data.title;
    if (description) description.textContent = data.description;
    if (note) note.textContent = data.note;
    if (panel) panel.setAttribute("aria-labelledby", tab.id);
  }

  tabs.forEach(function (tab) {
    tab.addEventListener("click", function () { selectScreen(tab, false); });
    tab.addEventListener("keydown", function (event) {
      var current = tabs.indexOf(tab);
      var target = null;
      if (event.key === "ArrowRight" || event.key === "ArrowDown") target = tabs[(current + 1) % tabs.length];
      if (event.key === "ArrowLeft" || event.key === "ArrowUp") target = tabs[(current - 1 + tabs.length) % tabs.length];
      if (event.key === "Home") target = tabs[0];
      if (event.key === "End") target = tabs[tabs.length - 1];
      if (target) {
        event.preventDefault();
        selectScreen(target, true);
      }
    });
  });

  /* Links remain usable without JavaScript or native dialog support. */
  var viewer = document.querySelector(".viewer");
  if (viewer && viewer.showModal) {
    var fullImage = viewer.querySelector("img");
    var saveImage = viewer.querySelector("a");
    var viewerTitle = viewer.querySelector("strong");
    var counter = viewer.querySelector(".viewer-nav span");
    var collection;
    var position;

    function viewImage(index) {
      position = (index + collection.length) % collection.length;
      var item = collection[position];
      viewerTitle.textContent = item.title;
      fullImage.src = saveImage.href = item.src;
      fullImage.alt = item.alt;
      counter.textContent = (position + 1) + " / " + collection.length;
    }

    function bindViewer(link, items, currentIndex) {
      link.addEventListener("click", function (event) {
        if (event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
        event.preventDefault();
        collection = items;
        viewImage(currentIndex());
        viewer.showModal();
      });
    }
    [".device-stage", ".poster-grid a"].forEach(function (selector) {
      var links = Array.from(document.querySelectorAll(selector));
      var items = links.map(function (link) {
        var alt = link.querySelector("img").alt;
        var figure = link.closest("figure");
        return { src: link.href, alt: alt, title: figure ? figure.querySelector(".eyebrow").textContent : alt };
      });
      links.forEach(function (link, i) { bindViewer(link, items, function () { return i; }); });
    });
    var screenImages = tabs.map(function (tab) { return screens[tab.dataset.screen]; });
    bindViewer(frame, screenImages, function () {
      return tabs.findIndex(function (tab) { return tab.classList.contains("is-active"); });
    });
    viewer.querySelector(".viewer-bar button").onclick = function () { viewer.close(); };
    viewer.querySelector(".viewer-nav button:first-child").onclick = function () { viewImage(position - 1); };
    viewer.querySelector(".viewer-nav button:last-child").onclick = function () { viewImage(position + 1); };
    viewer.addEventListener("click", function (event) {
      if (event.target !== viewer) return;
      var rect = viewer.getBoundingClientRect();
      var outside = event.clientX < rect.left || event.clientX > rect.right ||
        event.clientY < rect.top || event.clientY > rect.bottom;
      if (outside) viewer.close();
    });
    viewer.addEventListener("keydown", function (event) {
      if (event.key === "ArrowLeft") { event.preventDefault(); viewImage(position - 1); }
      if (event.key === "ArrowRight") { event.preventDefault(); viewImage(position + 1); }
    });
  }

  /* 6. Hero Video Autoplay & Toggle */
  function bindPreview(video, button) {
    if (!video || !button) return;
    var visible = false;
    var manuallyPaused = false;
    var manuallyStarted = false;
    var label = video.dataset.label || "演示视频";

    function paint(playing) {
      button.dataset.state = playing ? "playing" : "paused";
      button.setAttribute("aria-pressed", String(playing));
      button.setAttribute("aria-label", (playing ? "暂停" : "播放") + label);
    }
    function play() {
      if (!visible || document.hidden || video.closest(".hero-scene").hidden) return;
      var result = video.play();
      if (result && typeof result.then === "function") result.then(function () { paint(true); }).catch(function () { paint(false); });
      else paint(true);
    }
    function autoplayIfAllowed() {
      if ((canAutoplay() || manuallyStarted) && !manuallyPaused) play();
    }

    paint(false);
    if ("IntersectionObserver" in window) {
      var observer = new IntersectionObserver(function (entries) {
        entries.forEach(function (entry) {
          visible = entry.isIntersecting;
          if (visible) autoplayIfAllowed();
          else video.pause();
        });
      }, { threshold: 0.18 });
      observer.observe(video);
    } else {
      visible = true;
      autoplayIfAllowed();
    }

    button.addEventListener("click", function () {
      if (video.paused) {
        manuallyPaused = false;
        manuallyStarted = true;
        play();
      } else {
        manuallyPaused = true;
        manuallyStarted = false;
        video.pause();
      }
    });
    video.addEventListener("play", function () { paint(true); });
    video.addEventListener("pause", function () { paint(false); });
  }
  bindPreview(heroVideo, document.getElementById("hero-video-toggle"));

  /* 7. Scroll Reveal */
  var revealItems = Array.prototype.slice.call(document.querySelectorAll("[data-reveal]"));
  if (!("IntersectionObserver" in window) || motionPreference.matches) {
    revealItems.forEach(function (item) { item.classList.add("is-visible"); });
  } else {
    var revealObserver = new IntersectionObserver(function (entries, observer) {
      entries.forEach(function (entry) {
        if (entry.isIntersecting) {
          entry.target.classList.add("is-visible");
          observer.unobserve(entry.target);
        }
      });
    }, { threshold: 0.1, rootMargin: "0px 0px -24px 0px" });
    revealItems.forEach(function (item) { revealObserver.observe(item); });
  }
})();
