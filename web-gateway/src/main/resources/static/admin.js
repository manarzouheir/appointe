const el=id=>document.getElementById(id);
async function api(path,method="GET",body){const response=await fetch("/api"+path,{method,headers:{"Content-Type":"application/json","X-Portal-Request":"admin"},...(body?{body:JSON.stringify(body)}:{})});const raw=await response.text();let data;try{data=JSON.parse(raw)}catch{data=null}if(!response.ok)throw Error(data?.message||"Erreur "+response.status);return data;}
function table(id,rows,columns){const target=el(id);target.replaceChildren();const t=document.createElement("table");const head=t.createTHead().insertRow();for(const [label] of columns){const th=document.createElement("th");th.textContent=label;head.append(th)}const body=t.createTBody();for(const item of rows){const tr=body.insertRow();for(const [,key] of columns)tr.insertCell().textContent=item[key]??"";}target.append(t);}
function show(active){document.body.classList.toggle("authenticated",active);el("dashboard-heading").hidden=true;el("menu-toggle").hidden=!active;el("dashboard").hidden=!active;el("login-panel").hidden=active;el("logout").hidden=!active;}
async function load(){const session=await api("/session");if(session.user?.role!=="ADMIN"){show(false);return;}show(true);const [accounts,doctors,visits]=await Promise.allSettled([api("/admin/accounts"),api("/dentists"),api("/admin/appointments")]);const results=[accounts,doctors,visits];const rows=results.map(r=>r.status==="fulfilled"?r.value:[]);el("metrics").replaceChildren();[["Patients",accounts.status==="fulfilled"?rows[0].filter(a=>a.role==="PATIENT").length:"—"],["Médecins",doctors.status==="fulfilled"?rows[1].length:"—"],["Rendez-vous",visits.status==="fulfilled"?rows[2].length:"—"]].forEach(([label,count])=>{const card=document.createElement("div");card.className="metric";const title=document.createElement("p");title.textContent=label;const value=document.createElement("h2");value.textContent=count;const symbol=document.createElement("span");symbol.className="stat-icon";const icon=document.createElement("i");icon.setAttribute("data-lucide",({"Patients":"users","Médecins":"stethoscope","Rendez-vous":"calendar-days"})[label]);symbol.append(icon);const detail=document.createElement("div");detail.className="stat-detail";detail.append(title,value);card.dataset.stat=label;card.append(symbol,detail);el("metrics").append(card)});window.lucide?.createIcons();renderOverview(visits.status==="fulfilled"?rows[2]:null,session.today);renderPatients(rows[0],accounts.status==="fulfilled",visits.status==="fulfilled"?rows[2]:null,rows[1]);renderDoctors(rows[0],rows[1],accounts.status==="fulfilled");renderVisitDirectory(rows[1],visits.status==="fulfilled"?rows[2]:null,session.today);el("status").textContent=results.some(r=>r.status==="rejected")?"Certaines données sont indisponibles. Vérifiez les services.":"";}
function bind(id,action){el(id).addEventListener("submit",async e=>{e.preventDefault();const form=e.currentTarget;const button=form.querySelector("button");button.disabled=true;try{await action(Object.fromEntries(new FormData(form)));form.reset();}catch(err){el("status").textContent=err.message;}finally{button.disabled=false;}});}
bind("login-form",async data=>{const user=await api("/session","POST",data);if(user.role!=="ADMIN"){await api("/session","DELETE");throw Error("Compte administrateur requis.");}await load();});
bind("doctor-form",async data=>{await api("/admin/doctors","POST",data);await load();});
bind("profile-form",async data=>{await api("/admin/profiles","POST",data);await load();});
el("logout").onclick=async()=>{try{await api("/session","DELETE");show(false);el("status").textContent="";}catch(e){el("status").textContent=e.message;}};
load().catch(e=>el("status").textContent=e.message);
function selectPage(page,push=true){if(push&&location.pathname!==routes[page])history.pushState({}, "",routes[page]);document.querySelectorAll("[data-view]").forEach(node=>node.hidden=node.dataset.view!==page);document.querySelectorAll("[data-page]").forEach(node=>node.setAttribute("aria-current",node.dataset.page===page?"page":"false"));el("dashboard-heading").querySelector("h1").textContent=({"overview":"Tableau de bord","accounts":"Utilisateurs","doctors":"Médecins","visits":"Rendez-vous","create":"Ajouter un médecin"})[page];}
const routes={overview:"/admin/dashboard",accounts:"/admin/patients",doctors:"/admin/doctors",visits:"/admin/appointments",create:"/admin/doctors/new"};
function routePage(){selectPage(Object.keys(routes).find(k=>routes[k]===location.pathname)||"overview",false);}
window.addEventListener("popstate",routePage);
document.querySelectorAll("[data-page]").forEach(node=>node.addEventListener("click",()=>{selectPage(node.dataset.page);if(node.dataset.page==="accounts")refreshPatients();}));routePage();
el("menu-toggle").addEventListener("click",()=>{const closed=document.body.classList.toggle("sidebar-closed");el("menu-toggle").setAttribute("aria-expanded",String(!closed));});window.lucide?.createIcons();
el("see-visits").addEventListener("click",()=>selectPage("visits"));
function renderOverview(visits,today){
 const chart=el("weekly-chart"), recent=el("recent-visits");
 chart.replaceChildren();recent.replaceChildren();
 if(!Array.isArray(visits)){chart.textContent="Données indisponibles.";recent.textContent="Données indisponibles.";return;}
 const date=new Date(today+"T12:00:00");if(Number.isNaN(date.getTime())){chart.textContent="Date indisponible.";return;}
 date.setDate(date.getDate()-((date.getDay()+6)%7));
 const days=Array.from({length:7},(_,i)=>{const d=new Date(date);d.setDate(d.getDate()+i);return [d.getFullYear(),String(d.getMonth()+1).padStart(2,"0"),String(d.getDate()).padStart(2,"0")].join("-");});
 const counts=days.map(d=>visits.filter(v=>String(v.startsAt).slice(0,10)===d).length);
 const max=Math.max(4,...counts);const ns="http://www.w3.org/2000/svg";const svg=document.createElementNS(ns,"svg");svg.setAttribute("viewBox","0 0 700 200");svg.setAttribute("role","img");svg.setAttribute("aria-label","Rendez-vous par jour : "+counts.join(", "));
 function node(tag,attrs,txt){const n=document.createElementNS(ns,tag);Object.entries(attrs).forEach(([k,v])=>n.setAttribute(k,v));if(txt!==undefined)n.textContent=txt;svg.append(n);}
 for(let i=0;i<=4;i++){const y=160-i*35;node("line",{x1:40,x2:680,y1:y,y2:y,stroke:"#d8e5ef","stroke-dasharray":"4 4"});node("text",{x:30,y:y+4,"text-anchor":"end",fill:"#52677b","font-size":12},Math.round(max*i/4));}
 const points=counts.map((n,i)=>[65+i*98,160-n/max*140]);node("polyline",{points:points.map(p=>p.join(",")).join(" "),fill:"none",stroke:"#0f6cbd","stroke-width":3});
 points.forEach(([x,y],i)=>{node("circle",{cx:x,cy:y,r:4,fill:"#0f6cbd"});node("text",{x,y:185,"text-anchor":"middle",fill:"#52677b","font-size":12},["Lun","Mar","Mer","Jeu","Ven","Sam","Dim"][i]);});chart.append(svg);
 if(!visits.length){recent.textContent="Aucun rendez-vous enregistré";recent.className="recent-empty";}else{recent.className="";table("recent-visits",[...visits].sort((a,b)=>String(b.startsAt).localeCompare(String(a.startsAt))).slice(0,5),[["Médecin","dentist"],["Patient","patient"],["Date","startsAt"],["Statut","status"]]);}
}

