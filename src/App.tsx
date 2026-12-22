import React,{useEffect,useState} from "react";
import {Capacitor,registerPlugin} from "@capacitor/core";

type WGResult={state:"UP"|"DOWN";latestHandshake?:number;rxBytes?:number;txBytes?:number};
type WGPlugin={connect(o:{config:string}):Promise<WGResult>;disconnect():Promise<WGResult>;status():Promise<WGResult>};
const WG=registerPlugin<WGPlugin>("WireGuard");

// Проверка IP не должна блокировать запуск VPN, если сторонний сервис недоступен.
async function ip(timeoutMs=5000){
 const controller=new AbortController();
 const timer=setTimeout(()=>controller.abort(),timeoutMs);
 try{
  const r=await fetch("https://api.ipify.org?format=json",{cache:"no-store",signal:controller.signal});
  if(!r.ok)throw Error("Сервис проверки IP временно недоступен");
  return (await r.json()).ip as string;
 }finally{clearTimeout(timer);}
}
function timeout<T>(promise:Promise<T>,ms:number,message:string):Promise<T>{
 return Promise.race([promise,new Promise<T>((_,reject)=>setTimeout(()=>reject(new Error(message)),ms))]);
}

export default function App(){
 const [cfg,setCfg]=useState("");
 const [state,setState]=useState<"UP"|"DOWN"|"CONNECTING">("DOWN");
 const [busy,setBusy]=useState(false);
 const [msg,setMsg]=useState("Импортируй конфигурацию WireGuard из VPNBook.");
 const [ipValue,setIpValue]=useState("—");

 useEffect(()=>{
  if(Capacitor.isNativePlatform())WG.status().then(x=>setState(x.state)).catch(()=>setState("DOWN"));
 },[]);

 async function connect(){
  if(!Capacitor.isNativePlatform()){setMsg("Установи Android APK — в браузере VPN-туннель недоступен.");return;}
  if(!cfg.includes("[Interface]")||!cfg.includes("[Peer]")){setMsg("Вставь полный .conf: нужны секции [Interface] и [Peer].");return;}
  setBusy(true);setState("CONNECTING");setMsg("Запускаем WireGuard…");
  try{
   // Сначала поднимаем туннель. Не ждём ipify до подключения.
   const r=await timeout(WG.connect({config:cfg.trim()}),30000,"WireGuard не ответил за 30 секунд. Проверь разрешение VPN и конфигурацию.");
   setState(r.state);
   if(r.state==="UP"){
    setMsg("Туннель запущен. Проверяем внешний IP…");
    try{
     const now=await ip();
     setIpValue(now);
     setMsg(`WireGuard запущен. Внешний IP: ${now}`);
    }catch{
     setMsg("WireGuard запущен, но сервис проверки IP недоступен. Это не означает, что VPN не работает.");
    }
   }else setMsg("WireGuard вернул состояние DOWN. Проверь конфигурацию.");
  }catch(e){
   // Если нативный ответ задержался, проверяем фактическое состояние перед показом ошибки.
   try{
    const actual=await WG.status();
    if(actual.state==="UP"){setState("UP");setMsg("Туннель запущен. Проверка IP доступна после подключения.");}
    else{setState("DOWN");setMsg(e instanceof Error?e.message:"Ошибка подключения");}
   }catch{
    setState("DOWN");setMsg(e instanceof Error?e.message:"Ошибка подключения");
   }
  }finally{setBusy(false);}
 }

 async function disconnect(){
  setBusy(true);
  try{
   await timeout(WG.disconnect(),10000,"WireGuard не ответил на отключение.");
   setState("DOWN");setIpValue("—");setMsg("VPN отключён.");
  }catch(e){setMsg(e instanceof Error?e.message:"Не удалось отключить VPN");}
  finally{setBusy(false);}
 }

 return <main><header><div className="logo">F</div><div><b>FreeVPN <i>Hub</i></b><small>PERSONAL NETWORK CLIENT</small></div><span className="beta">BETA</span></header><section className="hero"><small>● PRIVATE CONNECTION</small><h1>Твой интернет.<br/><i>Твои правила.</i></h1><p>Личный Android-клиент WireGuard</p></section><section className="panel"><label>СОСТОЯНИЕ ПОДКЛЮЧЕНИЯ</label><h2 className={state==="UP"?"up":""}><span/> {state==="UP"?"Туннель активен":state==="CONNECTING"?"Подключение…":"Не подключено"}</h2><hr/><div className="provider"><b>VPNBook WireGuard</b><small>Сторонний бесплатный провайдер</small></div><textarea value={cfg} onChange={e=>setCfg(e.target.value)} placeholder={"Вставь сюда полный WireGuard .conf\n\n[Interface]\nPrivateKey = …\nAddress = …\n\n[Peer]\nPublicKey = …\nEndpoint = …"}/><a href="https://www.vpnbook.com/freevpn/wireguard-vpn" target="_blank" rel="noreferrer">Открыть генератор VPNBook ↗</a><button disabled={busy} onClick={state==="UP"?disconnect:connect}>{busy?"Подожди…":state==="UP"?"Отключить VPN":"Подключить VPN"}</button><p className="message">{msg}</p><p className="warning">ⓘ Бесплатные VPN-серверы принадлежат сторонним операторам. Не используй их для банковских операций и других чувствительных данных.</p></section><section className="metrics"><div><label>ТВОЙ IP</label><b>{ipValue}</b></div><div><label>ПРОТОКОЛ</label><b>WireGuard</b></div></section><footer>FREEVPN HUB · ANDROID</footer></main>;
}
