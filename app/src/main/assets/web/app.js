const REGIONS = [
  { code: "GB", name: "بریتانیا", flag: "🇬🇧" },
  { code: "DE", name: "آلمان", flag: "🇩🇪" },
  { code: "NL", name: "هلند", flag: "🇳🇱" }
];

let state = {
  connected: false,
  selectedId: "gb-1",
  regionCode: "GB",
  regionName: "بریتانیا",
  latencyMs: -1,
  message: "آماده اتصال با Arash vpn",
  profiles: [
    { id: "gb-1", name: "Arash Node GB #1", regionCode: "GB", regionName: "بریتانیا", protocol: "tcp", host: "188.114.96.1", port: 443 }
  ]
};

let arrowAnim = null;

const connBadge = document.getElementById("connBadge");
const connStatusText = document.getElementById("connStatusText");
const pingDisplay = document.getElementById("pingDisplay");
const regionChips = document.getElementById("regionChips");
const endpointMeta = document.getElementById("endpointMeta");
const arrowGroup = document.getElementById("arrowGroup");
const actionBanner = document.getElementById("actionBanner");
const connectBtn = document.getElementById("connectBtn");
const pingBtn = document.getElementById("pingBtn");
const disconnectBtn = document.getElementById("disconnectBtn");

function getProfileForActiveRegion() {
  return (
    state.profiles.find((p) => p.regionCode === state.regionCode) ||
    state.profiles.find((p) => p.id === state.selectedId) ||
    state.profiles[0]
  );
}

function renderRegions() {
  regionChips.innerHTML = "";
  REGIONS.forEach((r) => {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = `chip ${r.code === state.regionCode ? "active" : ""}`;
    btn.textContent = `${r.flag} ${r.name}`;
    btn.addEventListener("click", () => {
      state.regionCode = r.code;
      state.regionName = r.name;
      const p = getProfileForActiveRegion();
      if (p) state.selectedId = p.id;
      renderRegions();
      syncMeta();
      if (window.ArashVpnBridge && typeof window.ArashVpnBridge.selectRegion === "function") {
        window.ArashVpnBridge.selectRegion(r.code, r.name);
      }
    });
    regionChips.appendChild(btn);
  });
}

function syncMeta() {
  const p = getProfileForActiveRegion();
  if (p) {
    endpointMeta.textContent = `لوکیشن انتخاب‌شده: ${state.regionName} (${p.host}:${p.port})`;
  } else {
    endpointMeta.textContent = `لوکیشن انتخاب‌شده: ${state.regionName}`;
  }
}

function animateArrowToTarget(active) {
  cancelAnimationFrame(arrowAnim);
  if (!active) {
    arrowGroup.setAttribute("transform", "translate(0, 0)");
    return;
  }
  const start = performance.now();
  const duration = 650;
  function step(now) {
    const t = Math.min(1, (now - start) / duration);
    const dx = t * 300;
    arrowGroup.setAttribute("transform", `translate(${dx.toFixed(1)}, 0)`);
    if (t < 1) {
      arrowAnim = requestAnimationFrame(step);
    }
  }
  arrowAnim = requestAnimationFrame(step);
}

function applyUiState() {
  renderRegions();
  syncMeta();

  if (state.connected) {
    connBadge.classList.add("connected");
    connStatusText.textContent = "متصل";
    disconnectBtn.disabled = false;
    connectBtn.disabled = true;
    actionBanner.classList.add("ok");
    animateArrowToTarget(true);
  } else {
    connBadge.classList.remove("connected");
    connStatusText.textContent = "قطع شده";
    disconnectBtn.disabled = true;
    connectBtn.disabled = false;
    actionBanner.classList.remove("ok");
    animateArrowToTarget(false);
  }

  actionBanner.textContent = state.message || "آماده اتصال با Arash vpn";
  pingDisplay.textContent = state.latencyMs >= 0 ? `پینگ: ${state.latencyMs} ms` : "پینگ: -- ms";
}

window.onArashVpnState = function (payload) {
  if (!payload) return;
  state.connected = Boolean(payload.connected);
  state.selectedId = payload.selectedId || state.selectedId;
  state.regionCode = payload.regionCode || state.regionCode;
  state.regionName = payload.regionName || state.regionName;
  state.latencyMs = typeof payload.latencyMs === "number" ? payload.latencyMs : -1;
  state.message = payload.message || state.message;
  if (Array.isArray(payload.profiles) && payload.profiles.length > 0) {
    state.profiles = payload.profiles;
  }
  applyUiState();
};

connectBtn.addEventListener("click", () => {
  const p = getProfileForActiveRegion();
  if (window.ArashVpnBridge && typeof window.ArashVpnBridge.connect === "function") {
    window.ArashVpnBridge.connect(p ? p.id : "", state.regionCode, state.regionName);
  } else {
    state.connected = true;
    state.message = `متصل به ${state.regionName}`;
    applyUiState();
  }
});

pingBtn.addEventListener("click", () => {
  pingDisplay.textContent = "در حال تست...";
  if (window.ArashVpnBridge && typeof window.ArashVpnBridge.checkLatency === "function") {
    window.ArashVpnBridge.checkLatency(state.regionCode);
  }
});

disconnectBtn.addEventListener("click", () => {
  if (window.ArashVpnBridge && typeof window.ArashVpnBridge.disconnect === "function") {
    window.ArashVpnBridge.disconnect();
  } else {
    state.connected = false;
    state.message = "قطع شد";
    applyUiState();
  }
});

applyUiState();
if (window.ArashVpnBridge && typeof window.ArashVpnBridge.getInitialState === "function") {
  window.ArashVpnBridge.getInitialState();
}