function actionIcon(button,label,symbol){button.textContent=symbol;button.title=label;button.setAttribute("aria-label",label);button.style.minWidth="42px";button.style.fontSize="18px";}
function renderDoctors(accounts,profiles,available){
 const target=el("doctors");target.replaceChildren();
 if(!available){target.textContent="Comptes indisponibles.";return;}
 const doctors=accounts.filter(a=>a.role==="DENTIST").map(a=>({...profiles.find(p=>Number(p.id)===Number(a.id)),...a}));
 const select=el("profile-doctor");select.replaceChildren(new Option("Choisir un médecin",""),...doctors.map(d=>new Option(d.name+" · "+d.email,d.id)));select.onchange=()=>{const d=doctors.find(x=>String(x.id)===select.value);for(const key of ["specialty","city","phone","address","description"])el("profile-form").elements[key].value=d?.[key]||"";};
 table("doctors",doctors,[["Nom","name"],["Email","email"],["Spécialité","specialty"],["Ville","city"],["Téléphone","phone"],["Adresse","address"]]);
 const t=target.querySelector("table");for(const title of ["Statut","Actions"]){const th=document.createElement("th");th.textContent=title;t.tHead.rows[0].append(th);}
 doctors.forEach((d,i)=>{
 const row=t.tBodies[0].rows[i];const badge=document.createElement("span");badge.className="account-badge "+(d.active?"active":"inactive");badge.textContent=d.active?"Actif":"Désactivé";row.insertCell().append(badge);
 const cell=row.insertCell();cell.className="account-actions";
 function action(label,fn){const b=document.createElement("button");b.type="button";b.className="button secondary";actionIcon(b,label,label==="Activer"?"✅":label==="Désactiver"?"🚫":"🔑");b.onclick=async()=>{b.disabled=true;try{await fn();}catch(e){el("status").textContent=e.message;}finally{b.disabled=false;}};cell.append(b);}
 action(d.active?"Désactiver":"Activer",async()=>{if(!confirm((d.active?"Désactiver":"Activer")+" le compte de "+d.name+" ?"))return;await api("/admin/doctors/"+d.id+"/status","PATCH",{active:!d.active});await load();});
 action("Réinitialiser le mot de passe",async()=>{const dialog=el("reset-dialog");el("reset-name").textContent=d.name;el("reset-id").value=d.id;el("reset-password").value="";el("reset-error").textContent="";dialog.showModal();});
 });
}
el("reset-cancel").onclick=()=>el("reset-dialog").close();
el("reset-form").onsubmit=async e=>{e.preventDefault();const b=el("reset-submit");b.disabled=true;try{await api("/admin/doctors/"+el("reset-id").value+"/password","PUT",{password:el("reset-password").value});el("reset-password").value="";el("reset-dialog").close();await load();el("status").textContent="Mot de passe réinitialisé.";}catch(err){el("reset-error").textContent=err.message;}finally{b.disabled=false;}};

