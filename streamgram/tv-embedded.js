// TV entry point for the bundled StreamGram web app. Keep its auth and settings components.
import { $, api, button, run, shell } from "./shared.js";
import { t } from "./i18n.js";
import { connect } from "./auth.js";
import { personal } from "./personal.js";
import { credentialFields, credentialValues, protectionFields, bindProtection } from "./settings.js";
import { bindSearchLanguageExample } from "./search-language.js";

const command = (action, id) => api("/tv/control", { method: "POST", body: { action, id } });
const complete = c => c.apiIdConfigured && c.apiHashConfigured && c.tmdbConfigured;

export async function embedded() {
  shell();
  $("#main").innerHTML = `<p role="status">${t("Loading…")}</p>`;
  const state = await api("/setup/status");
  if (!state.managementInitialized) return configuration(await api("/tv/bootstrap"), true);
  const session = await api("/admin/session");
  if (!session.authenticated) return login();
  await api("/admin/session", { method: "POST" });
  const config = await api("/setup/admin-status");
  if (!complete(config)) return configuration(config, false);
  const accounts = await api("/tv/control");
  const addon = await api("/embedded/addon");
  const token = addon.manifestUrl && decodeURIComponent(new URL(addon.manifestUrl).pathname.split("/").at(-2));
  const status = token && await api("/telegram-status", { token }).catch(() => null);
  if (status?.isConnected) {
    await personal(token, { embedded: true, manifestUrl: addon.manifestUrl, onDeleted: embedded, onRefresh: embedded });
  } else {
    $("#main").innerHTML = `<section class="card"><h1>${t(token ? "Reconnect Telegram" : accounts.length ? "Account selection required" : "Connect Telegram")}</h1>
      ${token ? button("Reconnect Telegram", "reconnect-tv", "primary") : ""}</section>`;
    if (token) $("#reconnect-tv").onclick = () => connect({ token }, embedded);
  }
  $("#main").insertAdjacentHTML("afterbegin", `<section class="card"><h2>Nuvio TV</h2>
    <div class="actions" id="tv-accounts"></div>
    ${button(accounts.length ? "Add account" : "Connect Telegram", "tv-add", accounts.length ? "" : "primary")}
    <div class="actions">${button("Restart server", "tv-restart")}${button("Stop server", "tv-stop", "danger")}</div></section>`);
  for (const account of accounts) {
    const item = document.createElement("button");
    item.textContent = (account.id === token ? "✓ " : "") + account.label;
    item.disabled = account.id === token;
    item.onclick = () => run(item, async () => {
      await command("select", account.id);
      await embedded();
    });
    $("#tv-accounts").append(item);
  }
  $("#tv-add").onclick = () => connect({}, async id => {
    await command("select", id);
    await embedded();
  });
  for (const action of ["restart", "stop"]) {
    const item = $("#tv-" + action);
    item.onclick = () => run(item, async () => {
      await command(action);
      location.replace("/");
    });
  }
  configuration(config, false);
}

function login() {
  $("#main").innerHTML = `<section class="card login"><h1>${t("Sign in")}</h1>
    <form id="tv-login"><div class="field"><label for="admin-password">${t("Admin password")}</label>
    <input id="admin-password" type="password" autocomplete="current-password" required></div>
    <button class="primary">${t("Continue")}</button></form></section>`;
  $("#tv-login").onsubmit = event => {
    event.preventDefault();
    run($("#tv-login button"), async () => {
      await api("/admin/login", { method: "POST", body: { password: $("#admin-password").value } });
      await embedded();
    });
  };
}

function configuration(config, first) {
  const setup = first || !complete(config);
  const fields = setup ? { ...config, credentialVisibility: {
    apiId: !config.apiIdConfigured, apiHash: !config.apiHashConfigured, tmdbBearerToken: !config.tmdbConfigured,
  }} : config;
  const credentials = first && complete(config) ? "" : credentialFields(fields, { embedded: true });
  const form = `<form id="tv-config">${credentials}${protectionFields(config, first)}
    <button class="primary">${t(setup ? "Save & start server" : "Save changes")}</button></form>`;
  if (setup) $("#main").innerHTML = `<section class="card"><h1>StreamGram TV</h1>${form}</section>`;
  else $("#main").insertAdjacentHTML("beforeend", `<section class="card"><details><summary>${t("Configuration")}</summary>${form}</details></section>`);
  // Playback is local to this TV, even when the form is opened from another device.
  $("#public-url")?.closest(".field").remove();
  if (setup) {
    $("#telegram-secret-help")?.remove();
    $("#tmdb-secret-help")?.remove();
  }
  if (credentials) bindSearchLanguageExample("default-language");
  bindProtection(config.adminPasswordConfigured);
  $("#tv-config").onsubmit = event => {
    event.preventDefault();
    run($("#tv-config button"), async () => {
      const body = { ...credentialValues(), adminProtection: $("#protection").checked };
      if ($("#admin-password").value) body.adminPassword = $("#admin-password").value;
      await api(first ? "/setup/initialize" : "/setup/config", { method: "POST", body });
      await embedded();
    });
  };
}
