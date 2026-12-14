'use strict';

const byId = id => document.getElementById(id);
let aiOwner=null, aiGeneration=0, aiCriteria={};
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
    syncAssistant();
    const page = route();
    const user = state.user;
    let links = `<a href="#accueil"${page === 'accueil' ? ' aria-current="page"' : ''}>Accueil</a>`;
    if (user?.role !== 'DENTIST') {
        links += `<a href="#mes-rendez-vous"${page === 'mes-rendez-vous' ? ' aria-current="page"' : ''}>Mes rendez-vous</a>`;
    }
    if(user?.role==='PATIENT') links += `<a href="#assistant"${page==='assistant'?' aria-current="page"':''}>${icon('message-circle')} Assistant IA</a>`;

    if(user?.role==='PATIENT') links += `<button class="button secondary" id="notification-bell" type="button" aria-label="Notifications">${icon('bell')} <span id="notification-count" hidden>0</span></button>`;
    links += user
        ? `<button class="button secondary" type="button" id="logout">${icon('log-out')} Déconnexion</button>`
        : `<button class="button secondary" type="button" id="login">${icon('user-round')} Connexion</button>`;
    byId('main-nav').innerHTML = links;
    byId('notification-bell')?.addEventListener('click',openNotifications);
    refreshNotifications();
    byId('login')?.addEventListener('click', () => authenticate('PATIENT'));
    byId('logout')?.addEventListener('click', async () => {
        try {
            await api('/session', { method: 'DELETE' });
            state.user = null;
            state.visits = [];
            state.schedule = [];
            state.booking = null;
            notify('Vous êtes déconnecté.');
            if (route() === 'accueil') await showRoute();
            else location.hash = 'accueil';
        } catch (error) {
            notify(message(error));
        }
    });
    icons();
}

async function showRoute() {
    const sequence = ++routeSequence;
    const page = route();
    if(state.user?.role==='DENTIST'||page==='dentiste'){location.replace('/dentist.html');return;}
    navigation();
    const chat=page==='assistant' && state.user?.role==='PATIENT';
    document.body.classList.toggle('assistant-active',chat);
    byId('ai-panel').hidden=!chat;
    if(chat){
        byId('patient-view').hidden=true;byId('visits-view').hidden=true;
        if(!byId('ai-log').children.length)aiBubble("Bonjour ! Quelle spécialité recherchez-vous, dans quelle ville et à quel moment ?");
        return;
    }
    if(page==='assistant'){location.hash='accueil';if(!state.user)authenticate('PATIENT');return;}
    const patientVisits = page === 'mes-rendez-vous' && state.user?.role === 'PATIENT';
    const dentistWorkspace = page === 'dentiste' && state.user?.role === 'DENTIST';
    byId('patient-view').hidden = patientVisits || dentistWorkspace;
    byId('visits-view').hidden = !patientVisits;

    if (patientVisits || dentistWorkspace) {
        window.scrollTo(0, 0);
        if (dentistWorkspace) {
            await dentistDashboard(sequence);
        } else {
            await patientDashboard(sequence);
        }
        return;
    }
    if (page === 'dentiste' || page === 'mes-rendez-vous') {
        if (state.user) {
            notify('Cette page est réservée à l’autre espace.');
            location.hash = state.user.role === 'DENTIST' ? 'dentiste' : 'mes-rendez-vous';
            return;
        }
        authenticate(page === 'dentiste' ? 'DENTIST' : 'PATIENT', { fromRoute: true });
    }
    await loadDirectory();
    if (page === 'recherche' && sequence === routeSequence) {
        byId('recherche').scrollIntoView({ block: 'start' });
    } else if (page === 'accueil') {
        window.scrollTo(0, 0);
    }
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
        if(user.role==='DENTIST'){location.replace('/dentist.html');return;}
        if(user.role!=='PATIENT'){await api('/session',{method:'DELETE'});throw Error('Compte patient requis.');}
        state.user = user;
        byId('dialog').onclose = null;
        byId('dialog').close();
        notify(`Bonjour, ${user.name}.`);
        if (after && user.role === 'PATIENT') {
            navigation();
            await after();
        } else {
            const target = user.role === 'DENTIST' ? 'dentiste' : 'mes-rendez-vous';
            if (route() === target) await showRoute();
            else location.hash = target;
        }
    });
}

function slotButtons(slots) {
    return `<div class="slot-grid">${slots.map(slot => `
        <button class="button secondary" type="button" data-slot="${slot.id}">
            <strong>${escapeHtml(time(slot.startsAt))}</strong><small>${escapeHtml(day(slot.startsAt))}</small>
        </button>`).join('')}</div>`;
}