let patientRefresh=0;
function renderPatients(accounts,available=true,visits=null,doctors=[]){
 const target=el("accounts");
 if(!available){target.textContent="Comptes indisponibles.";return;}
 const patients=accounts.filter(a=>a.role==="PATIENT");
 if(!patients.length){target.textContent="Aucun patient inscrit.";return;}
 const profiles=new Map(doctors.map(d=>[String(d.id),d]));
 const assignments=new Map();
 if(Array.isArray(visits))for(const v of visits){if(v.status!=="CONFIRMED"||v.patientId==null)continue;const key=String(v.patientId);if(!assignments.has(key))assignments.set(key,new Map());assignments.get(key).set(String(v.dentistId),v.dentist);}
 table("accounts",patients.map((a,i)=>{const assigned=[...(assignments.get(String(a.id))||new Map())];return {...a,displayNumber:i+1,status:a.active?"Actif":"Désactivé",assignedDoctors:!Array.isArray(visits)||visits.some(v=>v.patientId==null)?"Indisponible":assigned.map(([id,name])=>name).join(" ; ")||"Aucun médecin",specialties:assigned.map(([id])=>profiles.get(id)?.specialty).filter(Boolean).join(" ; ")||"—"};}),[["N°","displayNumber"],["Nom","name"],["Email","email"],["Médecin(s) associé(s)","assignedDoctors"],["Spécialité(s)","specialties"],["Statut","status"]]);
 const t=target.querySelector("table"),th=document.createElement("th");th.textContent="Actions";t.tHead.rows[0].append(th);
 patients.forEach((patient,i)=>{
 const button=document.createElement("button");button.type="button";button.className="button secondary";actionIcon(button,"Réinitialiser le mot de passe","🔑");
 t.tBodies[0].rows[i].insertCell().append(button);
 button.onclick=async()=>{if(!confirm("Réinitialiser le mot de passe de "+patient.name+" ?"))return;button.disabled=true;
 try{const result=await api("/admin/patients/"+patient.id+"/password","POST");el("patient-secret").value=result.password;el("patient-copy-status").textContent="";el("patient-secret-dialog").showModal();}
 catch(e){el("status").textContent=e.message;}finally{button.disabled=false;}};
 });
}
async function refreshPatients(){const sequence=++patientRefresh;try{const [accounts,visits,doctors]=await Promise.allSettled([api("/admin/patients"),api("/admin/appointments"),api("/dentists")]);if(accounts.status!=="fulfilled")throw accounts.reason;if(sequence===patientRefresh)renderPatients(accounts.value,true,visits.status==="fulfilled"?visits.value:null,doctors.status==="fulfilled"?doctors.value:[]);}catch(e){if(sequence===patientRefresh){renderPatients([],false);el("status").textContent=e.message;}}}
el("refresh-patients").onclick=refreshPatients;
el("patient-secret-close").onclick=()=>el("patient-secret-dialog").close();
el("patient-secret-dialog").onclose=()=>{el("patient-secret").value="";el("patient-copy-status").textContent="";};
el("patient-copy").onclick=async()=>{try{await navigator.clipboard.writeText(el("patient-secret").value);el("patient-copy-status").textContent="Copié.";}catch{el("patient-secret").select();el("patient-copy-status").textContent="Sélectionnez Ctrl+C pour copier.";}};
window.addEventListener("focus",()=>{if(!el("dashboard").hidden&&location.pathname==="/admin/patients")refreshPatients();});

