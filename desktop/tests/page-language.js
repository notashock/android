// How a site's page answers the app when it asks for an audio language (assets/language.js, shared with Android), on made-up pages. Run: node desktop/tests/page-language.js (needs Playwright).
const { chromium } = require('playwright'); const fs=require('fs');
const js=fs.readFileSync(require('path').join(__dirname, '..', '..', 'assets', 'language.js'),'utf8'); const names=['hindi','हिन्दी'];
const P={
 select:['<select id=q><option>English</option><option>Hindi</option></select>', 'pressed 0', "document.querySelector('#q').value"],
 selectOn:['<select><option>Eng</option><option selected>Hindi dub</option></select>','pressed 1'],
 subs:['<select class=subtitles><option>Off</option><option>Hindi</option></select><button>Hindi sub</button>','none'],
 button:['<button class="srv active">English</button><button class="srv" onclick="window.hit=1">Hindi 1080p</button>','pressed 0','window.hit'],
 genre:['<nav><a href="#">Hindi</a></nav><a href="/genre/hindi">Hindi</a><li><a href="/x">Hindi Medium</a></li>','none'],
 menu:['<button onclick="m.hidden=false">Audio: English</button><ul id=m hidden></ul><script>document.querySelector("button").addEventListener("click",()=>{m.innerHTML="<li role=menuitem onclick=\\"window.hit=1\\">हिन्दी</li>"})</script>','pressed 0','window.hit'],
 frame:['<iframe srcdoc="<button onclick=parent.hit=1>Hindi</button>"></iframe>','pressed 0','window.hit'],
 engSub:['<button class=on>English</button><button onclick="window.hit=1">Hindi (Eng Sub)</button>','pressed 0','window.hit'],
 caps:['<button>ENG</button><button onclick="window.hit=1">HIN 1080p</button>','pressed 0','window.hit'],
 coded:['<select name=audio><option value=en>Track 1</option><option value=hi>Track 2</option></select>','pressed 0',"document.querySelector('select').value==='hi'?1:0"],
 dataLang:['<span data-lang=hi onclick="window.hit=1">Server A</span>','pressed 0','window.hit'],
 flag:['<button onclick="window.hit=1"><img alt=Hindi src=x></button>','pressed 0','window.hit'],
 boxes:['<div><div style="cursor:pointer">English</div><div style="cursor:pointer" onclick="window.hit=1">Hindi</div></div><p>Hindi</p>','pressed 0','window.hit'],
 plain:['<p>Language: Hindi</p><div>Hindi</div>','none'],
 icon:['<div class=player><button class="audio-btn"><svg width=20 height=20></svg></button></div><script>document.querySelector("button").onclick=e=>{const d=document.createElement("div");d.innerHTML="<div role=menuitem onclick=\\"window.hit=1\\">Hindi</div>";document.body.append(d)}</script>','pressed 0','window.hit'],
 twoSteps:['<div class="player-controls"><button class="settings" aria-label=Settings><svg width=20 height=20></svg></button><div id=m></div></div><script>document.querySelector(".settings").onclick=()=>{m.innerHTML="<div role=menuitem id=a>Audio</div><div role=menuitem>Quality</div>";a.onclick=()=>{m.innerHTML="<div role=menuitemradio onclick=\\"window.hit=1\\">Hindi</div>"}}</script>','pressed 0','window.hit'],
 shadow:['<x-player></x-player><script>const r=document.querySelector("x-player").attachShadow({mode:"open"});r.innerHTML="<button>Hindi</button>";r.querySelector("button").onclick=()=>{window.hit=1}</script>','pressed 0','window.hit'],
 several:['<button class=active>English</button><button onclick="window.hit=1">Multi Audio</button>','several 0','window.hit'],
 pageOfItsOwn:['<a href="/genre/hindi">Hindi</a><a href="/watch/star-road-2024-hindi" onclick="event.preventDefault();window.hit=1">Hindi</a>','pressed 0','window.hit'],
 siteLanguage:['<header><select name=lang><option>English</option><option>Hindi</option></select></header><footer><button>Hindi</button></footer>','none'],
 playerNav:['<nav class="server-tabs"><button>English</button><button onclick="window.hit=1">Hindi</button></nav>','pressed 0','window.hit'],
 serverKept:['<button onclick="window.hit=1">Server 2</button>','none','window.hit?0:1'],
};
(async()=>{const b=await chromium.launch(); let bad=0;
 await Promise.all(Object.entries(P).map(async([k,[html,want,ev]])=>{const c=await b.newContext();const p=await c.newPage();let got='nothing';
  await p.route('**/*',r=>{const u=r.request().url(); if(u.includes('anantplay.invalid')){ if(u.includes('none=1')) got=got==='nothing'?'none':got; else if(u.includes('/lang')) got=(u.includes('several')?'several ':'pressed ')+(u.includes('on=1')?1:0); return r.fulfill({status:204});} return r.fulfill({contentType:'text/html; charset=utf-8',body:'<!doctype html><body>'+html});});
  await p.addInitScript(js); await p.goto('http://a.test/watch/star-road-2024'); await p.waitForTimeout(200);
  await p.evaluate(n=>postMessage({ap:'lang',names:n,short:['HIN'],codes:['hi','hin']},'*'),names); await p.waitForTimeout(3900);
  const v=ev?await p.evaluate(ev):''; const ok=got===want&&(!ev||v==='Hindi'||v===1); if(!ok)bad++; console.log(ok?'PASS':'FAIL',k,got,v); await c.close();}));
 await b.close(); process.exit(bad?1:0);})();
