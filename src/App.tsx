import React, { useEffect, useState } from "react";
import { Capacitor, registerPlugin } from "@capacitor/core";

type XrayState = { state: "UP" | "DOWN" | "STARTING"; error?: string };
type XrayPluginType = {
  connect(o: { config: string }): Promise<XrayState>;
  disconnect(): Promise<XrayState>;
  status(): Promise<XrayState>;
};
const Xray = registerPlugin<XrayPluginType>("Xray");

const DEFAULT_NODE = "vless://43948542-5c01-4fc3-bf42-e339e9ca3fbe@2.27.27.33:443?encryption=none&security=reality&sni=pimg.mycdn.me&fp=random&pbk=B4NK8UZflXK2SI7P6wvCbfSw0wspQRO0ElZM30gc_1E&type=xhttp&host=pimg.mycdn.me&path=%2F&mode=auto#RU-XHTTP-free-node";

function buildXrayConfig(raw: string): string {
  const url = new URL(raw.trim());
  if (url.protocol !== "vless:") throw new Error("Нужна ссылка vless://");
  const uuid = decodeURIComponent(url.username);
  const server = url.hostname;
  const serverPort = Number(url.port || "443");
  const p = url.searchParams;
  const security = (p.get("security") || "").toLowerCase();
  const publicKey = p.get("pbk") || p.get("publicKey") || "";
  const shortId = p.get("sid") || p.get("shortId") || "";
  const serverName = p.get("sni") || p.get("serverName") || server;
  const fingerprint = p.get("fp") || "chrome";
  const network = (p.get("type") || "tcp").toLowerCase();

  if (!uuid || !server || !Number.isInteger(serverPort) || serverPort < 1 || serverPort > 65535) {
    throw new Error("В ссылке не хватает UUID, адреса или корректного порта.");
  }
  if (security !== "reality" || !publicKey) {
    throw new Error("Нужна VLESS Reality-ссылка с публичным ключом pbk.");
  }

  const user: Record<string, string> = { id: uuid, encryption: "none" };
  const flow = p.get("flow");
  if (flow && network !== "xhttp") user.flow = flow;

  const stream: Record<string, unknown> = {
    network: network === "tcp" ? "raw" : network,
    security: "reality",
    realitySettings: {
      serverName,
      fingerprint,
      publicKey,
      shortId,
      spiderX: p.get("spx") || "/"
    }
  };

  if (network === "xhttp") {
    stream.xhttpSettings = {
      path: p.get("path") || "/",
      host: p.get("host") || serverName,
      mode: p.get("mode") || "auto"
    };
  } else if (network === "ws") {
    stream.wsSettings = {
      path: p.get("path") || "/",
      headers: { Host: p.get("host") || serverName }
    };
  } else if (network === "grpc") {
    stream.grpcSettings = {
      serviceName: p.get("serviceName") || p.get("service_name") || "",
      multiMode: p.get("mode") === "multi"
    };
  } else if (network !== "tcp" && network !== "raw") {
    throw new Error("Поддерживаются XHTTP, TCP, WS и gRPC.");
  }

  const config = {
    log: { loglevel: "warning" },
    dns: {
      queryStrategy: "UseIPv4",
      servers: [
        { address: "https://1.1.1.1/dns-query", tag: "remote-doh", queryStrategy: "UseIPv4" }
      ]
    },
    inbounds: [{
      tag: "tun-in",
      port: 0,
      protocol: "tun",
      settings: {
        name: "tun0",
        mtu: 1400,
        gateway: ["172.19.0.1/30", "fdfe:dcba:9876::1/126"],
      }
    }],
    outbounds: [
      {
        tag: "dns-out",
        protocol: "dns",
        settings: {
          rules: [{ action: "hijack" }]
        }
      },
      {
        tag: "proxy",
        protocol: "vless",
        settings: { address: server, port: serverPort, id: uuid, encryption: "none", ...(user.flow ? { flow: user.flow } : {}) },
        streamSettings: stream
      },
      { tag: "direct", protocol: "freedom", settings: {} },
      { tag: "block", protocol: "blackhole", settings: {} }
    ],
    routing: {
      domainStrategy: "AsIs",
      rules: [
        { type: "field", inboundTag: ["tun-in"], port: "53", outboundTag: "dns-out" },
        { type: "field", inboundTag: ["remote-doh"], outboundTag: "proxy" },
        { type: "field", inboundTag: ["tun-in"], outboundTag: "proxy" }
      ]
    }
  };
  return JSON.stringify(config);
}