async function booking(dentist, visit = null) {
    if (state.user?.role === 'DENTIST') { notify('Connectez-vous à un compte patient pour réserver.'); return; }
    if (!dentist) { notify('Ce médecin est indisponible.'); return; }
    const context={dentist,visit,slots:[],date:'',month:today().slice(0,7),phase:'selection',refresh:0};
    state.booking=context;
    openDialog(visit?'Déplacer le rendez-vous':'Choisir un créneau',dentist.name+' · '+dentist.specialty,
        '<div id="patient-calendar" aria-label="Calendrier des disponibilités"></div><p class="booking-legend">Vert : disponible · Gris : complet (sélectionnable pour la liste d’attente)</p><div class="recommended-box"><h3 id="booking-day-title">Choisissez une journée</h3><div id="day-slots" aria-live="polite">Chargement des disponibilités…</div></div><button type="button" class="button secondary" id="booking-refresh">Actualiser les disponibilités</button>',
        ()=>{if(state.booking===context)state.booking=null;});
    const refresh=async()=>{
        const seq=++context.refresh;
        byId('booking-refresh').disabled=true;
        try{
            const slots=await api('/dentists/'+dentist.id+'/slots');
            if(state.booking!==context||context.phase!=='selection'||seq!==context.refresh)return;
            context.slots=slots.filter(s=>new Date(s.startsAt).getTime()>Date.now()&&s.startsAt.slice(0,10)>=today());
            const dates=[...new Set(context.slots.map(s=>s.startsAt.slice(0,10)))].sort();
            if(!context.date) {context.date=dates[0]||today();context.month=context.date.slice(0,7);}
            renderPatientCalendar(context);renderDay(context);
        }catch(e){if(state.booking===context&&context.phase==='selection'){context.slots=[];context.date='';renderPatientCalendar(context);byId('day-slots').textContent='Disponibilités indisponibles. Veuillez actualiser.';dialogError(e);}}
        finally{if(state.booking===context&&byId('booking-refresh'))byId('booking-refresh').disabled=false;}
    };
    byId('booking-refresh').onclick=refresh;
    await refresh();
}
function renderPatientCalendar(context){
    const root=byId('patient-calendar');if(!root)return;
    if(context.month<today().slice(0,7))context.month=today().slice(0,7);
    const [year,month]=context.month.split('-').map(Number),first=new Date(Date.UTC(year,month-1,1)),offset=(first.getUTCDay()+6)%7,days=new Date(Date.UTC(year,month,0)).getUTCDate();
    const counts=new Map();for(const s of context.slots){const d=s.startsAt.slice(0,10);counts.set(d,(counts.get(d)||0)+1);}
    const limit=new Date(Date.parse(today()+'T00:00:00Z')+59*86400000).toISOString().slice(0,7);
    root.innerHTML='<div class="booking-calendar-heading"><button type="button" class="button secondary" id="booking-prev" aria-label="Mois précédent">‹</button><strong>'+new Intl.DateTimeFormat('fr-FR',{month:'long',year:'numeric',timeZone:'UTC'}).format(first)+'</strong><button type="button" class="button secondary" id="booking-next" aria-label="Mois suivant">›</button></div><div class="booking-calendar-grid">'+['Lun','Mar','Mer','Jeu','Ven','Sam','Dim'].map(x=>'<span>'+x+'</span>').join('')+'<span></span>'.repeat(offset)+Array.from({length:days},(_,i)=>{const d=context.month+'-'+String(i+1).padStart(2,'0'),n=counts.get(d)||0;return '<button type="button" data-booking-date="'+d+'" aria-pressed="'+(d===context.date)+'" aria-label="'+d+' : '+n+' créneaux libres" '+(d<today()||d>new Date(Date.parse(today()+'T00:00:00Z')+59*86400000).toISOString().slice(0,10)?'disabled':'')+'>'+ (i+1)+'</button>';}).join('')+'</div>';
    for(const [id,delta] of [['booking-prev',-1],['booking-next',1]]){const b=byId(id);b.disabled=delta<0?context.month<=today().slice(0,7):context.month>=limit;b.onclick=()=>{const next=new Date(Date.UTC(year,month-1+delta,1)).toISOString().slice(0,7);if(next<today().slice(0,7)||next>limit)return;context.month=next;renderPatientCalendar(context);};}
    root.querySelectorAll('[data-booking-date]').forEach(b=>b.onclick=()=>{if(b.disabled||b.dataset.bookingDate<today())return;context.date=b.dataset.bookingDate;renderPatientCalendar(context);renderDay(context);});
}
async function renderDay(context){
    if(!byId('booking-day-title')||state.booking!==context)return;
    const requestedDate=context.date;
    const slots=context.slots.filter(s=>s.startsAt.slice(0,10)===requestedDate&&new Date(s.startsAt).getTime()>Date.now());
    byId('booking-day-title').textContent=requestedDate?formatLongDay.format(new Date(requestedDate+'T00:00:00Z'))+' · '+slots.length+' créneau(x) libre(s)':'Choisissez une journée';
    if(slots.length){
        byId('day-slots').innerHTML=['Matin','Après-midi'].map((label,i)=>{const group=slots.filter(s=>(Number(s.startsAt.slice(11,13))<12)===(i===0));return group.length?'<h4>'+label+'</h4>'+slotButtons(group):'';}).join('');
        return;
    }
    if(!requestedDate){byId('day-slots').innerHTML='<p>Sélectionnez une date dans le calendrier, même si elle est grisée.</p>';return;}
    byId('day-slots').innerHTML='<p>Vérification de cette journée…</p>';
    try{
        const result=await api('/dentists/'+context.dentist.id+'/waiting-day?date='+encodeURIComponent(requestedDate));
        if(state.booking!==context||context.date!==requestedDate||!byId('day-slots'))return;
        if(result.full&&!context.visit){
            byId('day-slots').innerHTML='<p>Tous les créneaux de cette journée sont réservés.</p><button class="button primary" type="button" id="join-waiting">Rejoindre la liste d’attente</button>';
            byId('join-waiting').onclick=()=>joinWaitingList(context,requestedDate);
        } else {
            byId('day-slots').innerHTML='<p>'+(result.hasSlots?'Aucun créneau disponible pour vous sur cette journée.':'Aucun horaire de consultation prévu sur cette journée.')+'</p>';
        }
    }catch(e){if(state.booking===context&&context.date===requestedDate)byId('day-slots').textContent=message(e);}
}
async function joinWaitingList(context,date){
    if(state.user?.role!=='PATIENT'){
        authenticate('PATIENT',{after:()=>joinWaitingList(context,date)});
        return;
    }
    const b=byId('join-waiting');if(b)b.disabled=true;
    try{
        await api('/waiting-list',{method:'POST',body:{dentistId:context.dentist.id,date}});
        state.booking=null;byId('dialog').close();
        notify('Inscription confirmée. Vous serez averti(e) dans l’application si un créneau se libère.');
        location.hash='mes-rendez-vous';
    }catch(e){if(byId('dialog').open)dialogError(e);else notify(message(e));}
    finally{if(b)b.disabled=false;}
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
    if(new Date(slot.startsAt).getTime()<=Date.now()){notify('Ce créneau est déjà passé. Choisissez un autre créneau.');return;}
    if (state.user?.role !== 'PATIENT') {
        authenticate('PATIENT', { register: !state.user, after: () => confirmBooking(context, slot) });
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
        const fresh=await api('/dentists/'+context.dentist.id+'/slots');
        if(!fresh.some(s=>Number(s.id)===Number(slot.id)))throw new Error('Ce créneau n’est plus disponible. Choisissez un autre créneau.');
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
        await renderWaitingList(sequence);
    } catch (error) {
        if (sequence !== routeSequence) return;
        if (error.status === 401) {
            state.user = null;
            await showRoute();
        } else loading('patient-visits', message(error));
    }
}