function renderVisitDirectory(doctors,visits,today){
 const root=el("visits");root.replaceChildren();
 if(!Array.isArray(visits)){root.textContent="Rendez-vous indisponibles. Vérifiez le service puis actualisez.";return;}
 const directory=new Map(doctors.map(d=>[String(d.id),d]));
 visits.forEach(v=>{const id=String(v.dentistId);if(!directory.has(id))directory.set(id,{id,name:v.dentist});});
 const make=(tag,label)=>{const n=document.createElement(tag);if(label!==undefined)n.textContent=label;return n;};
 const button=(label,fn)=>{const n=make("button",label);n.type="button";n.className="button secondary";n.onclick=fn;return n;};
 const list=()=>{
 root.replaceChildren();const search=make("input");search.type="search";search.placeholder="Rechercher un médecin, une spécialité ou une ville";search.setAttribute("aria-label","Rechercher un médecin");search.style.cssText="width:100%;margin:12px 0 20px";
 const cards=make("div");cards.style.cssText="display:grid;gap:12px";root.append(search,cards);
 const draw=()=>{cards.replaceChildren();const q=search.value.toLowerCase().trim();for(const [id,d] of directory){if(![d.name,d.specialty,d.city].join(" ").toLowerCase().includes(q))continue;
 const count=visits.filter(v=>String(v.dentistId)===id&&v.status==="CONFIRMED").length;
 const panel=make("div");panel.style.cssText="border:1px solid #ddd;border-radius:10px;overflow:hidden";
 const body=make("div");body.hidden=true;body.style.padding="16px";
 const arrow=make("span","▸");const card=button("",()=>{body.hidden=!body.hidden;arrow.textContent=body.hidden?"▸":"▾";card.setAttribute("aria-expanded",String(!body.hidden));});card.setAttribute("aria-expanded","false");card.style.cssText="display:flex;justify-content:space-between;align-items:center;text-align:left;gap:16px;padding:18px;width:100%;white-space:normal";
 const info=make("div");info.append(make("strong",d.name),make("p",[d.specialty,d.city].filter(Boolean).join(" · ")));card.append(info,make("span",count+" rendez-vous confirmés"),arrow);
 const rows=visits.filter(v=>String(v.dentistId)===id&&v.status==="CONFIRMED").sort((a,b)=>String(a.startsAt).localeCompare(String(b.startsAt)));
 if(!rows.length)body.textContent="Aucun rendez-vous confirmé.";
 else{const wrap=make("div");wrap.style.overflowX="auto";const t=make("table");const h=t.createTHead().insertRow();["Date","Créneau","Patient","Statut"].forEach(x=>h.append(make("th",x)));const tb=t.createTBody();rows.forEach(v=>{const r=tb.insertRow(),s=String(v.startsAt),parts=s.slice(11,16).split(":").map(Number),end=parts[0]*60+parts[1]+30;const finish=String(Math.floor(end/60)%24).padStart(2,"0")+":"+String(end%60).padStart(2,"0");r.insertCell().textContent=s.slice(0,10).split("-").reverse().join("/");r.insertCell().textContent=s.slice(11,16)+" – "+finish;r.insertCell().textContent=v.patient;r.insertCell().textContent="Confirmé";});wrap.append(t);body.append(wrap);}
 panel.append(card,body);cards.append(panel);}
 if(!cards.children.length)cards.textContent="Aucun médecin trouvé.";};search.oninput=draw;draw();
 };
 const detail=(id,d)=>{
 root.replaceChildren();const header=make("div");header.style.cssText="display:flex;gap:16px;align-items:center;flex-wrap:wrap;margin-bottom:20px";header.append(button("← Tous les médecins",list),make("h3",d.name));root.append(header);
 const controls=make("div");controls.style.cssText="display:flex;gap:10px;align-items:center;flex-wrap:wrap;margin-bottom:16px";
 const date=make("input");date.type="date";date.value=today||new Date().toISOString().slice(0,10);date.setAttribute("aria-label","Date des rendez-vous");
 const move=n=>{const day=new Date(date.value+"T12:00:00Z");day.setUTCDate(day.getUTCDate()+n);date.value=day.toISOString().slice(0,10);draw();};
 controls.append(button("‹",()=>move(-1)),date,button("›",()=>move(1)),button("Aujourd’hui",()=>{date.value=today||new Date().toISOString().slice(0,10);draw();}));root.append(controls);
 const summary=make("p"),content=make("div");root.append(summary,content);
 const draw=()=>{content.replaceChildren();const rows=visits.filter(v=>String(v.dentistId)===id&&String(v.startsAt).slice(0,10)===date.value).sort((a,b)=>String(a.startsAt).localeCompare(String(b.startsAt)));summary.textContent=rows.length+" rendez-vous pour cette journée";if(!rows.length){content.textContent="Aucun rendez-vous pour cette date.";return;}const t=make("table");const head=t.createTHead().insertRow();["Heure","Patient","Statut"].forEach(x=>head.append(make("th",x)));const body=t.createTBody();rows.forEach(v=>{const r=body.insertRow();r.insertCell().textContent=String(v.startsAt).slice(11,16);r.insertCell().textContent=v.patient;r.insertCell().textContent=({CONFIRMED:"Confirmé",CANCELLED:"Annulé"})[v.status]||v.status;});content.append(t);};date.onchange=draw;draw();
 };list();
}
