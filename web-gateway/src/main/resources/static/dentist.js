'use strict';

const byId = id => document.getElementById(id);
let aiOwner=null, aiGeneration=0;
const state = { user: null, dentists: [], visits: [], schedule: [], tab: 'visits', booking: null };
const icons = () => window.lucide?.createIcons();
const icon = name => `<i data-lucide="${name}" aria-hidden="true"></i>`;
const escapeHtml = value => String(value ?? '').replace(/[&<>"']/g, character =>
    ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[character]);
const formatDay = new Intl.DateTimeFormat('fr-FR', { weekday: 'short', day: 'numeric', month: 'short', timeZone: 'UTC' });
const formatLongDay = new Intl.DateTimeFormat('fr-FR', { weekday: 'long', day: 'numeric', month: 'long', timeZone: 'UTC' });
const formatDateTime = date => `${day(date)} à ${time(date)}`;
const day = date => formatDay.format(new Date(date.slice(0, 10) + 'T00:00:00Z'));
const time = date => date.slice(11, 16);
const moroccoClock = new Intl.DateTimeFormat('sv-SE', {
    timeZone: 'Africa/Casablanca', year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23'
});
const now = () => {
    const parts = Object.fromEntries(moroccoClock.formatToParts(new Date()).map(part => [part.type, part.value]));
    return `${parts.year}-${parts.month}-${parts.day}T${parts.hour}:${parts.minute}:${parts.second}`;
};
const today = () => now().slice(0, 10);
const tomorrow = () => new Date(Date.parse(today() + 'T00:00:00Z') + 86400000).toISOString().slice(0, 10);
const upcoming = visit => visit.status === 'CONFIRMED' && visit.startsAt > now();
let routeSequence = 0;
let toastTimer;

async function api(path, options = {}) {
    const response = await fetch('/api' + path, {
        method: options.method || 'GET',
        headers: {
            ...(options.method ? { 'X-Portal-Request': '1' } : {}),
            ...(options.body ? { 'Content-Type': 'application/json' } : {})
        },
        ...(options.body ? { body: JSON.stringify(options.body) } : {})
    });
    if (!response.ok) {
        const problem = await response.json().catch(() => ({}));
        const error = new Error(problem.message || `La demande a échoué (${response.status}).`);
        error.status = response.status;
        throw error;
    }
    if (response.status === 204 || !response.headers.get('Content-Type')?.includes('json')) {
        return null;
    }
    const body = await response.text();
    return body ? JSON.parse(body) : null;
}

function notify(message) {
    clearTimeout(toastTimer);
    byId('toast').textContent = message;
    toastTimer = setTimeout(() => { byId('toast').textContent = ''; }, 4200);
}

function message(error) {
    return error instanceof TypeError ? 'La connexion au serveur a échoué.' : error.message;
}

function loading(target, text) {
    byId(target).innerHTML = `<p class="empty">${escapeHtml(text)}</p>`;
}

function route() {
    return location.hash.slice(1) || 'accueil';
}

function navigation() {
 byId('main-nav').innerHTML=state.user?.role==='DENTIST'?'<button id="logout" class="button secondary">Déconnexion</button>':'';
 byId('logout')?.addEventListener('click',async()=>{try{await api('/session',{method:'DELETE'});state.user=null;state.visits=[];state.schedule=[];await showRoute();}catch(e){notify(message(e));}});
 icons();
}
async function showRoute(){
 const sequence=++routeSequence;
 const allowed=state.user?.role==='DENTIST';
 byId('dentist-login').hidden=allowed;
 byId('dentist-view').hidden=!allowed;
 navigation();
 if(allowed)await dentistDashboard(sequence);
}
async function loadDirectory() {
    try {
        state.dentists = await api('/dentists');
        for (const [field, property] of [['specialty', 'specialty'], ['city', 'city']]) {
            const select = byId(field);
            const selected = select.value;
            const values = [...new Set(state.dentists.map(dentist => dentist[property]))].sort((a, b) => a.localeCompare(b, 'fr'));
            select.replaceChildren(select.options[0], ...values.map(value => new Option(value, value)));
            select.value = values.includes(selected) ? selected : '';
        }
        renderDirectory();
    } catch (error) {
        loading('dentists', message(error));
    }
}

function renderDirectory() {
    const specialty = byId('specialty').value;
    const city = byId('city').value;
    const results = state.dentists.filter(dentist =>
        (!specialty || dentist.specialty === specialty) && (!city || dentist.city === city));
    byId('result-count').textContent = `${results.length} praticien${results.length === 1 ? '' : 's'}`;
    if (!results.length) {
        loading('dentists', 'Aucun dentiste ne correspond à ces filtres.');
        return;
    }
    byId('dentists').innerHTML = results.map(dentist => `
        <article class="dentist-card">
            <div class="dentist-top"><span class="avatar" aria-hidden="true">${escapeHtml(dentist.initials)}</span>
                <div><h3>${escapeHtml(dentist.name)}</h3><p>${escapeHtml(dentist.specialty)}</p></div></div>
            <p class="card-city">${icon('map-pin')} ${escapeHtml(dentist.city)}</p>
            <p class="card-time">${icon('clock')} Consultation de 30 min</p>
            <button class="button secondary" type="button" data-book="${dentist.id}">Voir les créneaux ${icon('arrow-right')}</button>
        </article>`).join('');
    icons();
}

function openDialog(title, note, content, onClose) {
    const dialog = byId('dialog');
    dialog.onclose = onClose || null;
    byId('dialog-title').textContent = title;
    byId('dialog-note').textContent = note;
    byId('dialog-content').innerHTML = content;
    byId('dialog-error').hidden = true;
    if (!dialog.open) dialog.showModal();
    icons();
}

function dialogError(error) {
    byId('dialog-error').textContent = message(error);
    byId('dialog-error').hidden = false;
}

function handleForm(id, operation) {
    byId(id).addEventListener('submit', async event => {
        event.preventDefault();
        const submit = event.submitter || event.currentTarget.querySelector('[type="submit"]');
        const values = Object.fromEntries(new FormData(event.currentTarget));
        if (submit.disabled) return;
        submit.disabled = true;
        byId('dialog-error').hidden = true;
        try {
            await operation(values);
        } catch (error) {
            if (byId('dialog').open) dialogError(error);
            else notify(message(error));
        } finally {
            submit.disabled = false;
        }
    });
}

function authenticate(role, { fromRoute = false, after, register = false } = {}) {
    const dentist = role === 'DENTIST';
    const expectedRole = dentist ? 'DENTIST' : 'PATIENT';
    const close = fromRoute ? () => {
        if (state.user?.role !== expectedRole && ['dentiste', 'mes-rendez-vous'].includes(route())) {
            location.hash = 'accueil';
        }
    } : undefined;
    openDialog(register ? 'Créer un compte patient' : dentist ? 'Connexion dentiste' : 'Connexion patient',
        register ? 'Réservez et retrouvez vos consultations en ligne.' : 'Connectez-vous pour accéder à votre espace.',
        `<form id="auth-form" class="stack">
            ${register ? '<label>Nom complet<input name="name" autocomplete="name" maxlength="100" required></label>' : ''}
            <label>Adresse e-mail<input name="email" type="email" autocomplete="username" maxlength="254" required></label>
            <label>Mot de passe<input name="password" type="password" autocomplete="${register ? 'new-password' : 'current-password'}" ${register ? 'minlength="12"' : ''} maxlength="72" required></label>
            <button class="button primary" type="submit">${register ? 'Créer mon compte' : 'Se connecter'}</button>
            ${dentist ? '' : `<button class="text-button" type="button" id="toggle-register">${register ? 'J’ai déjà un compte' : 'Créer un compte patient'}</button>`}
        </form>`, close);

    byId('toggle-register')?.addEventListener('click', () => authenticate(role, { fromRoute, after, register: !register }));
    handleForm('auth-form', async values => {
        if (register) await api('/register', { method: 'POST', body: values });
        const user = await api('/session', { method: 'POST', body: { email: values.email, password: values.password } });
        if(user.role!=="DENTIST"){await api("/session",{method:"DELETE"});state.user=null;throw Error("Compte dentiste requis.");}
        state.user = user;
        byId('dialog').onclose = null;
        byId('dialog').close();
        notify(`Bonjour, ${user.name}.`);
        await showRoute();
    });
}

function slotButtons(slots) {
    return `<div class="slot-grid">${slots.map(slot => `
        <button class="button secondary" type="button" data-slot="${slot.id}">
            <strong>${escapeHtml(time(slot.startsAt))}</strong><small>${escapeHtml(day(slot.startsAt))}</small>
        </button>`).join('')}</div>`;
}

async function booking(dentist, visit = null) {
    if (state.user?.role === 'DENTIST') {
        notify('Connectez-vous à un compte patient pour réserver.');
        return;
    }
    const context = { dentist, visit, slots: [], date: '', preference: '', phase: 'selection', refresh: 0 };
    state.booking = context;
    openDialog(visit ? 'Déplacer le rendez-vous' : 'Choisir un créneau', dentist.name + ' · ' + dentist.specialty,
        `<div class="two-cols">
            <label>Jour disponible<select id="booking-day" disabled><option>Chargement…</option></select></label>
            <label>Horaire préféré<select id="booking-preference">
                <option value="">Indifférent</option><option value="matin">Matin</option><option value="apres-midi">Après-midi</option>
            </select></label>
        </div>
        <div class="recommended-box" id="recommended"></div>
        <div class="recommended-box"><h3>Créneaux du jour</h3><div id="day-slots"></div></div>`,
        () => { if (state.booking === context) state.booking = null; });
    byId('booking-day').addEventListener('change', async event => {
        context.date = event.target.value;
        renderDay(context);
        await recommendations(context);
    });
    byId('booking-preference').addEventListener('change', async event => {
        context.preference = event.target.value;
        await recommendations(context);
    });
    try {
        const slots = await api(`/dentists/${dentist.id}/slots`);
        if (state.booking !== context) return;
        context.slots = slots;
        const dates = [...new Set(slots.map(slot => slot.startsAt.slice(0, 10)))];
        const selector = byId('booking-day');
        selector.replaceChildren(...dates.map(date =>
            new Option(formatLongDay.format(new Date(date + 'T00:00:00Z')), date)));
        selector.disabled = !dates.length;
        if (!dates.length) selector.add(new Option('Aucun jour disponible', ''));
        context.date = dates[0] || '';
        renderDay(context);
        await recommendations(context);
    } catch (error) {
        if (state.booking === context) dialogError(error);
    }
}

function renderDay(context) {
    const slots = context.slots.filter(slot => slot.startsAt.slice(0, 10) === context.date);
    byId('day-slots').innerHTML = slots.length ? slotButtons(slots) : '<p>Aucun créneau disponible.</p>';
}

async function recommendations(context) {
    const sequence = ++context.refresh;
    byId('recommended').innerHTML = '<h3>Créneaux recommandés</h3><p>Recherche en cours…</p>';
    try {
        const params = new URLSearchParams({ recommended: 'true', preference: context.preference });
        const allSlots = await api(`/dentists/${context.dentist.id}/slots?${params}`);
        const slots = allSlots.filter(slot => {
            if (slot.startsAt.slice(0, 10) !== context.date) return false;
            const hour = Number(slot.startsAt.slice(11, 13));
            if (context.preference === "matin") return hour < 12;
            if (context.preference === "apres-midi") return hour >= 12;
            return true;
        });
        if (state.booking !== context || context.phase !== 'selection' || context.refresh !== sequence) return;
        byId('recommended').innerHTML = '<h3>Créneaux recommandés</h3>'
            + (slots.length ? slotButtons(slots) : '<p>Aucune suggestion disponible.</p>');
        const known = new Set(context.slots.map(slot => slot.id));
        context.slots.push(...slots.filter(slot => !known.has(slot.id)));
    } catch (error) {
        if (state.booking === context && context.phase === 'selection') {
            byId('recommended').textContent = message(error);
        }
    }
}

function confirmBooking(context, slot) {
    if (!state.user) {
        authenticate('PATIENT', { after: () => confirmBooking(context, slot) });
        return;
    }
    context.phase = 'confirmation';
    openDialog(context.visit ? 'Confirmer le déplacement' : 'Confirmer le rendez-vous', context.dentist.name,
        `<form id="confirm-booking" class="stack">
            <p>${escapeHtml(formatDateTime(slot.startsAt))} · 30 min</p>
            <div class="dialog-actions">
                <button class="button primary" type="submit">${context.visit ? 'Déplacer' : 'Réserver'}</button>
                <button class="button secondary" type="button" id="other-slot">Autre créneau</button>
            </div>
        </form>`);
    byId('other-slot').addEventListener('click', () => booking(context.dentist, context.visit));
    handleForm('confirm-booking', async () => {
        await api(context.visit ? `/visits/${context.visit.id}` : '/visits',
            { method: context.visit ? 'PUT' : 'POST', body: { slotId: slot.id } });
        state.booking = null;
        byId('dialog').close();
        notify(context.visit ? 'Votre rendez-vous a été déplacé.' : 'Votre rendez-vous est confirmé.');
        if (route() === 'mes-rendez-vous') await patientDashboard(routeSequence);
        else location.hash = 'mes-rendez-vous';
    });
}

function visitsTable(visits, isDentist) {
    if (!visits.length) return '<p class="empty">Aucun rendez-vous pour le moment.</p>';
    return `<div class="table-wrap"><table>
        <thead><tr><th scope="col">Date</th><th scope="col">Heure</th><th scope="col">${isDentist ? 'Patient' : 'Dentiste'}</th><th scope="col">Statut</th>${isDentist ? '' : '<th scope="col">Actions</th>'}</tr></thead>
        <tbody>${visits.map(visit => {
            const cancelled = visit.status === 'CANCELLED';
            const active = upcoming(visit);
            return `<tr><td>${escapeHtml(day(visit.startsAt))}</td><td>${escapeHtml(time(visit.startsAt))}</td>
                <td>${escapeHtml(isDentist ? visit.patient : visit.dentist)}</td>
                <td><span class="status ${active ? '' : 'neutral'}">${cancelled ? 'Annulé' : active ? 'Confirmé' : 'Passé'}</span></td>
                ${isDentist ? '' : `<td>${active ? `<div class="actions">
                    <button class="button secondary" type="button" data-move="${visit.id}">Déplacer</button>
                    <button class="button danger" type="button" data-cancel="${visit.id}">Annuler</button>
                </div>` : '—'}</td>`}</tr>`;
        }).join('')}</tbody></table></div>`;
}

async function patientDashboard(sequence) {
    loading('patient-visits', 'Chargement des rendez-vous…');
    try {
        const [visits, dentists] = await Promise.all([api('/visits'), api('/dentists')]);
        if (sequence !== routeSequence) return;
        state.visits = visits;
        state.dentists = dentists;
        const ordered = [...visits].sort((a, b) => Number(upcoming(b)) - Number(upcoming(a))
            || (upcoming(a) ? a.startsAt.localeCompare(b.startsAt) : b.startsAt.localeCompare(a.startsAt)));
        byId('patient-visits').innerHTML = visitsTable(ordered, false);
    } catch (error) {
        if (sequence !== routeSequence) return;
        if (error.status === 401) {
            state.user = null;
            await showRoute();
        } else loading('patient-visits', message(error));
    }
}

function confirmCancellation(visit) {
    openDialog('Annuler le rendez-vous ?', visit.dentist + ' · ' + formatDateTime(visit.startsAt),
        `<form id="cancel-form" class="stack"><p>Le créneau sera remis à disposition.</p>
          <div class="dialog-actions"><button class="button danger" type="submit">Confirmer l’annulation</button></div></form>`);
    handleForm('cancel-form', async () => {
        await api(`/visits/${visit.id}`, { method: 'DELETE' });
        byId('dialog').close();
        notify('Le rendez-vous a été annulé.');
        await patientDashboard(routeSequence);
    });
}

async function dentistDashboard(sequence) {
    byId('dentist-greeting').textContent = `Bonjour, Dr ${state.user.name}. Gérez votre agenda de consultation.`;
    byId('summary').replaceChildren();
    agendaReady=false;
    loading('agenda-content', 'Chargement de l’agenda…');
    try {
        const [visits, slots] = await Promise.all([api('/visits'), api('/schedule')]);
        if (sequence !== routeSequence) return;
        state.visits = visits;
        state.schedule = slots;
        agendaReady=true;
        const metrics = [
            ['calendar-days', visits.filter(visit => upcoming(visit) && visit.startsAt.startsWith(today())).length, 'Rendez-vous aujourd’hui'],
            ['calendar-check', visits.filter(upcoming).length, 'Consultations à venir'],
            ['clock', slots.filter(slot => !slot.booked).length, 'Créneaux libres']
        ];
        byId('summary').innerHTML = metrics.map(([sym, count, label]) =>
            `<article class="metric"><span class="icon-box">${icon(sym)}</span><div><strong>${count}</strong><small>${label}</small></div></article>`).join('');
        renderAgenda();
        icons();
    } catch (error) {
        if (sequence !== routeSequence) return;
        if (error.status === 401) {
            state.user = null;
            await showRoute();
        } else loading('agenda-content', message(error));
    }
}

let calendarMonth='', agendaReady=false;
function renderAgenda(){
 const input=byId('agenda-date');input.min=today();if(!input.value||input.value<today())input.value=today();
 const date=input.value,isSchedule=false;
 if(!calendarMonth||calendarMonth<today().slice(0,7))calendarMonth=date.slice(0,7);
 byId('agenda-title').textContent='Planning du '+day(date);
 byId('agenda-note').textContent='Consultez vos rendez-vous et gérez vos créneaux au même endroit.';
 document.querySelectorAll('[data-tab]').forEach(tab=>tab.setAttribute('aria-pressed',String(tab.dataset.tab===state.tab)));
 const [year,month]=calendarMonth.split('-').map(Number),first=new Date(Date.UTC(year,month-1,1)),offset=(first.getUTCDay()+6)%7,days=new Date(Date.UTC(year,month,0)).getUTCDate();
 const calendar=byId('calendar');calendar.innerHTML='<div class="section-heading"><button class="button secondary" id="cal-prev" type="button">‹</button><strong>'+new Intl.DateTimeFormat('fr-FR',{month:'long',year:'numeric',timeZone:'UTC'}).format(first)+'</strong><button class="button secondary" id="cal-next" type="button">›</button></div><div class="calendar-grid">'+['Lun','Mar','Mer','Jeu','Ven','Sam','Dim'].map(d=>'<span>'+d+'</span>').join('')+'<span></span>'.repeat(offset)+Array.from({length:days},(_,i)=>{const d=calendarMonth+'-'+String(i+1).padStart(2,'0');const blocked=agendaReady&&d>=today()&&d<=new Date(Date.parse(today()+'T00:00:00Z')+59*86400000).toISOString().slice(0,10)&&!state.schedule.some(s=>s.startsAt.startsWith(d))&&!state.visits.some(v=>v.status==='CONFIRMED'&&v.startsAt.startsWith(d));return '<button '+(blocked?'style="background:#e5e7eb;color:#64748b" title="Journée bloquée — sélectionner pour débloquer" ':'')+'type="button" data-day="'+d+'" aria-pressed="'+(d===date)+'" '+(d<today()?'disabled':'')+'>'+ (i+1)+'</button>';}).join('')+'</div>';
 for(const [id,delta] of [['cal-prev',-1],['cal-next',1]]){const b=byId(id);b.disabled=delta<0&&calendarMonth<=today().slice(0,7);b.onclick=()=>{const next=new Date(Date.UTC(year,month-1+delta,1)).toISOString().slice(0,7);if(next<today().slice(0,7))return;calendarMonth=next;renderAgenda();};}
 calendar.querySelectorAll('[data-day]').forEach(button=>button.onclick=()=>{if(button.disabled||button.dataset.day<today())return;input.value=button.dataset.day;renderAgenda();});
 const target=byId('agenda-content');
 if(!agendaReady){target.textContent='Agenda indisponible. Vérifiez la connexion au service des rendez-vous.';return;}
 const slots=state.schedule.filter(s=>s.startsAt.startsWith(date));
 const hours=Array.from({length:48},(_,i)=>String(Math.floor(i/2)).padStart(2,'0')+':'+(i%2?'30':'00'));
 const shown=hours.filter(h=>h>="09:00"&&h<"19:00");
 target.innerHTML='<div class="actions"><button type="button" class="button secondary" id="unblock-day">Débloquer la journée</button><button type="button" class="button secondary" id="block-range">Bloquer une plage</button><button type="button" class="button danger" id="block-day">Bloquer la journée</button></div><div class="table-wrap" style="margin-top:20px"><table><thead><tr><th>Début</th><th>Fin</th><th>Statut</th><th>Patient</th><th>Action</th></tr></thead><tbody></tbody></table></div>';
 const maxDay=new Date(Date.parse(today()+'T00:00:00Z')+59*86400000).toISOString().slice(0,10);
 const body=target.querySelector('tbody');
 const pastCount=shown.filter(h=>date+'T'+h+':00'<=now()).length;
 let pastBody=null;
 if(pastCount){
 const details=document.createElement('details');details.style.cssText='margin-top:16px;border:1px solid #ddd;border-radius:10px;padding:12px';
 const summary=document.createElement('summary');summary.textContent='Créneaux passés ('+pastCount+')';summary.style.cssText='cursor:pointer;font-weight:600';details.append(summary);
 const wrap=document.createElement('div');wrap.className='table-wrap';wrap.style.marginTop='12px';const table=body.closest('table').cloneNode(true);pastBody=table.querySelector('tbody');wrap.append(table);details.append(wrap);target.insertBefore(details,body.closest('.table-wrap'));
 }
 for(const h of shown){
 const slot=slots.find(s=>time(s.startsAt)===h),past=date+'T'+h+':00'<=now(),row=(past&&pastBody?pastBody:body).insertRow();
 row.insertCell().textContent=h;row.insertCell().textContent=hours[hours.indexOf(h)+1]||'00:00';
 const visit=state.visits.find(v=>v.status==='CONFIRMED'&&v.startsAt.startsWith(date)&&time(v.startsAt)===h);
 const booked=!!visit||!!slot?.booked;
 const status=document.createElement('span');status.className='agenda-status agenda-'+(booked?'booked':past?'past':slot?'free':'blocked');status.textContent=booked?'Réservé':past?'Passé':slot?'Libre':date>maxDay?'Hors période':'Bloqué';row.insertCell().append(status);
 row.insertCell().textContent=visit?.patient||'—';
 const button=document.createElement('button');button.type='button';button.className='button secondary';button.textContent=booked?'Protégé':past?'—':slot?'Bloquer':'Débloquer';button.disabled=past||booked||date>maxDay;button.onclick=async()=>{if(slot){removeAvailability(slot);return;}try{await api('/schedule',{method:'POST',body:{date,start:h,end:hours[hours.indexOf(h)+1]}});await dentistDashboard(routeSequence);}catch(e){notify(message(e));}};row.insertCell().append(button);
 }
 if(!body.rows.length){const cell=body.insertRow().insertCell();cell.colSpan=5;cell.textContent='Aucun créneau à venir pour cette journée.';}
 byId('unblock-day').onclick=async()=>{const start=shown.find(h=>date+'T'+h+':00'>now());if(!start)return;try{await api('/schedule',{method:'POST',body:{date,start,end:'19:00'}});await dentistDashboard(routeSequence);}catch(e){notify(message(e));}};
 const block=async(start,end)=>{
 const candidates=slots.filter(s=>time(s.startsAt)>=start&&time(s.startsAt)<end&&s.startsAt>now()&&!s.booked);
 let count=0;try{for(const s of candidates){await api('/schedule/'+s.id,{method:'DELETE'});count++;}}finally{await dentistDashboard(routeSequence);}
 byId('dialog').close();notify(count+' créneau(x) bloqué(s). Les rendez-vous réservés sont conservés.');
 };
 byId('block-range').onclick=()=>{
 openDialog('Bloquer une plage horaire','Les rendez-vous réservés restent protégés.',`<form id="block-form" class="stack"><label>De<input type="time" name="start" step="1800" required></label><label>À<input type="time" name="end" step="1800" required></label><button type="submit" class="button danger">Bloquer la plage</button></form>`);
 handleForm('block-form',async values=>{if(values.start>=values.end)throw Error('Plage horaire invalide.');await block(values.start,values.end);});
 };
 byId('block-day').onclick=()=>{
 openDialog('Bloquer toute la journée ?',date,`<form id="block-day-form" class="stack"><p>Tous les créneaux libres futurs de cette journée seront retirés. Les rendez-vous réservés seront conservés.</p><button type="submit" class="button danger">Confirmer le blocage</button></form>`);
 handleForm('block-day-form',async()=>block('00:00','24:00'));
 };
 for(const id of ['unblock-day','block-range','block-day'])byId(id).disabled=date<today()||date>maxDay;
}

function addAvailability() {
    openDialog('Ajouter des horaires', 'Une plage est divisée en créneaux de 30 minutes.',
        `<form id="availability-form" class="stack">
            <label>Date<input type="date" name="date" min="${today()}" value="${byId('agenda-date').value||tomorrow()}" required></label>
            <div class="two-cols">
                <label>De<input type="time" name="start" step="1800" value="09:00" required></label>
                <label>À<input type="time" name="end" step="1800" value="12:00" required></label>
            </div>
            <button class="button primary" type="submit">Enregistrer les horaires</button>
        </form>`);
    handleForm('availability-form', async values => {
        const result = await api('/schedule', { method: 'POST', body: values });
        state.tab = 'slots';
        byId('agenda-date').value = values.date;
        byId('dialog').close();
        notify(result.created ? `${result.created} créneau(x) ajouté(s).` : 'Tous les créneaux existaient déjà.');
        await dentistDashboard(routeSequence);
    });
}

function removeAvailability(slot) {
    openDialog('Retirer ce créneau ?', formatDateTime(slot.startsAt),
        `<form id="remove-slot-form" class="stack"><p>Les patients ne pourront plus le réserver.</p>
            <div class="dialog-actions"><button class="button danger" type="submit">Retirer le créneau</button></div></form>`);
    handleForm('remove-slot-form', async () => {
        await api(`/schedule/${slot.id}`, { method: 'DELETE' });
        byId('dialog').close();
        notify('Le créneau a été retiré.');
        await dentistDashboard(routeSequence);
    });
}

byId('close-dialog').addEventListener('click', () => byId('dialog').close());
byId('add-availability')?.addEventListener('click', addAvailability);
byId('agenda-date').addEventListener('change',()=>{calendarMonth=byId('agenda-date').value.slice(0,7);renderAgenda();});
document.querySelectorAll('[data-tab]').forEach(tab => tab.addEventListener('click', () => {
    state.tab = tab.dataset.tab;
    renderAgenda();
}));
byId('dialog-content').addEventListener('click', event => {
    const id = event.target.closest('[data-slot]')?.dataset.slot;
    const context = state.booking;
    if (id && context) {
        const slot = context.slots.find(candidate => candidate.id === Number(id));
        if (slot) confirmBooking(context, slot);
    }
});
byId('agenda-content').addEventListener('click', event => {
    const id = event.target.closest('[data-delete-slot]')?.dataset.deleteSlot;
    if (!id) return;
    const slot = state.schedule.find(item => item.id === Number(id));
    if (slot) removeAvailability(slot);
});
byId('dentist-login-form').addEventListener('submit',async event=>{
 event.preventDefault();
 const form=event.currentTarget, button=form.querySelector('button'), error=byId('dentist-login-error');
 button.disabled=true;error.hidden=true;
 try{
 const user=await api('/session',{method:'POST',body:Object.fromEntries(new FormData(form))});
 if(user.role!=='DENTIST'){await api('/session',{method:'DELETE'});state.user=null;throw Error('Compte dentiste requis.');}
 state.user=user;form.reset();await showRoute();
 }catch(e){error.textContent=message(e);error.hidden=false;}
 finally{button.disabled=false;}
});

(async () => {
    try {
        const session = await api('/session');
        state.user = session.user?.id ? session.user : null;
    } catch (error) {
        notify(message(error));
    }
    await showRoute();
})();