async function renderWaitingList(sequence){
    try{
        const waiting=await api('/waiting-list');
        if(sequence!==routeSequence)return;
        const section=document.createElement('section');section.className='panel waiting-list-panel';
        section.innerHTML='<h2>Mes listes d’attente</h2>'+
        (waiting.filter(w=>['WAITING','OFFERED'].includes(w.status)).length?
          waiting.filter(w=>['WAITING','OFFERED'].includes(w.status)).map(w=>{
            const dentist=state.dentists.find(d=>Number(d.id)===Number(w.dentist_id));
            const offered=w.status==='OFFERED';
            return '<article class="waiting-entry"><strong>'+escapeHtml(dentist?.name||'Médecin')+' · '+escapeHtml(w.requested_date)+'</strong>'+
               '<p>'+(offered?'Un créneau est disponible : '+escapeHtml(w.starts_at||'')+' · confirmez avant '+escapeHtml(w.expires_at||'expiration'):'En attente · position '+escapeHtml(w.position))+'</p>'+
               (offered?'<button class="button primary" data-wait-confirm="'+w.id+'">Confirmer ce créneau</button> ':'')+
               '<button class="button secondary" data-wait-cancel="'+w.id+'">Quitter la liste</button></article>';
          }).join(''):'<p class="empty">Aucune inscription active.</p>');
        byId('patient-visits').append(section);
        section.addEventListener('click',async e=>{
            const confirm=e.target.closest('[data-wait-confirm]'),cancel=e.target.closest('[data-wait-cancel]');
            if(!confirm&&!cancel)return;
            const target=confirm||cancel;target.disabled=true;
            try{
                if(confirm)await api('/waiting-list/'+confirm.dataset.waitConfirm+'/confirm',{method:'POST'});
                else await api('/waiting-list/'+cancel.dataset.waitCancel,{method:'DELETE'});
                notify(confirm?'Votre rendez-vous a été confirmé.':'Inscription annulée.');
                await patientDashboard(routeSequence);await refreshNotifications();
            }catch(err){notify(message(err));target.disabled=false;}
        });
    }catch(e){notify('Liste d’attente indisponible : '+message(e));}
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
    loading('agenda-content', 'Chargement de l’agenda…');
    try {
        const [visits, slots] = await Promise.all([api('/visits'), api('/schedule')]);
        if (sequence !== routeSequence) return;
        state.visits = visits;
        state.schedule = slots;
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

function renderAgenda() {
    const date = byId('agenda-date').value;
    const isSchedule = state.tab === 'slots';
    byId('agenda-title').textContent = isSchedule ? 'Créneaux de consultation' : 'Consultations programmées';
    byId('agenda-note').textContent = isSchedule ? 'Les créneaux libres apparaissent dans l’espace patient.' : 'Consultez les réservations de votre agenda.';
    document.querySelectorAll('[data-tab]').forEach(tab => tab.setAttribute('aria-pressed', String(tab.dataset.tab === state.tab)));
    if (!isSchedule) {
        const visits = state.visits.filter(visit => date ? visit.startsAt.startsWith(date) : upcoming(visit));
        byId('agenda-content').innerHTML = visitsTable(visits, true);
        return;
    }
    const slots = state.schedule.filter(slot => !date || slot.startsAt.startsWith(date));
    if (!slots.length) {
        loading('agenda-content', 'Aucun créneau pour cette période.');
        return;
    }
    byId('agenda-content').innerHTML = `<div class="table-wrap"><table>
        <thead><tr><th scope="col">Date</th><th scope="col">Heure</th><th scope="col">État</th><th scope="col">Actions</th></tr></thead>
        <tbody>${slots.map(slot => `<tr><td>${escapeHtml(day(slot.startsAt))}</td><td>${escapeHtml(time(slot.startsAt))}</td>
            <td><span class="status ${slot.booked ? 'neutral' : ''}">${slot.booked ? 'Réservé' : 'Libre'}</span></td>
            <td>${slot.booked ? '—' : `<button class="button danger" type="button" data-delete-slot="${slot.id}">Retirer</button>`}</td></tr>`).join('')}
        </tbody></table></div>`;
}

function addAvailability() {
    openDialog('Ajouter des horaires', 'Une plage est divisée en créneaux de 30 minutes.',
        `<form id="availability-form" class="stack">
            <label>Date<input type="date" name="date" min="${today()}" value="${tomorrow()}" required></label>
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
byId('search-form').addEventListener('submit', event => { event.preventDefault(); renderDirectory(); });
document.querySelectorAll('[data-tab]').forEach(tab => tab.addEventListener('click', () => {
    state.tab = tab.dataset.tab;
    renderAgenda();
}));
byId('dentists').addEventListener('click', event => {
    const id = event.target.closest('[data-book]')?.dataset.book;
    if (id) booking(state.dentists.find(dentist => dentist.id === Number(id)));
});
byId('dialog-content').addEventListener('click', event => {
    const id = event.target.closest('[data-slot]')?.dataset.slot;
    const context = state.booking;
    if (id && context) {
        const slot = context.slots.find(candidate => candidate.id === Number(id));
        if (slot) confirmBooking(context, slot);
    }
});
byId('patient-visits').addEventListener('click', event => {
    const button = event.target.closest('[data-move], [data-cancel]');
    if (!button) return;
    const visit = state.visits.find(item => item.id === Number(button.dataset.move || button.dataset.cancel));
    if (!visit) return;
    if (button.dataset.cancel) confirmCancellation(visit);
    else {
        const dentist = state.dentists.find(item => item.id === visit.dentistId);
        if (dentist) booking(dentist, visit);
    }
});
window.addEventListener('hashchange', showRoute);

(async () => {
    try {
        const session = await api('/session');
        state.user = session.user?.id ? session.user : null;
    } catch (error) {
        notify(message(error));
    }
    await showRoute();
})();


function syncAssistant(){
 const id=state.user?.role==="PATIENT"?state.user.id:null;
 if(aiOwner!==id){aiOwner=id;aiGeneration++;byId("ai-log").replaceChildren();byId("ai-message").value="";aiCriteria={};byId("ai-panel").hidden=true;byId("ai-launch").setAttribute("aria-expanded","false");}
 byId("ai-launch").hidden=!id;
}
function aiBubble(text,kind="bot"){const n=document.createElement("p");n.className="ai-bubble "+kind;n.textContent=text;byId("ai-log").append(n);n.scrollIntoView({block:"nearest"});}
byId("ai-launch").onclick=()=>{location.hash="assistant";};
byId("ai-close").onclick=()=>{location.hash="accueil";};

const aiNorm=s=>String(s||"").normalize("NFD").replace(/[\u0300-\u036f]/g,"").toLowerCase().trim();
const aiCityGroups=[["casa","casablanca","dar beida","dar el beida"],["fes","fez"],["marrakech","marrakesh","kech"],["tanger","tangier"],["tetouan","tetuan"],["meknes","meknes"],["rabat","rbat"],["agadir"],["oujda"],["kenitra","knitra"],["sale"],["temara"],["mohammedia"],["el jadida","jadida"],["safi"],["beni mellal"],["khouribga"],["nador"],["al hoceima","hoceima"],["larache"],["ksar el kebir"],["settat"],["berrechid"],["taza"],["essaouira"],["ouarzazate"],["errachidia"],["ifrane"],["azrou"],["chefchaouen","chaouen"],["asilah"],["martil"],["fnideq"],["mdiq","m diq"],["dakhla"],["laayoune"],["guelmim"],["taroudant"],["tiznit"],["tinghir"],["zagora"],["midelt"],["sidi kacem"],["sidi slimane"],["khemisset"],["taourirt"],["berkane"],["fquih ben salah"],["azilal"],["youssoufia"],["chichaoua"],["bouznika"],["benslimane"],["skhirat"],["sidi ifni"],["tan tan"],["smara"]];
const aiSpecialtyGroups=[["ortho","orthodontie","orthodontiste","orthodont"],["paro","parodontie","parodontiste","parodontologie","parodontologue"],["endo","endodontie","endodontiste"],["pedo","pedodontie","pedodontiste","dentiste enfant"],["implanto","implantologie","implantologue"],["dentiste","dentisterie","dentaire","medecine dentaire","chirurgie dentaire","chirurgien dentiste","omnipratique","odontologie","odontologue"],["cardio","cardiologie","cardiologue"],["dermato","dermatologie","dermatologue","derma","dermat"],["pediatre","pediatrie","pedia"],["gyneco","gynecologie","gynecologue"],["ophtalmo","ophtalmologie","ophtalmologue"],["orl","oto rhino laryngologie"],["generaliste","medecine generale","medecin generaliste"],["neuro","neurologie","neurologue"],["gastro","gastro enterologie","gastro enterologue"],["rhumato","rhumatologie","rhumatologue"],["orthopedie","orthopediste"]];
const aiWords=s=>aiNorm(s).replace(/[^a-z0-9]+/g," ").trim();
const aiHas=(s,w)=>(" "+aiWords(s)+" ").includes(" "+aiWords(w)+" ");
const aiGroup=s=>aiSpecialtyGroups.find(g=>g.some(w=>aiHas(s,w)));
const aiDistance=(a,b)=>{let prev=Array.from({length:b.length+1},(_,i)=>i);for(let i=1;i<=a.length;i++){let row=[i];for(let t=1;t<=b.length;t++)row[t]=Math.min(row[t-1]+1,prev[t]+1,prev[t-1]+(a[i-1]===b[t-1]?0:1));prev=row;}return prev[b.length];};
const aiTypoScore=(q,alias)=>{const a=aiWords(alias),words=aiWords(q).split(" "),n=a.split(" ").length;if(a.length<5)return Infinity;let best=Infinity;for(let i=0;i+n<=words.length;i++){const w=words.slice(i,i+n).join(" "),d=aiDistance(w,a);if(d<=(a.length>=8?2:1))best=Math.min(best,d);}return best;};
const aiSpecialtyAliases=s=>{const w=aiWords(s),out=new Set([w,...(aiGroup(s)||[])]);for(const [from,to] of [["ologie","ologue"],["ologue","ologie"],["iatrie","iatre"],["iatre","iatrie"],["pedie","pediste"],["pediste","pedie"],["urgie","urgien"],["urgien","urgie"]]){if(w.endsWith(from)){const v=w.slice(0,-from.length)+to;out.add(v);if(to==="urgien")out.add(v+"ne");}}return [...out].filter(Boolean);};
const aiSameSpecialty=(a,b)=>aiNorm(a)===aiNorm(b)||!!(aiGroup(a)&&aiGroup(a)===aiGroup(b))||aiSpecialtyAliases(b).some(w=>aiHas(a,w));
byId("ai-form").onsubmit=async e=>{
 e.preventDefault();const generation=aiGeneration,input=byId("ai-message"),question=input.value.trim(),button=e.currentTarget.querySelector("button");if(!question)return;
 aiBubble(question,"human");input.value="";button.disabled=true;button.textContent="Recherche…";
 const pending=document.createElement("p");pending.className="ai-thinking";pending.setAttribute("role","status");pending.textContent="L’assistant réfléchit…";byId("ai-log").append(pending);
 try{
 const greeting=aiNorm(question).replace(/[!?.,]+/g,"").trim();
 if(/^(bonjour|bonsoir|salut|hello|coucou|salam|salam alaykoum|bonjour ca va|salut ca va)$/.test(greeting)){aiBubble("Bonjour ! 😊 Je suis votre assistant médical Appointe. Comment puis-je vous aider aujourd’hui ?");return;}
 if(/^(merci|merci beaucoup|super merci)$/.test(greeting)){aiBubble("Avec plaisir ! Je reste disponible pour vous aider.");return;}
 if(/^(au revoir|a bientot|bonne journee)$/.test(greeting)){aiBubble("À bientôt ! Prenez soin de vous.");return;}
 if(/^(ca va|comment vas tu|comment allez vous)$/.test(greeting)){aiBubble("Très bien, merci ! Comment puis-je vous aider ?");return;}
 if(/^(aide|que peux tu faire|comment ca marche)$/.test(greeting)){aiBubble("Je peux vous aider à trouver un médecin par spécialité et ville, consulter ses disponibilités et réserver un rendez-vous.");return;}
 const doctors=await api("/dentists");if(generation!==aiGeneration)return;state.dentists=doctors;
 const q=aiNorm(question);
 const flexible=/\b(?:ce qui est disponible|ce qui est libre|peu importe|n importe ou|toutes les villes|sans preference|premier disponible|au plus vite|comme vous voulez)\b/.test(aiWords(q));
 if(/nouvelle recherche|recommencer/.test(q))aiCriteria={};
 if(flexible){delete aiCriteria.city;delete aiCriteria.date;delete aiCriteria.time;}
 let intent=null, recognized=false, specialtyRecognized=false;

 for(const field of ["city","specialty","name"]){
 const values=[...new Set(doctors.map(d=>d[field]))].filter(Boolean).sort((a,b)=>b.length-a.length);
 const exact=values.find(v=>aiHas(q,v)||(field==="specialty"&&aiSameSpecialty(q,v))||(field==="city"&&aiCityGroups.some(g=>g.some(w=>aiHas(v,w))&&g.some(w=>aiHas(q,w)))));
 const candidates=values.map(v=>({v,score:Math.min(...[v,...(field==="specialty"?aiSpecialtyAliases(v):[])].map(alias=>aiTypoScore(q,alias)))})).filter(x=>Number.isFinite(x.score)).sort((a,b)=>a.score-b.score);
 const match=exact||((!intent?.[field]&&candidates.length&&(!candidates[1]||candidates[0].score<candidates[1].score))?candidates[0].v:null);
 if(match){aiCriteria[field]=match;recognized=true;if(field==="specialty")specialtyRecognized=true;}
 }
 const mentionedCity=aiCityGroups.find(g=>g.some(w=>aiHas(q,w)));
 if(mentionedCity){aiCriteria.city=doctors.find(d=>mentionedCity.some(w=>aiHas(d.city,w)))?.city||mentionedCity[0];recognized=true;}
 const mentionedSpecialty=aiGroup(q);
 if(mentionedSpecialty&&!aiSpecialtyGroups.slice(0,6).includes(mentionedSpecialty)){aiCriteria.specialty=mentionedSpecialty[1]||mentionedSpecialty[0];specialtyRecognized=true;recognized=true;delete aiCriteria.name;}
 if(specialtyRecognized&&!aiHas(q,aiCriteria.name||"__none__"))delete aiCriteria.name;
 if(!intent?.date&&/demain|aujourd.hui|lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche|\d{4}-\d{2}-\d{2}/.test(q))aiCriteria.date=question;
 if(!intent?.time&&/matin|soir|apres.midi|\d{1,2}\s*h|\d{1,2}:\d{2}/.test(q))aiCriteria.time=question;
 if(!flexible&&((!recognized&&!/demain|aujourd.hui|lundi|mardi|mercredi|jeudi|vendredi|samedi|dimanche|matin|soir|apres.midi|\d{1,2}\s*h|\d{1,2}:\d{2}|\d{4}-\d{2}-\d{2}|nouvelle recherche|recommencer|peu importe|dentaire|dentiste|dentisterie|odontologie/.test(q))||(!specialtyRecognized&&!/\bmedecins?\b/.test(q)&&/\b(?:un|une|voir|consulter|cherche|recherche|specialiste)\b/.test(q)&&!/\b(?:dentaire|dentiste|dentisterie|odontologie)\b/.test(q)))){

 try{intent=await api("/assistant",{method:"POST",body:{doctorId:0,message:question,cities:[...new Set([...doctors.map(d=>d.city).filter(Boolean),...aiCityGroups.map(g=>g[0])])],specialties:[...new Set(doctors.map(d=>d.specialty).filter(Boolean))]}});}catch(e){}
 if(generation!==aiGeneration)return;
 if(intent?.ai){
 if(intent.city)aiCriteria.city=intent.city;
 if(intent.specialty&&!specialtyRecognized)aiCriteria.specialty=intent.specialty;
 if(intent.date)aiCriteria.date=intent.date;
 if(intent.time)aiCriteria.time=intent.time;
 if(!aiCriteria.specialty&&!aiCriteria.city&&intent.reply&&!intent.city&&!intent.specialty&&!intent.date&&!intent.time&&!aiCityGroups.some(g=>g.some(w=>aiHas(q,w)))&&!/\b(dentaire|dentiste|dentisterie|dents|odontologie)\b/.test(q)){aiBubble(intent.reply);return;}
 }

 }
 if(!aiCriteria.specialty&&/\b(dentaire|dentiste|dentisterie|dents|odontologie)\b/.test(q)){
 const dental= [...new Set(doctors.map(d=>d.specialty).filter(s=>s&&(/dent|odont|implanto|parodont|endodont/i.test(aiNorm(s))||aiSpecialtyGroups.slice(0,6).includes(aiGroup(s)))))];
 if(dental.length===1)aiCriteria.specialty=dental[0];
 else if(dental.length>1){aiBubble("Voici les spécialités dentaires disponibles : "+dental.join(", ")+". Laquelle souhaitez-vous ?");return;}
 else {aiBubble("Aucune spécialité dentaire n’est actuellement enregistrée. Spécialités disponibles : "+[...new Set(doctors.map(d=>d.specialty).filter(Boolean))].join(", ")+".");return;}
 }
 const allDoctors=/\b(?:tous|toutes|tout|liste|quels|quelles)\b/.test(q)&&/\b(?:medecins?|docteurs?|specialites?)\b/.test(q);
 if(allDoctors){delete aiCriteria.specialty;delete aiCriteria.name;}
 
 const matches=doctors.filter(d=>["city","specialty","name"].every(k=>!aiCriteria[k]||(k==="specialty"?aiSameSpecialty(d[k],aiCriteria[k]):(aiNorm(d[k])===aiNorm(aiCriteria[k])||(k==="city"&&aiCityGroups.some(g=>g.some(w=>aiHas(d[k],w))&&g.some(w=>aiHas(aiCriteria[k],w))))))));
 if(!matches.length){
 const specialties=[...new Set(doctors.map(d=>d.specialty).filter(Boolean))];
 const alternatives=doctors.filter(d=>!aiCriteria.specialty||aiSameSpecialty(d.specialty,aiCriteria.specialty));
 const cities=[...new Set(alternatives.map(d=>d.city).filter(Boolean))];
 aiBubble("Aucun médecin actif ne correspond à votre recherche"+(aiCriteria.specialty?" en "+aiCriteria.specialty:"")+(aiCriteria.city?" à "+aiCriteria.city:"")+". "+(cities.length?"Villes où ces médecins exercent : "+cities.join(", ")+".":"Spécialités enregistrées : "+(specialties.join(", ")||"aucune")+".")+" Vous pouvez choisir une autre spécialité ou ville.");
 return;
 }
 const explicitDate=q.match(/\b(\d{1,2})\s+(janvier|fevrier|mars|avril|mai|juin|juillet|aout|septembre|octobre|novembre|decembre)(?:\s+(\d{4}))?\b/);
 if(explicitDate){
   const months=["janvier","fevrier","mars","avril","mai","juin","juillet","aout","septembre","octobre","novembre","decembre"];
   const year=Number(explicitDate[3]||today().slice(0,4)),month=months.indexOf(explicitDate[2])+1,day=Number(explicitDate[1]);
   const parsed=new Date(Date.UTC(year,month-1,day));
   if(parsed.getUTCMonth()!==month-1||parsed.getUTCDate()!==day){aiBubble("Cette date est invalide.");return;}
   aiCriteria.date=parsed.toISOString().slice(0,10);
 }
 const request=[aiCriteria.date,aiCriteria.time].filter(Boolean).join(" ")||"prochains créneaux";
 const results=await Promise.allSettled(matches.map(d=>api("/assistant",{method:"POST",body:{doctorId:Number(d.id),message:request}})));
 if(generation!==aiGeneration)return;
 let count=0,failed=0;
 const ranked=results.map((r,i)=>({r,i,first:r.status==="fulfilled"?r.value.slots?.[0]?.startsAt:null})).sort((a,b)=>String(a.first||"9999").localeCompare(String(b.first||"9999")));
 ranked.forEach(({r,i})=>{if(r.status!=="fulfilled"){failed++;return;}const d=matches[i],slots=r.value.slots||[];if(!slots.length)return;count+=slots.length;aiBubble(d.name+" · "+d.specialty+" · "+d.city);
 for(const slot of slots){const b=document.createElement("button");b.type="button";b.className="button secondary ai-slot";b.textContent=formatDateTime(slot.startsAt)+" · Réserver";b.onclick=()=>{if(generation!==aiGeneration)return;const context={dentist:d,visit:null,slots:[slot]};state.booking=context;confirmBooking(context,slot);};byId("ai-log").append(b);}
 });
 let offered=0;
 const fullChecks=await Promise.allSettled(results.map(async(r,i)=>{
   if(r.status!=="fulfilled"||r.value.slots?.length||!r.value.date)return null;
   const d=matches[i],date=r.value.date;
   const status=await api("/dentists/"+d.id+"/waiting-day?date="+encodeURIComponent(date));
   return status.full?{d,date}:null;
 }));
 if(generation!==aiGeneration)return;
 for(const check of fullChecks){
   if(check.status==="rejected"){failed++;continue;}
   if(!check.value)continue;
   const {d,date}=check.value;offered++;
   aiBubble(d.name+" : tous les créneaux du "+date.split("-").reverse().join("/")+" sont réservés. Souhaitez-vous rejoindre la liste d’attente ?");
   const b=document.createElement("button");b.type="button";b.className="button secondary ai-slot";b.textContent="Rejoindre la liste d’attente";
   b.onclick=async()=>{
     if(generation!==aiGeneration||state.user?.role!=="PATIENT")return;
     b.disabled=true;
     try{
       await api("/waiting-list",{method:"POST",body:{dentistId:Number(d.id),date}});
       if(generation!==aiGeneration)return;
       b.textContent="Inscription enregistrée";
       aiBubble("Vous êtes inscrit(e). Vous recevrez une notification dans l’application si un créneau se libère.");
     }catch(e){if(generation===aiGeneration){aiBubble(message(e));b.disabled=false;}}
   };
   byId("ai-log").append(b);
 }
 if(!count&&!offered)aiBubble(failed?"Impossible de vérifier toutes les disponibilités. Réessayez.":"Aucun créneau libre pour ces critères. Essayez une autre date.");
 else if(count)aiBubble("Choisissez un créneau pour confirmer votre réservation."+ (failed?" Certains médecins n’ont pas pu être vérifiés.":""));
 else aiBubble("Vous pouvez aussi choisir une autre date.");
 }catch(e){if(generation===aiGeneration)aiBubble(message(e));}finally{pending.remove();button.disabled=false;button.textContent="Envoyer";}
};

async function refreshNotifications(){
    const owner=state.user?.id;
    if(state.user?.role!=='PATIENT'||!byId('notification-count'))return;
    try{
        const notices=await api('/notifications');
        if(state.user?.id!==owner)return;
        const count=byId('notification-count');
        if(count){const n=notices.filter(x=>!x.read).length;count.textContent=n;count.hidden=!n;}
    }catch(e){/* Notification outage must not block bookings. */}
}
async function openNotifications(){
    const owner=state.user?.id;
    try{
        const notices=await api('/notifications');
        if(state.user?.id!==owner)return;
        openDialog('Notifications','Vos confirmations et rappels de rendez-vous.',
            notices.length?notices.map(n=>`<article class="notification-item ${n.read?'':'unread'}"><strong>${escapeHtml(n.title)}</strong><p>${escapeHtml(n.detail)}</p><small>${escapeHtml(formatDateTime(n.createdAt))}</small></article>`).join('')+'<button id="notifications-read" class="button primary" type="button">Tout marquer comme lu</button>':'<p class="empty">Aucune notification.</p>');
        byId('notifications-read')?.addEventListener('click',async()=>{
            try{await api('/notifications/read',{method:'POST'});await refreshNotifications();await openNotifications();}catch(e){notify(message(e));}
        });
    }catch(e){notify(message(e));}
}
setInterval(refreshNotifications,15000);
