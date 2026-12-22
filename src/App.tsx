import React,{useEffect,useState} from "react";
import {Capacitor,registerPlugin} from "@capacitor/core";
type WGResult={state:"UP"|"DOWN";latestHandshake?:number;rxBytes?:number;txBytes?:number};
type WGPlugin={connect(o:{config:string}):Promise<WGResult>;disconnect():Promise<WGResult>;status():Promise<WGResult>};
const WG=registerPlugin<WGPlugin>("WireGuard");
function withTimeout<T>(promise:Promise<T>,ms:number,message:string):Promise<T>{
 return new Promise<T>((resolve,reject)=>{const timer=setTimeout(()=>reject(new Error(message)),ms);promise.then(v=>{clearTimeout(timer);resolve(v);},e=>{clearTimeout(timer);reject(e);});});
}
async function ip():Promise<string>{
 let last:unknown;
 for(const url of ["https://api.ipify.org?format=json","https://api64.ipify.org?format=json"]){
  try{const c=new AbortController();const t=setTimeout(()=>c.abort(),5000);try{const r=await fetch(url,{cache:"no-store",signal:c.signal});if(!r.ok)throw new Error("HTTP "+r.status);const d=await r.json();if(typeof d.ip==="string"&&d.ip.trim())return d.ip.trim();throw new Error("Некорректный ответ IP-сервиса");}finally{clearTimeout(t);}}
  catch(e){last=e;}
 }
 throw last instanceof Error?last:new Error("Сервисы проверки IP недоступны");
}
function prepareConfig(raw:string){
 let config=raw.trim();
 const match=config.match(/\[Interface\]([\s\S]*?)(?=\n\s*\[Peer\]|\s*$)/i);
 const hasDns=/^\s*DNS\s*=/im.test(match?.[1]??"");
 if(!hasDns)config=config.replace(/(\[Interface\][^\[]*)/i,"$1DNS = 1.1.1.1, 1.0.0.1\n");
 const interfaceHasIpv6=/^\s*Address\s*=.*:/im.test(match?.[1]??"");
 const peerBlocks=config.split(/\[Peer\]/i).slice(1);
 const allowed=peerBlocks.flatMap(b=>[...b.matchAll(/^\s*AllowedIPs\s*=\s*(.+)$/gim)].map(m=>m[1]));
 const hasIpv4=allowed.some(v=>v.split(",").some(x=>x.trim()==="0.0.0.0/0"));
 const hasIpv6=allowed.some(v=>v.split(",").some(x=>x.trim()==="::/0"));
 const routeValue=interfaceHasIpv6?"0.0.0.0/0, ::/0":"0.0.0.0/0";
 const addedRoute=!hasIpv4||(interfaceHasIpv6&&!hasIpv6);
 if(addedRoute){
  config=config.replace(/\[Peer\]([\s\S]*?)(?=\n\s*\[Peer\]|\s*$)/i,(whole,block:string)=>{
   if(/^\s*AllowedIPs\s*=/im.test(block))return "[Peer]"+block.replace(/^\s*AllowedIPs\s*=.*$/im,"AllowedIPs = "+routeValue);
   return "[Peer]"+block+"\nAllowedIPs = "+routeValue+"\n";
  });
 }
 return {config,addedDns:!hasDns,hasFullRoute:true,addedRoute};
}
function formatBytes(v?:number){const n=v??0;if(n<1024)return n+" B";if(n<1048576)return (n/1024).toFixed(1)+" KB";return (n/1048576).toFixed(2)+" MB";}
export default function App(){
 const [cfg,setCfg]=useState("");const [state,setState]=useState<"UP"|"DOWN"|"CONNECTING">("DOWN");const [busy,setBusy]=useState(false);
 const [msg,setMsg]=useState("Импортируй конфигурацию WireGuard из VPNBook.");const [ipValue,setIpValue]=useState("—");const [stats,setStats]=useState<WGResult|null>(null);
 const [routeWarning,setRouteWarning]=useState("");const [dnsNote,setDnsNote]=useState("");const [routeNote,setRouteNote]=useState("");
 useEffect(()=>{if(Capacitor.isNativePlatform())WG.status().then(x=>{setState(x.state);setStats(x);}).catch(()=>setState("DOWN"));},[]);
 function updateStats(v:WGResult){setStats(v);setState(v.state);}
 async function checkConnection(){
  if(!Capacitor.isNativePlatform()){setMsg("Проверка доступна только в Android-приложении.");return;}
  setBusy(true);setMsg("Проверяем связь с VPN-сервером…");
  try{
   const current=await withTimeout(WG.status(),8000,"Не удалось получить состояние WireGuard.");updateStats(current);
   if(current.state!=="UP"){setMsg("VPN-туннель не активен. Подключись заново.");return;}
   try{
    const externalIp=await ip();const after=await withTimeout(WG.status(),8000,"Не удалось прочитать статистику.");updateStats(after);setIpValue(externalIp);
    const hs=after.latestHandshake??0;
    if(hs>0&&Date.now()-hs<120000)setMsg("Связь с VPN-сервером подтверждена. Внешний IP: "+externalIp);
    else setMsg("IP-сервис ответил ("+externalIp+"), но свежий WireGuard handshake не подтверждён. Проверь конфиг и сервер.");
   }catch{
    const after=await WG.status().catch(()=>current);updateStats(after);const hs=after.latestHandshake??0;
    if(hs>0&&Date.now()-hs<120000)setMsg("VPN-сервер отвечает, но сервисы проверки IP недоступны. Проверь открытие сайтов.");
    else setMsg("Android поднял VPN-интерфейс, но ответа от VPN-сервера нет. Возможные причины: истёкший конфиг, выключенный сервер или неверный Endpoint.");
   }
  }catch(e){setMsg(e instanceof Error?e.message:"Ошибка проверки соединения");}
  finally{setBusy(false);}
 }
 async function connect(){
  if(!Capacitor.isNativePlatform()){setMsg("Установи Android APK — в браузере VPN-туннель недоступен.");return;}
  if(!cfg.includes("[Interface]")||!cfg.includes("[Peer]")){setMsg("Вставь полный .conf: нужны секции [Interface] и [Peer].");return;}
  const p=prepareConfig(cfg);setRouteWarning(p.hasFullRoute?"":"Не удалось настроить полный маршрут через VPN.");
  setDnsNote(p.addedDns?"DNS отсутствовал — добавлен резервный DNS 1.1.1.1 / 1.0.0.1.":"");
  setRouteNote(p.addedRoute?"В конфиге не было полного маршрута — добавлен маршрут всего интернет-трафика через VPN.":"");
  setBusy(true);setState("CONNECTING");setMsg("Запускаем WireGuard…");setIpValue("—");setStats(null);
  try{
   const r=await withTimeout(WG.connect({config:p.config}),30000,"WireGuard не ответил за 30 секунд. Проверь разрешение VPN и конфигурацию.");updateStats(r);
   if(r.state!=="UP"){setMsg("WireGuard не смог поднять туннель. Проверь конфигурацию.");return;}
   setMsg("VPN-интерфейс запущен. Проверяем реальную связь с сервером…");
   await new Promise(resolve=>setTimeout(resolve,1500));await checkConnection();
  }catch(e){
   try{const actual=await WG.status();updateStats(actual);if(actual.state==="UP")setMsg("VPN-интерфейс запущен, но требуется проверить handshake и передачу данных.");else{setState("DOWN");setMsg(e instanceof Error?e.message:"Ошибка подключения");}}
   catch{setState("DOWN");setMsg(e instanceof Error?e.message:"Ошибка подключения");}
  }finally{setBusy(false);}
 }
 async function disconnect(){
  setBusy(true);try{await withTimeout(WG.disconnect(),10000,"WireGuard не ответил на отключение.");setState("DOWN");setIpValue("—");setStats(null);setMsg("VPN отключён.");}
  catch(e){setMsg(e instanceof Error?e.message:"Не удалось отключить VPN");}finally{setBusy(false);}
 }
 const hs=stats?.latestHandshake??0;const hsText=hs>0?Math.max(0,Math.floor((Date.now()-hs)/1000))+" сек. назад":"не получен";
 return <main><header><div className="logo">F</div><div><b>FreeVPN <i>Hub</i></b><small>PERSONAL NETWORK CLIENT</small></div><span className="beta">BETA</span></header><section className="hero"><small>● PRIVATE CONNECTION</small><h1>Твой интернет.<br/><i>Твои правила.</i></h1><p>Личный Android-клиент WireGuard</p></section><section className="panel"><label>СОСТОЯНИЕ ПОДКЛЮЧЕНИЯ</label><h2 className={state==="UP"?"up":""}><span/> {state==="UP"?"Интерфейс VPN активен":state==="CONNECTING"?"Подключение…":"Не подключено"}</h2><hr/><div className="provider"><b>VPNBook WireGuard</b><small>Сторонний бесплатный провайдер</small></div><textarea value={cfg} onChange={e=>setCfg(e.target.value)} placeholder={"Вставь сюда полный WireGuard .conf\n\n[Interface]\nPrivateKey = …\nAddress = …\n\n[Peer]\nPublicKey = …\nEndpoint = …"}/><a href="https://www.vpnbook.com/freevpn/wireguard-vpn" target="_blank" rel="noreferrer">Открыть генератор VPNBook ↗</a><button disabled={busy} onClick={state==="UP"?disconnect:connect}>{busy?"Подожди…":state==="UP"?"Отключить VPN":"Подключить VPN"}</button><button className="secondary" disabled={busy||state!=="UP"} onClick={checkConnection}>Проверить связь и IP</button><p className="message">{msg}</p>{routeWarning&&<p className="warning">⚠ {routeWarning}</p>}{routeNote&&<p className="warning">{routeNote}</p>}{dnsNote&&<p className="warning">{dnsNote}</p>}<div className="diagnostics"><div><label>HANDSHAKE</label><b>{hsText}</b></div><div><label>ПОЛУЧЕНО / ОТПРАВЛЕНО</label><b>{formatBytes(stats?.rxBytes)} / {formatBytes(stats?.txBytes)}</b></div></div><p className="warning">ⓘ Бесплатные VPN-серверы принадлежат сторонним операторам. Не используй их для банковских операций и других чувствительных данных.</p></section><section className="metrics"><div><label>ТВОЙ IP</label><b>{ipValue}</b></div><div><label>ПРОТОКОЛ</label><b>WireGuard</b></div></section><footer>FREEVPN HUB · ANDROID</footer></main>;
}
