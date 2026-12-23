import React,{useEffect,useState} from "react";
import {Capacitor,registerPlugin} from "@capacitor/core";
type WGResult={state:"UP"|"DOWN";latestHandshake?:number;rxBytes?:number;txBytes?:number};
type WGPlugin={connect(o:{config:string}):Promise<WGResult>;disconnect():Promise<WGResult>;status():Promise<WGResult>};
const WG=registerPlugin<WGPlugin>("WireGuard");
type SBPlugin={connect(o:{config:string}):Promise<{state:string}>;disconnect():Promise<{state:string}>;status():Promise<{state:string;error?:string}>};
const SB=registerPlugin<SBPlugin>("SingBox");
function buildRealityConfig(raw:string){
 const url=new URL(raw.trim());
 if(url.protocol!=="vless:") throw new Error("Нужна ссылка vless://");
 const uuid=decodeURIComponent(url.username);
 const host=url.hostname;
 const port=Number(url.port||"443");
 const p=url.searchParams;
 const security=(p.get("security")||"").toLowerCase();
 const publicKey=p.get("pbk")||p.get("publicKey")||"";
 const shortId=p.get("sid")||"";
 const serverName=p.get("sni")||p.get("serverName")||host;
 const fingerprint=p.get("fp")||"chrome";
 if(!uuid||!host||!Number.isFinite(port)||port<1||port>65535) throw new Error("В ссылке не хватает UUID, адреса или порта.");
 if(security!=="reality"||!publicKey) throw new Error("Нужна VLESS Reality-ссылка с параметром pbk.");
 const outbound:any={type:"vless",tag:"proxy",server:host,server_port:port,uuid, tls:{enabled:true,server_name:serverName,utls:{enabled:true,fingerprint},reality:{enabled:true,public_key:publicKey,short_id:shortId}}};
 const flow=p.get("flow"); if(flow) outbound.flow=flow;
 const transport=(p.get("type")||"tcp").toLowerCase();
 if(transport==="ws") outbound.transport={type:"ws",path:p.get("path")||"/",headers:p.get("host")?{Host:p.get("host")} : {}};
 else if(transport==="grpc") outbound.transport={type:"grpc",service_name:p.get("serviceName")||p.get("service_name")||""};
 else if(transport!=="tcp") throw new Error("Пока поддерживаются Reality TCP, WS и gRPC.");
 return {log:{level:"warn"},dns:{servers:[{type:"https",tag:"remote-dns",server:"1.1.1.1",server_port:443,path:"/dns-query",detour:"proxy"}],final:"remote-dns",strategy:"prefer_ipv4"},inbounds:[{type:"tun",tag:"tun-in",interface_name:"tun0",address:["172.19.0.1/30","fdfe:dcba:9876::1/126"],mtu:1400,auto_route:true,strict_route:true,stack:"mixed"}],outbounds:[outbound,{type:"direct",tag:"direct"}],route:{auto_detect_interface:true,final:"proxy"}};
}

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
 // Keep VPNBook keys, peer, endpoint, DNS and AllowedIPs intact.
 // Clamp an explicitly oversized MTU; GoBackend's fallback is already 1280.
 let config=raw.trim();
 const interfaceMatch=config.match(/\[Interface\]([\s\S]*?)(?=\n\s*\[Peer\]|\s*$)/i);
 const currentMtu=interfaceMatch?.[1].match(/^\s*MTU\s*=\s*(\d+)\s*$/im);
 if(currentMtu){
   const mtu=Number(currentMtu[1]);
   if(mtu>1280) config=config.replace(/^\s*MTU\s*=\s*\d+\s*$/im,"MTU = 1280");
 } else {
   config=config.replace(/(\[Interface\][^\[]*)/i,"$1MTU = 1280\n");
 }
 return {config,addedDns:false,hasFullRoute:true,addedRoute:false};
}
function formatBytes(v?:number){const n=v??0;if(n<1024)return n+" B";if(n<1048576)return (n/1024).toFixed(1)+" KB";return (n/1048576).toFixed(2)+" MB";}
export default function App(){
 const [cfg,setCfg]=useState("");const [state,setState]=useState<"UP"|"DOWN"|"CONNECTING">("DOWN");const [busy,setBusy]=useState(false);
 const [msg,setMsg]=useState("Импортируй конфигурацию WireGuard из VPNBook.");const [ipValue,setIpValue]=useState("—");const [stats,setStats]=useState<WGResult|null>(null);
 const [routeWarning,setRouteWarning]=useState("");const [dnsNote,setDnsNote]=useState("");const [routeNote,setRouteNote]=useState("");
 const [vless,setVless]=useState("");const [sbBusy,setSbBusy]=useState(false);const [sbState,setSbState]=useState<"UP"|"DOWN"|"STARTING">("DOWN");const [sbMsg,setSbMsg]=useState("Вставь VLESS Reality-ссылку от сервера.");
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
  const p=prepareConfig(cfg);setRouteWarning("");setDnsNote("");setRouteNote("");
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
 async function connectReality(){
  if(!Capacitor.isNativePlatform()){setSbMsg("Подключение доступно только в Android APK.");return;}
  setSbBusy(true);setSbMsg("Проверяем VLESS Reality-конфигурацию…");
  try{
   const config=buildRealityConfig(vless);
   await SB.connect({config:JSON.stringify(config)});
   setSbState("STARTING");setSbMsg("Движок sing-box запускается. Проверяю состояние…");
   let status=await SB.status();
   for(let i=0;i<8&&status.state!=="UP"&&!status.error;i++){await new Promise(resolve=>setTimeout(resolve,1000));status=await SB.status();}
   setSbState(status.state==="UP"?"UP":"DOWN");
   if(status.state==="UP"){
    try{const externalIp=await ip();setIpValue(externalIp);setSbMsg("sing-box активен. Внешний IP: "+externalIp);}
    catch{setSbMsg("sing-box активен, но проверка внешнего IP не прошла. Туннель ещё нужно проверить по фактической загрузке сайтов.");}
   }else setSbMsg(status.error||"Сервис не подтвердил запуск VPN-туннеля.");
  }catch(e){setSbState("DOWN");setSbMsg(e instanceof Error?e.message:"Ошибка запуска sing-box");}
  finally{setSbBusy(false);}
 }
 async function disconnectReality(){
  setSbBusy(true);try{await SB.disconnect();setSbState("DOWN");setSbMsg("sing-box отключён.");}
  catch(e){setSbMsg(e instanceof Error?e.message:"Не удалось отключить sing-box");}
  finally{setSbBusy(false);}
 }
 const hs=stats?.latestHandshake??0;const hsText=hs>0?Math.max(0,Math.floor((Date.now()-hs)/1000))+" сек. назад":"не получен";
 return <main><header><div className="logo">F</div><div><b>FreeVPN <i>Hub</i></b><small>PERSONAL NETWORK CLIENT</small></div><span className="beta">BETA</span></header><section className="hero"><small>● PRIVATE CONNECTION</small><h1>Твой интернет.<br/><i>Твои правила.</i></h1><p>Личный Android-клиент WireGuard</p></section><section className="panel"><label>СОСТОЯНИЕ ПОДКЛЮЧЕНИЯ</label><h2 className={state==="UP"?"up":""}><span/> {state==="UP"?"Интерфейс VPN активен":state==="CONNECTING"?"Подключение…":"Не подключено"}</h2><hr/><div className="provider"><b>VPNBook WireGuard</b><small>Сторонний бесплатный провайдер</small></div><textarea value={cfg} onChange={e=>setCfg(e.target.value)} placeholder={"Вставь сюда полный WireGuard .conf\n\n[Interface]\nPrivateKey = …\nAddress = …\n\n[Peer]\nPublicKey = …\nEndpoint = …"}/><a href="https://www.vpnbook.com/freevpn/wireguard-vpn" target="_blank" rel="noreferrer">Открыть генератор VPNBook ↗</a><button disabled={busy} onClick={state==="UP"?disconnect:connect}>{busy?"Подожди…":state==="UP"?"Отключить VPN":"Подключить VPN"}</button><button className="secondary" disabled={busy||state!=="UP"} onClick={checkConnection}>Проверить связь и IP</button><p className="message">{msg}</p>{routeWarning&&<p className="warning">⚠ {routeWarning}</p>}{routeNote&&<p className="warning">{routeNote}</p>}{dnsNote&&<p className="warning">{dnsNote}</p>}<div className="diagnostics"><div><label>HANDSHAKE</label><b>{hsText}</b></div><div><label>ПОЛУЧЕНО / ОТПРАВЛЕНО</label><b>{formatBytes(stats?.rxBytes)} / {formatBytes(stats?.txBytes)}</b></div></div><p className="warning">ⓘ Бесплатные VPN-серверы принадлежат сторонним операторам. Не используй их для банковских операций и других чувствительных данных.</p><div className="singbox-panel">
 <label>НОВЫЙ ДВИЖОК · SING-BOX</label>
 <h2 className={sbState==="UP"?"up":""}><span/> {sbState==="UP"?"Sing-box активен":sbState==="STARTING"?"Запуск sing-box…":"Sing-box отключён"}</h2>
 <p>VLESS Reality — основной режим для сетей с DPI-фильтрацией. Нужна ссылка от рабочего сервера.</p>
 <textarea value={vless} onChange={e=>setVless(e.target.value)} placeholder="vless://UUID@server:443?security=reality&pbk=…&sid=…&sni=…&fp=chrome&type=tcp#Server"/>
 <button disabled={sbBusy} onClick={sbState==="UP"?disconnectReality:connectReality}>{sbBusy?"Подожди…":sbState==="UP"?"Отключить sing-box":"Подключить через Reality"}</button>
 <p className="message">{sbMsg}</p>
 <p className="warning">Используй только доверенные конфигурации. Владелец публичного узла может видеть метаданные соединений.</p>
 </div></section><section className="metrics"><div><label>ТВОЙ IP</label><b>{ipValue}</b></div><div><label>ПРОТОКОЛ</label><b>WireGuard</b></div></section><footer>FREEVPN HUB · ANDROID</footer></main>;
}