async function checkIp(): Promise<string> {
  const response = await fetch("https://api.ipify.org?format=json", { cache: "no-store" });
  if (!response.ok) throw new Error("HTTP " + response.status);
  const data = await response.json();
  if (typeof data.ip !== "string") throw new Error("IP не получен");
  return data.ip;
}

export default function App() {
  const [link, setLink] = useState(DEFAULT_NODE);
  const [state, setState] = useState<"UP" | "DOWN" | "STARTING">("DOWN");
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState("Бесплатный тестовый узел для России. Доступность зависит от сети МТС.");
  const [ip, setIp] = useState("—");

  useEffect(() => {
    if (!Capacitor.isNativePlatform()) return;
    let active = true;
    const poll = async () => {
      try {
        const status = await Xray.status();
        if (!active) return;
        setState(status.state);
        if (status.error) setMessage(status.error);
        if (status.state === "UP") {
          try {
            const value = await checkIp();
            if (active) { setIp(value); setMessage("Xray работает. Внешний IP: " + value); }
          } catch {
            if (active) setMessage("Xray запущен, но проверка внешнего IP не прошла. Это ещё не подтверждает доступ к сайтам.");
          }
        }
      } catch { /* service may not be ready yet */ }
    };
    poll();
    const timer = window.setInterval(poll, 4000);
    return () => { active = false; window.clearInterval(timer); };
  }, []);

  async function connect() {
    if (!Capacitor.isNativePlatform()) {
      setMessage("Установи Android APK — в браузере VPN-туннель недоступен.");
      return;
    }
    setBusy(true);
    setState("STARTING");
    setIp("—");
    setMessage("Проверяем ссылку и запускаем Xray…");
    try {
      const config = buildXrayConfig(link);
      const result = await Xray.connect({ config });
      setState(result.state);
      setMessage("Запрос на запуск отправлен. Проверяем состояние движка…");
    } catch (error) {
      setState("DOWN");
      setMessage(error instanceof Error ? error.message : "Ошибка подключения");
    } finally {
      setBusy(false);
    }
  }

  async function disconnect() {
    setBusy(true);
    try {
      await Xray.disconnect();
      setState("DOWN");
      setIp("—");
      setMessage("VPN отключён.");
    } catch (error) {
      setMessage(error instanceof Error ? error.message : "Не удалось отключить VPN");
    } finally {
      setBusy(false);
    }
  }

  return <main>
    <header><div className="logo">F</div><div><b>FreeVPN <i>Hub</i></b><small>XRAY CORE · ANDROID</small></div><span className="beta">BETA</span></header>
    <section className="hero"><small>● PRIVATE CONNECTION</small><h1>Твой интернет.<br/><i>Твои правила.</i></h1><p>VLESS Reality · XHTTP · TCP</p></section>
    <section className="panel">
      <label>СОСТОЯНИЕ ПОДКЛЮЧЕНИЯ</label>
      <h2 className={state === "UP" ? "up" : ""}><span/> {state === "UP" ? "Движок Xray запущен" : state === "STARTING" ? "Подключение…" : "Не подключено"}</h2>
      <hr/>
      <div className="provider"><b>Бесплатный узел · Россия</b><small>Источник: VPNKeys · автоматические проверки сторонним сервисом</small></div>
      <textarea value={link} onChange={e => setLink(e.target.value)} placeholder="Вставь VLESS Reality-ссылку…"/>
      <a href="https://vpnkeys.me/?lang=ru" target="_blank" rel="noreferrer">Найти свежие бесплатные узлы ↗</a>
      <button disabled={busy || state === "UP"} onClick={connect}>{busy ? "Подожди…" : "Подключить VPN"}</button>
      <button className="secondary" disabled={busy || state !== "UP"} onClick={disconnect}>Отключить VPN</button>
      <p className="message">{message}</p>
      <div className="diagnostics"><div><label>ВНЕШНИЙ IP</label><b>{ip}</b></div><div><label>ТРАНСПОРТ</label><b>REALITY / XHTTP</b></div></div>
      <p className="warning">ⓘ Бесплатные узлы принадлежат неизвестным операторам. Не используй их для банков, паролей и важных аккаунтов. Работоспособность из сети МТС в Набережных Челнах нужно подтвердить на твоей SIM-карте.</p>
    </section>
    <footer>FREEVPN HUB · POWERED BY XRAY-CORE</footer>
  </main>;
}
