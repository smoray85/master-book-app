'use strict';
{
// The Claude book app, where notes are turned into changes.
const BOOKAPP='https://claude.ai/artifact/UavakPRYsp9U2YgqHxCtJz';
const $=i=>document.getElementById(i),main=$('main'),dlg=$('dlg');
const h=s=>String(s??'').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const J=(s,d)=>{try{return JSON.parse(s)}catch{return d}};
const COL=[['#d8352a','#fff'],['#2447c8','#fff'],['#5b1f5e','#fff'],['#12593f','#fff'],['#f58fb0','#231331'],['#58b5e8','#231331'],['#fff4dc','#231331']];
const cloth=b=>{const c=COL[Math.abs(b.color||0)%COL.length];return `background:${c[0]};color:${c[1]}`};
const I={play:'<svg viewBox="0 0 24 24"><path d="M7 4v16l13-8z"/></svg>',pause:'<svg viewBox="0 0 24 24"><path d="M6 4h4v16H6zM14 4h4v16h-4z"/></svg>',back:'<svg viewBox="0 0 24 24"><path d="M6 5h3v14H6zM20 5v14l-10-7z"/></svg>',next:'<svg viewBox="0 0 24 24"><path d="M15 5h3v14h-3zM4 5v14l10-7z"/></svg>',mark:'<svg viewBox="0 0 24 24"><path d="M6 2h12v20l-6-5-6 5z"/></svg>'};
let S=J(Native.state(),{}),B=J(Native.library(),[]),N=J(Native.notes(),[]),V={s:'books'},paras=[],shown='',notesSig='';

let tt;const toast=(m,ms=5000)=>{const t=$('toast');t.textContent=m;t.hidden=false;clearTimeout(tt);tt=setTimeout(()=>t.hidden=true,ms)};
const book=id=>B.find(b=>b.id===id),chap=(b,id)=>b?.chapters.find(c=>c.id===id);
const SOUNDS={soft:['Soft chime',{caught:[[330,160,.16]],ready:[[523,150,.2],[659,260,.2]]}],wood:['Quiet knock',{caught:[[180,70,.35]],ready:[[240,70,.35],[240,90,.35]]}],low:['Low hum',{caught:[[196,200,.2]],ready:[[262,380,.24]]}],bell:['Small bell',{caught:[[784,120,.08]],ready:[[1047,420,.12]]}],off:['No sound, buzz only',{caught:[],ready:[]}]};
const mySound=()=>Object.keys(SOUNDS).find(k=>JSON.stringify(SOUNDS[k][1])===S.sounds)||'soft';
const KEYS={tap:'One press',double:'Two quick presses',hold:'Press and hold',next:'Next track press',prev:'Previous track press',ff:'Fast forward press',rew:'Rewind press',stop:'Stop press',rec:'Record press'};
const DO={mark:'Make a marker',toggle:'Pause or play',listen:'Pause, then listen for a marker',back:'Go back a paragraph',next:'Skip to the next paragraph',none:'Nothing'};
const does=k=>k==='tap'?(S.tapnote?'listen':'toggle'):J(S.keys||'{}',{})[k]||(k==='stop'?'toggle':k==='prev'&&S.eitherside===false?'back':'mark');
let onKey=null;
const mins=w=>{const m=w/150/(S.rate||1);return m<60?Math.max(1,Math.round(m))+' min':(m/60).toFixed(1)+' hours'};
const pull=()=>{const old=new Set(N.map(n=>n.id)),ear=S.hearing;S=J(Native.state(),S);N=J(Native.notes(),N);claim(old);if(ear&&!S.hearing&&pending){const mine=pending;setTimeout(()=>{if(pending===mine)pending=null},2500)}};
const TAGS=['Change','Mistake','Continuity','Pacing','Wording','Love it'],SCOPE={spot:'This paragraph',range:'Several paragraphs',add:'Add something new'};
let meta={},pending=null;try{meta=JSON.parse(localStorage.meta||'{}')}catch{}
const keepMeta=()=>{const m={};for(const n of N)if(meta[n.id])m[n.id]=meta[n.id];meta=m;try{localStorage.meta=JSON.stringify(m)}catch{}};
const full=n=>({...n,...meta[n.id]});
const about=n=>{const m=meta[n.id];if(!m)return'';const a=[m.mode==='add'?'Add after this':m.mode==='range'?`${m.len} paragraphs from here`:'',m.tag&&m.tag!=='Change'?m.tag:''].filter(Boolean);return a.length?a.join(', '):''};
/* a marker made with chosen options, spoken or typed: attach them to the note that just appeared */
function claim(before){if(!pending)return;const n=N.filter(x=>!before.has(x.id)&&x.kind!=='edit').sort((a,b)=>b.at-a.at)[0];if(!n)return;meta[n.id]=pending;pending=null;keepMeta()}
const isNow=()=>S.book===V.book&&S.chapter===V.chapter;

function go(v){V=v;try{sessionStorage.v=JSON.stringify(v)}catch{}render();main.scrollTop=0}
window.goBack=()=>{if(dlg.open){dlg.close();return true}if(V.s==='play'){go({s:'book',book:V.book});scrollToChapter(shown);return true}if(V.s!=='books'){go({s:'books'});return true}return false};

function render(){
  const n=V.s==='play';document.body.classList.toggle('night',n);
  main.innerHTML=({books:vBooks,book:vBook,play:vPlay,notes:vNotes,set:vSet}[V.s]||vBooks)();
  $('tabs').hidden=n;
  $('tabs').innerHTML=[['books','Books'],['notes','Markers'+(open().length?` (${open().length})`:'')],['set','Settings']].map(([k,l])=>`<button data-a="tab" data-id="${k}"${V.s===k||(k==='books'&&V.s==='book')?' aria-current="page"':''}>${l}</button>`).join('');
  if(n)paintPlay(true);paintBars();notesSig=JSON.stringify(N)}
const open=()=>N.filter(x=>!x.sent&&x.book!=='test-story');

function paintBars(){
  const b=book(S.book),c=chap(b,S.chapter),n=V.s==='play',m=$('mini'),k=$('ctl');
  m.hidden=n||!c;if(!m.hidden)m.innerHTML=`<button class="ti" data-a="now"><b>${h(c.title)}</b><span>${S.hearing?'Listening to your note':h(b.title)+', chapter '+c.n}</span></button><button class="pb" data-a="toggle" aria-label="${S.playing?'Pause':'Play'}">${S.playing?I.pause:I.play}</button>`;
  k.hidden=!n;if(n){const p=isNow()&&S.playing,e=isNow()&&S.hearing;k.classList.toggle('ear',e);
    k.innerHTML=`<div class="r"><button data-a="pback" aria-label="Back one paragraph">${I.back}</button><button class="play" data-a="ptoggle" aria-label="${p?'Pause':'Play'}">${p?I.pause:I.play}</button><button data-a="pnext" aria-label="Forward one paragraph">${I.next}</button><button class="mk" data-a="mark">${I.mark}${e?'Done':'Marker'}</button></div>${e?'<p>Listening. Say what you’d change.</p>':'<div class="r2"><button data-a="hand">Edit paragraph</button><button data-a="quick">Say a quick note</button></div>'}`}}

/* books */
function vBooks(){
  const last=[...B].filter(b=>b.last&&chap(b,b.last)).sort((a,b)=>b.lastAt-a.lastAt)[0],groups={};
  for(const b of B)(groups[b.series||'']??=[]).push(b);
  const lc=last&&chap(last,last.last);
  return `<div class="pad"><h1>Master Book</h1>${S.newer?`<div class="card"><h3>A bigger update is ready</h3><p>Version ${h(S.newer)} of the installed app needs one tap to install.</p><button class="red" data-a="install">Install update</button></div>`:''}
${S.mic===false?`<div class="card"><h3>Notes need the microphone</h3><p>Allow it so you can speak changes while you listen.</p><button class="go" data-a="mic">Allow microphone</button></div>`:''}
${last?`<button class="keep" data-a="cont" data-id="${h(last.id)}"><span><span>Keep listening</span><b>${h(lc.title)}</b><span>${h(last.title)}, chapter ${lc.n}</span></span><i>${I.play}</i></button>`:''}
${Object.entries(groups).sort((a,b)=>a[0]?b[0]?a[0].localeCompare(b[0]):-1:1).map(([g,l])=>`<section class="shelf">${g?`<h2>${h(g)}</h2>`:''}<div class="books">${l.map(b=>`<button class="sp" data-a="book" data-id="${h(b.id)}" style="${cloth(b)}" aria-label="${h(b.title)}"><b>${h(b.title)}</b><i>${b.chapters.length}</i></button>`).join('')}</div></section>`).join('')}
<div class="row"><button class="go" data-a="latest">Get update from book app</button><button data-a="add">Add from a file</button></div>
${B.some(b=>b.id!=='test-story')?'':`<div class="card"><h3>Bring in your book</h3><ol><li>Press the button below to open your book app.</li><li>Open the book and go to <b>Chapters</b>.</li><li>Press <b>Send to phone app</b>.</li><li>Come back here. The book appears by itself.</li></ol><button data-a="site">Open my book app</button></div>`}</div>`}
function vBook(){const b=book(V.book);if(!b)return vBooks();const w=b.chapters.reduce((a,c)=>a+c.words,0);
  return `<div class="top" style="${cloth(b)}"><button data-a="tab" data-id="books">Back to books</button><h1>${h(b.title)}</h1><p>${b.chapters.length} chapters, about ${mins(w)}</p></div><div class="sheet"><div class="pad">
<div>${b.chapters.map(c=>{const on=S.book===b.id&&S.chapter===c.id,p=on?S.p:c.p;return `<button class="ch${on?' on':''}" id="c-${h(c.id)}" data-a="listen" data-id="${h(c.id)}"><h3>${c.n}. ${h(c.title)}</h3><span class="soft">${on&&S.playing?'Playing':mins(c.words)}</span>${p>0?`<span class="bar"><div style="width:${Math.min(100,p/c.size*100)}%"></div></span>`:''}</button>`}).join('')}</div>
<div class="row"><button data-a="latest">Get update from book app</button><button class="bare" data-a="remove" data-id="${h(b.id)}">Remove from phone</button></div></div></div>`}
const scrollToChapter=id=>$('c-'+id)?.scrollIntoView({block:'center'});

/* player */
function vPlay(){const b=book(V.book),c=chap(b,V.chapter);if(!c){V={s:'books'};document.body.classList.remove('night');$('tabs').hidden=false;return vBooks()}
  if(shown!==c.id+b.at){paras=J(Native.chapter(b.id,c.id),[]);shown=c.id}
  return `<div class="top"><button data-a="back">Back to chapters</button><p class="soft">${h(b.title)}</p><h1>${c.n}. ${h(c.title)}</h1></div><div id="txt">${paras.map((p,i)=>`<p data-a="para" data-id="${i}">${h(p.replace(/[*_]/g,''))}</p>`).join('')}</div>`}
function paintPlay(jump){const t=$('txt');if(!t)return;const p=isNow()?S.p:chap(book(V.book),V.chapter)?.p||0,el=t.children[p],was=t.querySelector('.on');
  [...t.children].forEach((x,i)=>x.classList.toggle('nt',N.some(n=>!n.sent&&n.book===V.book&&n.chapter===V.chapter&&(n.kind==='edit'?n.text.split(/\n\s*\n/).some(t=>t.trim()===paras[i]):full(n).p===i&&full(n).quote===paras[i]))));
  if(el!==was||jump){was?.classList.remove('on');el?.classList.add('on');if(el&&(p||!jump))el.scrollIntoView({block:'center',behavior:jump||matchMedia('(prefers-reduced-motion:reduce)').matches?'auto':'smooth'})}}

/* notes */
function vNotes(){
  if(!N.length)return `<div class="pad"><h1>Markers</h1><div class="card"><p>No markers yet. While you listen, press and hold your headphone button, wait for the second sound and say what you’d change. Everything you mark collects here.</p></div></div>`;
  const by={};for(const n of N)(by[n.book]??=[]).push(n);
  return `<div class="pad"><h1>Markers</h1>${Object.entries(by).map(([id,l])=>{const b=book(id),o=l.filter(n=>!n.sent),d=l.filter(n=>n.sent),key=n=>[b?.chapters.findIndex(c=>c.id===n.chapter)??0,n.p];const sort=(x,y)=>{const a=key(x),c=key(y);return a[0]-c[0]||a[1]-c[1]};
   const one=n=>{const c=chap(b,n.chapter);if(n.kind==='edit')return `<div class="card"><p class="soft">${c?`Chapter ${c.n}, ${h(c.title)}`:'Chapter not on this phone'}</p><p><b>Edited by hand</b></p><blockquote>${h(n.text?n.text.length>180?n.text.slice(0,180)+'…':n.text:'(paragraph removed)')}</blockquote><details><summary style="font-weight:600">What it said before</summary><p style="padding-top:6px">${h(n.quote)}</p></details><div class="row">${c&&n.text?`<button data-a="hearedit" data-id="${h(n.id)}">Go to it</button>`:''}${n.sent?`<button data-a="unsend" data-id="${h(n.id)}">Send again</button><button class="bare" data-a="del" data-id="${h(n.id)}">Delete</button>`:`<button data-a="undoedit" data-id="${h(n.id)}">Undo edit</button>`}</div></div>`;return `<div class="card"><p class="soft">${c?`Chapter ${c.n}, ${h(c.title)}`:'Chapter not on this phone'}</p>${about(n)?`<p class="soft"><b>${h(about(n))}</b></p>`:''}<p><b>${h(n.text||(meta[n.id]?.tag==='Love it'?'Keep this':'No words were caught'))}</b></p><blockquote>${h(full(n).quote.length>180?full(n).quote.slice(0,180)+'…':full(n).quote)}</blockquote><div class="row">${c?`<button data-a="hear" data-id="${h(n.id)}">Go to it</button>`:''}<button data-a="edit" data-id="${h(n.id)}">Edit</button>${n.sent?`<button data-a="unsend" data-id="${h(n.id)}">Send again</button>`:''}<button class="bare" data-a="del" data-id="${h(n.id)}">Delete</button></div></div>`};
   return `<section style="display:grid;gap:14px"><h2>${h(b?.title||'Removed book')}</h2>${o.length&&id!=='test-story'?`<button class="red" data-a="send" data-id="${h(id)}">Send ${o.length} change${o.length>1?'s':''} to Claude</button>`:''}${o.sort(sort).map(one).join('')}${d.length?`<details><summary style="font-weight:600;padding:8px 0">Already sent (${d.length})</summary><div style="display:grid;gap:14px">${d.sort(sort).map(one).join('')}<button data-a="cleardone" data-id="${h(id)}">Delete all sent notes</button></div></details>`:''}</section>`}).join('')}</div>`}

/* settings */
function voiceList(){const l=J(Native.voices(),[]).sort((a,b)=>a.place.localeCompare(b.place)||a.online-b.online||b.quality-a.quality||a.name.localeCompare(b.name)),n={};
  return l.map(v=>{n[v.place]=(n[v.place]||0)+1;return{...v,label:`${v.place||'English'} ${n[v.place]}${v.online?' (needs internet)':''}`}}).sort((a,b)=>(b.place==='United States')-(a.place==='United States'))}
function vSet(){const vs=voiceList(),sw=(k,t,d)=>`<label class="sw"><span>${t}<small>${d}</small></span><input type="checkbox" data-o="${k}"${S[k]?' checked':''}></label>`;
  return `<div class="pad"><h1>Settings</h1><div class="card"><h3>Voice</h3><label class="f">Reader<select id="voice"><option value="">Phone’s own choice</option>${vs.map(v=>`<option value="${h(v.name)}"${v.name===S.voice?' selected':''}>${h(v.label)}</option>`).join('')}</select></label><label class="f">Speed<select id="rate">${[.7,.85,1,1.15,1.3,1.5,1.75].map(r=>`<option value="${r}"${Math.abs(r-S.rate)<.01?' selected':''}>${r}×</option>`).join('')}</select></label><p class="soft">Pick one to hear it. More voices are in your phone’s Text-to-speech settings.</p></div>
<div class="card"><h3>Headphones</h3><p>${S.phones?.name?`<b>${h(S.phones.name)}</b> connected. ${S.phones.mic?'Its microphone can be used.':'It has no microphone to use, so your phone will listen for markers.'}`:'None connected right now. Any Bluetooth or wired pair works.'}</p><button class="go" data-a="keys">Set up my buttons</button>
<table>${['tap','double','hold','next','prev',...Object.keys(J(S.keys,{})||{}).filter(k=>['ff','rew','stop','rec'].includes(k))].map(k=>`<tr><td>${KEYS[k]}</td><td>${DO[does(k)]}</td></tr>`).join('')}<tr><td>During a call</td><td>Answer and hang up</td></tr></table>
${sw('earbud','Use the headphone microphone','Hears you with the phone in a pocket. The signal to talk takes about two seconds. Without one, your phone listens.')}<label class="f">Signal sounds<select id="snd">${Object.entries(SOUNDS).map(([k,v])=>`<option value="${k}"${k===mySound()?' selected':''}>${v[0]}</option>`).join('')}</select></label><div class="row"><button data-a="snd" data-id="caught">Hear “got it”</button><button data-a="snd" data-id="ready">Hear “talk now”</button></div>${sw('buzz','Buzz when it’s time to talk','A short vibration along with the sound.')}</div>
<div class="card"><h3>Updates</h3><p>Screens ${S.screens}, app ${h(S.app)}. New screens arrive by themselves when you open the app.</p>${S.newer?`<button class="red" data-a="install">Install version ${h(S.newer)}</button>`:'<button data-a="check">Check now</button>'}</div>
<details class="card"><summary style="font-weight:600">If something goes wrong</summary><pre>${h(Native.log()||'Nothing recorded yet.')}</pre><div class="row"><button data-a="copylog">Copy for Claude</button><button class="bare" data-a="clearlog">Clear</button></div></details></div>`}

/* messages from the app */
window.fromApp=(what,text)=>{
  if(what==='problem')return toast(text,8000);
  if(what==='book'){B=J(Native.library(),B);pull();shown='';go({s:'book',book:text});return toast((book(text)?.title||'Your book')+' is up to date.')}
  const at=S.chapter,was=isNow();pull();if(onKey)return onKey();
  if(what==='update'){if(text)toast(text);if(!dlg.open&&(V.s==='books'||V.s==='set'))render();return}
  if(what==='voices'){if(V.s==='set')render();return}
  if(V.s==='play'){if(was&&S.chapter!==at&&S.book===V.book){B=J(Native.library(),B);return go({s:'play',book:S.book,chapter:S.chapter})}paintPlay(false)}
  else if(JSON.stringify(N)!==notesSig&&!dlg.open)render();
  else if(V.s==='book'&&S.chapter!==at){B=J(Native.library(),B);const y=main.scrollTop;render();main.scrollTop=y}
  paintBars()};

const sheet=html=>{dlg.innerHTML=html;dlg.showModal()};
const sure=(t,p,b,f)=>{sheet(`<div><h2>${h(t)}</h2><p>${h(p)}</p><div class="row"><button class="red" id="yes">${h(b)}</button><button data-a="shut">Cancel</button></div></div>`);$('yes').onclick=()=>{dlg.close();f()}};
const listen=(b,c,p=-1)=>{Native.open(b,c,p);S={...S,book:b,chapter:c,playing:true,p:p<0?chap(book(b),c)?.p||0:p};go({s:'play',book:b,chapter:c})};
const A={
  tab(id){B=J(Native.library(),B);pull();go({s:id})},book(id){go({s:'book',book:id});if(book(id)?.last)scrollToChapter(book(id).last)},back(){goBack()},shut(){dlg.close()},
  listen(id){if(S.book===V.book&&S.chapter===id&&S.playing)return go({s:'play',book:V.book,chapter:id});listen(V.book,id)},
  cont(id){const b=book(id);if(S.playing&&S.book===id)return A.now();listen(id,b.last)},now(){go({s:'play',book:S.book,chapter:S.chapter})},
  toggle(){Native.toggle()},ptoggle(){isNow()?Native.toggle():listen(V.book,V.chapter)},pback(){isNow()&&Native.back()},pnext(){isNow()&&Native.next()},
  para(i){listen2(+i)},
  mark(){if(S.hearing)return Native.mark();A.marker()},
  quick(){if(S.mic===false)return Native.allowMic();if(isNow())return Native.mark();toast('Press play first, then say your note.')},
  marker(i){let p=spot(i);if(paras[p]==null)return;const was=isNow()&&S.playing;hush();let mode='spot',len=3,tag='Change',done=false;
    const chips=(name,l,on)=>`<div class="chips" role="radiogroup">${l.map(([k,t])=>`<label><input type="radio" name="${name}" value="${h(k)}"${k===on?' checked':''}><span>${h(t)}</span></label>`).join('')}</div>`;
    sheet(`<div><h2>Mark this spot</h2><blockquote id="mq"></blockquote><div class="row"><button class="lt" id="me">Earlier</button><button class="lt" id="ml">Later</button></div>${chips('md',Object.entries(SCOPE),mode)}<div class="row" id="mr" hidden><button class="lt" id="mf">Fewer</button><button class="lt" id="mm">More</button><span id="mn"></span></div><div id="mk">${chips('tg',TAGS.map(t=>[t,t]),tag)}</div><textarea id="ed" rows="3" aria-label="What should change"></textarea><button class="red" id="ms">Say it</button><button class="go" id="my">Save marker</button><button class="lt" id="mh">Edit it myself</button><button class="bare" data-a="shut">Cancel</button></div>`);
    const short=(t,n)=>t.length>n?t.slice(0,n)+'…':t,paint=()=>{const n=Math.min(len,paras.length-p);$('mq').textContent=mode==='range'?paras.slice(p,p+n).map(t=>short(t,80)).join('\n\n'):short(paras[p],240);$('mr').hidden=mode!=='range';$('mn').textContent=n+' paragraph'+(n>1?'s':'');$('mk').hidden=mode==='add';$('ed').placeholder={spot:'What should change?',range:'What should change in this part?',add:'What should be added after this?'}[mode]};
    const opts=()=>({mode,len:Math.min(len,paras.length-p),tag:mode==='add'?'Change':tag,p,quote:paras[p]});paint();
    $('me').onclick=()=>{p=Math.max(0,p-1);paint()};$('ml').onclick=()=>{p=Math.min(paras.length-1,p+1);paint()};$('mf').onclick=()=>{len=Math.max(2,Math.min(len,paras.length-p)-1);paint()};$('mm').onclick=()=>{len=Math.min(20,paras.length-p,len+1);paint()};
    dlg.onchange=e=>{if(e.target.name==='md')mode=e.target.value;if(e.target.name==='tg')tag=e.target.value;paint()};
    const shut=()=>{done=true;dlg.close()};
    dlg.onclose=()=>{dlg.onclose=dlg.onchange=null;if(!done&&was&&isNow()&&!S.playing&&!S.hearing)Native.toggle()};
    $('mh').onclick=()=>{shut();A.hand(p)};
    $('ms').onclick=()=>{if(S.mic===false)return Native.allowMic();pending=opts();shut();isNow()?Native.mark():(Native.open(V.book,V.chapter,p),Native.mark())};
    $('my').onclick=()=>{const v=$('ed').value.trim();if(!v&&tag!=='Love it')return $('ed').focus();pending=opts();Native.addNote(V.book,V.chapter,p,paras[p],v);shut();pull();paintPlay(false);paintBars();toast('Marker saved.',2500);if(was)Native.toggle()}},
  hand(i){const p=spot(i),t=paras[p];if(t==null)return;hush();const n=N.find(x=>x.kind==='edit'&&!x.sent&&x.book===V.book&&x.chapter===V.chapter&&x.text.trim()===t);
    sheet(`<div><h2>Edit paragraph</h2><textarea id="ed" rows="10" style="font-family:Lit,serif" aria-label="Paragraph text"></textarea><p class="soft">Leave a blank line to start a new paragraph. Clear the box to remove it.</p><div class="row"><button class="go" id="yes">Save and hear it</button><button data-a="shut">Cancel</button></div></div>`);
    $('ed').value=t;$('yes').onclick=()=>{const v=$('ed').value.replace(/\r/g,'').trim();if(v===t)return dlg.close();const at=Native.addEdit(V.book,V.chapter,p,t,v);if(at<0)return toast(v?'That didn’t save. Go back to the chapter and try again.':'A chapter needs at least one paragraph.');
      dlg.close();B=J(Native.library(),B);pull();listen(V.book,V.chapter,Math.min(at,J(Native.chapter(V.book,V.chapter),[]).length-1));toast('Changed. It will go to Claude’s copy with your notes.',3500)}},
  menu(i){const t=paras[i];sheet(`<div><h2>This paragraph</h2><blockquote>${h(t.length>200?t.slice(0,200)+'…':t)}</blockquote><button class="go" id="m1">Edit it myself</button><button id="m2" style="background:#efe8f4">Make a marker here</button><button id="m3" style="background:#efe8f4">Play from here</button><button class="bare" data-a="shut">Cancel</button></div>`);$('m1').onclick=()=>{dlg.close();A.hand(i)};$('m2').onclick=()=>{dlg.close();A.marker(i)};$('m3').onclick=()=>{dlg.close();listen2(+i)}},
  undoedit(id){const n=N.find(x=>x.id===id);if(!Native.undoEdit(id,n.book))return toast('That paragraph has changed again since, so it can’t be undone here.');B=J(Native.library(),B);pull();shown='';render();toast('Your original words are back.')},
  add(){Native.pickFile()},latest(){Native.getCopied()},site(){Native.openLink(BOOKAPP)},mic(){Native.allowMic()},install(){Native.installApp()},check(){toast('Checking…');Native.checkUpdates()},
  remove(id){sure(`Remove ${book(id)?.title}?`,'It comes off this phone only. Your notes stay, and the book in your Claude app isn’t touched.','Remove',()=>{Native.removeBook(id);B=J(Native.library(),[]);pull();go({s:'books'})})},
  hear(id){const n=full(N.find(x=>x.id===id)),ps=J(Native.chapter(n.book,n.chapter),[]),i=ps.indexOf(n.quote);listen(n.book,n.chapter,i<0?Math.min(n.p,ps.length-1):i)},
  hearedit(id){const n=N.find(x=>x.id===id),ps=J(Native.chapter(n.book,n.chapter),[]),f=n.text.split(/\n\s*\n/)[0].trim(),i=ps.indexOf(f);listen(n.book,n.chapter,i<0?Math.min(n.p,ps.length-1):i)},
  edit(id){const n=N.find(x=>x.id===id);sheet(`<div><h2>Edit note</h2><blockquote>${h(n.quote.slice(0,240))}</blockquote><textarea id="nt" rows="4" aria-label="Your note"></textarea><div class="row"><button class="go" id="yes">Save</button><button data-a="shut">Cancel</button></div></div>`);$('nt').value=n.text;$('yes').onclick=()=>{Native.editNote(id,$('nt').value.trim());dlg.close();pull();render()}},
  del(id){const n=N.find(x=>x.id===id);Native.deleteNote(id);pull();const y=main.scrollTop;render();main.scrollTop=y;toast('Note deleted: '+(n.text||'no words'))},
  unsend(id){Native.sentNotes(JSON.stringify([id]),false);pull();render()},cleardone(id){sure('Delete all sent notes?','They were already sent to Claude. This can’t be undone.','Delete',()=>{N.filter(n=>n.book===id&&n.sent).forEach(n=>Native.deleteNote(n.id));pull();render()})},
  send(id){const l=N.filter(n=>n.book===id&&!n.sent&&(n.text||n.kind==='edit'||meta[n.id]?.tag==='Love it')).sort((a,b)=>a.at-b.at);if(!l.length)return toast('Those notes have no words yet. Edit them first.');
    const text='MASTER BOOK NOTES\n'+JSON.stringify({format:'master-book-notes',v:1,book:id,notes:l.map(full).map(n=>({id:n.id,chapter:n.chapter,p:n.p,quote:n.quote.slice(0,240),text:n.text,...(n.kind&&{kind:n.kind}),...(n.tag&&{tag:n.tag}),...(n.mode&&n.mode!=='spot'&&{mode:n.mode,len:n.len})}))});Native.copy(text);
    sheet(`<div><h2>Your changes are copied</h2><ol><li>Press the button below to open your book app.</li><li>Touch and hold the box there, then tap <b>Paste</b>.</li><li>Press <b>Fix everything</b>, and Claude makes the changes.</li><li>When it’s done, press <b>Update my phone</b>, then come back here. The book updates by itself.</li></ol><button class="red" id="yes">Open my book app</button><button data-a="shut">Not now</button></div>`);
    $('yes').onclick=()=>{Native.sentNotes(JSON.stringify(l.map(n=>n.id)),true);dlg.close();pull();render();Native.openLink(BOOKAPP+'#phone-notes')}},
  snd(k){Native.trySound(k)},
  keys(){let n=S.keyn,key='',on=false;sheet(`<div><h2>Set up your buttons</h2><p id="kq" role="status">Getting ready…</p><div id="kd"></div><p class="soft">Nothing happening? Some presses, like volume, noise control or the voice assistant, stay inside the headphones. Try pressing it a different way.</p><button class="red" data-a="shut">Done</button></div>`);
    const paint=()=>{$('kq').innerHTML=key?`That was: <b>${KEYS[key]}</b>. What should it do?`:on?'Put your headphones on and press a button the way you’d like to use it: once, twice, or hold it down.':'Getting ready…';$('kd').innerHTML=key?`<div class="chips" role="radiogroup">${(key==='tap'?['toggle','listen']:['mark','toggle','back','next','none']).map(a=>`<label><input type="radio" name="kd" value="${a}"${does(key)===a?' checked':''}><span>${DO[a]}</span></label>`).join('')}</div><p class="soft" style="padding-top:10px">Saved as you pick. Press another button to set that one too.</p>`:''};
    onKey=()=>{if(!dlg.open)return;if(on&&!S.testing){return dlg.close()}if(S.testing&&!on){on=true;n=S.keyn;paint()}if(S.keyn!==n&&S.key){n=S.keyn;key=S.key;paint()}};
    dlg.onchange=e=>{if(e.target.name!=='kd')return;const a=e.target.value;if(key==='tap')Native.setOption('tapnote',a==='listen');else Native.setKeys(JSON.stringify({...J(S.keys||'{}',{}),[key]:a}));pull()};
    dlg.onclose=()=>{dlg.onclose=dlg.onchange=onKey=null;Native.testKeys(false);pull();render()};Native.testKeys(true)},
  copylog(){Native.copy(`${S.phone}, app ${S.app}, screens ${S.screens}\n${Native.log()}`);toast('Copied. Paste it to Claude.')},clearlog(){Native.clearLog();render()}};
const spot=i=>i!=null&&i!==''?+i:isNow()?S.p:chap(book(V.book),V.chapter)?.p||0,hush=()=>{if(isNow()&&S.playing)Native.toggle()};
const listen2=i=>{if(isNow()&&!S.playing){Native.open(V.book,V.chapter,i)}else listen(V.book,V.chapter,i)};
/* touch and hold a paragraph for its menu */
let hold=0,held=false,hx=0,hy=0;
main.addEventListener('pointerdown',e=>{held=false;clearTimeout(hold);const p=e.target.closest('#txt [data-id]');if(!p)return;hx=e.clientX;hy=e.clientY;hold=setTimeout(()=>{held=true;A.menu(+p.dataset.id)},550)});
main.addEventListener('pointermove',e=>{if(Math.hypot(e.clientX-hx,e.clientY-hy)>10)clearTimeout(hold)});
for(const k of['pointerup','pointercancel'])main.addEventListener(k,()=>clearTimeout(hold));main.addEventListener('scroll',()=>clearTimeout(hold));main.addEventListener('contextmenu',e=>e.preventDefault());
document.addEventListener('click',e=>{if(held){held=false;if(e.target.closest('#txt'))return}const x=e.target.closest('[data-a]');if(x)A[x.dataset.a]?.(x.dataset.id)});
document.addEventListener('change',e=>{const x=e.target;if(x.id==='voice'){Native.setVoice(x.value);pull();Native.tryVoice(x.value)}else if(x.id==='snd'){Native.setSounds(JSON.stringify(SOUNDS[x.value][1]));pull();Native.trySound('ready')}else if(x.id==='rate'){Native.setRate(+x.value);pull()}else if(x.dataset.o){Native.setOption(x.dataset.o,x.checked);pull()}});
let first=null;try{first=JSON.parse(sessionStorage.v||'null')}catch{}
if(first)V=first;render();Native.ready();
}
