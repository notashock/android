// How a site's page answers the app when it asks for an audio language (app/src/page.js), on made-up pages. Run: node desktop/tests/page-language.js (needs Playwright).
const { chromium } = require('playwright'); const fs=require('fs');
const js=fs.readFileSync(require('path').join(__dirname, '..', 'app', 'src', 'page.js'),'utf8'); const names=['hindi','हिन्दी'];
const P={
 select:['<select id=q><option>English</option><option>Hindi</option></select>', 'pressed 0', "document.querySelector('#q').value"],
 selectOn:['<select><option>Eng</option><option selected>Hindi dub</option></select>','pressed 1'],
 subs:['<select class=subtitles><option>Off</option><option>Hindi</option></select><button>Hindi sub</button>','none'],
 button:['<button class="srv active">English</button><button class="srv" onclick="window.hit=1">Hindi 1080p</button>','pressed 0','window.hit'],
 genre:['<nav><a href="#">Hindi</a></nav><a href="/genre/hindi">Hindi</a><li><a href="/x">Hindi Medium</a></li>','none'],
 menu:['<button onclick="m.hidden=false">Audio: English</button><ul id=m hidden></ul><script>document.querySelector("button").addEventListener("click",()=>{m.innerHTML="<li role=menuitem onclick=\\"window.hit=1\\">हिन्दी</li>"})</script>','pressed 0','window.hit'],
 frame:['<iframe srcdoc="<button onclick=parent.hit=1>Hindi</button>"></iframe>','pressed 0','window.hit'],
};
(async()=>{const b=await chromium.launch(); let bad=0;
 for(const [k,[html,want,ev]] of Object.entries(P)){const c=await b.newContext();const p=await c.newPage();let got='none';
  await p.route('**/*',r=>{const u=r.request().url(); if(u.includes('anantplay.invalid')){ if(u.includes('/lang')) got='pressed '+(u.includes('on=1')?1:0); return r.fulfill({status:204});} return r.fulfill({contentType:'text/html; charset=utf-8',body:'<!doctype html><body>'+html});});
  await p.addInitScript(js); await p.goto('http://a.test/'); await p.waitForTimeout(200);
  await p.evaluate(n=>postMessage({ap:'lang',names:n},'*'),names); await p.waitForTimeout(3600);
  const v=ev?await p.evaluate(ev):''; const ok=got===want&&(!ev||v==='Hindi'||v===1); if(!ok)bad++; console.log(ok?'PASS':'FAIL',k,got,v); await c.close();}
 await b.close(); process.exit(bad?1:0);})();
