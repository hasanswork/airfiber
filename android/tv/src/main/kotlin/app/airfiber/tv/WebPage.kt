package app.airfiber.tv

/** The page a browser gets at http://<tv>:47820/ so a device without the app can still send files. */
object WebPage {
    val HTML = """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Air Fiber</title>
<style>
:root{--bg:#eef0f4;--fg:#1f2733;--muted:#5d6878;--card:#fff;--accent:#2f6fed;--ok:#0e9f6e;--bad:#d04545}
@media(prefers-color-scheme:dark){:root{--bg:#0e1116;--fg:#f2f4f7;--muted:#9aa4b2;--card:#171b22;--accent:#5b93ff;--ok:#34d399;--bad:#f87171}}
*{box-sizing:border-box}body{margin:0;font:16px/1.45 system-ui,-apple-system,"Segoe UI",sans-serif;background:var(--bg);color:var(--fg)}
main{max-width:560px;margin:0 auto;padding:32px 20px}h1{font-size:26px;margin:0 0 4px}p{color:var(--muted);margin:0 0 20px}
label.drop{display:block;border:2px dashed color-mix(in srgb,var(--muted) 50%,transparent);border-radius:18px;padding:36px 16px;text-align:center;font-weight:600;cursor:pointer;background:var(--card)}
label.drop.over{border-color:var(--accent);color:var(--accent)}input{display:none}
ul{list-style:none;padding:0;margin:20px 0 0}li{background:var(--card);border-radius:14px;padding:12px 14px;margin-bottom:8px}
.n{font-weight:600;overflow-wrap:anywhere}.s{font-size:13px;color:var(--muted)}.s.ok{color:var(--ok)}.s.bad{color:var(--bad)}
progress{width:100%;height:6px;accent-color:var(--accent)}#msg{font-weight:600;min-height:24px}
</style></head><body><main>
<h1>Air Fiber</h1><p id="tv">Send files to this TV.</p>
<label class="drop" id="drop">Choose files, or drop them here<input type="file" id="pick" multiple></label>
<p id="msg" style="margin-top:16px"></p><ul id="list"></ul>
</main><script>
var key=localStorage.afKey;if(!key){key=Array.from(crypto.getRandomValues(new Uint8Array(16)),function(b){return('0'+b.toString(16)).slice(-2)}).join('');localStorage.afKey=key}
var me=encodeURIComponent((navigator.platform||'Browser')+' browser'),queue=[],busy=false,allowed=false;
function h(x){x.setRequestHeader('X-AF-Key',key);x.setRequestHeader('X-AF-Name',me)}
function call(method,url,body,onprog){return new Promise(function(res,rej){var x=new XMLHttpRequest();x.open(method,url);h(x);
 if(onprog)x.upload.onprogress=onprog;x.onload=function(){var j={};try{j=JSON.parse(x.responseText)}catch(e){}res({code:x.status,json:j})};
 x.onerror=function(){rej(new Error('The connection to the TV was lost'))};x.send(body||null)})}
function size(b){var u=['B','KB','MB','GB','TB'],i=0;while(b>=1024&&i<4){b/=1024;i++}return(i?b.toFixed(1):b)+' '+u[i]}
function msg(t){document.getElementById('msg').textContent=t}
fetch('/info').then(function(r){return r.json()}).then(function(j){document.getElementById('tv').textContent='Send files to '+j.name+'.'});
function add(files){for(var i=0;i<files.length;i++){var f=files[i],li=document.createElement('li');
 li.innerHTML='<div class="n"></div><progress max="1" value="0"></progress><div class="s">Waiting</div>';li.firstChild.textContent=f.name;
 document.getElementById('list').appendChild(li);queue.push({f:f,li:li})}run()}
async function run(){if(busy)return;busy=true;
 try{if(!allowed){msg('Waiting for the TV to allow this device…');var r=await call('POST','/hello');if(r.code!==200){msg(r.json.error||'The TV refused.');queue.forEach(function(q){q.li.lastChild.textContent='Not sent';q.li.lastChild.className='s bad'});queue=[];busy=false;return}allowed=true;msg('')}
 while(queue.length){var q=queue.shift(),f=q.f,st=q.li.lastChild,bar=q.li.children[1];
  try{var n=encodeURIComponent(f.name),p=await call('GET','/probe?name='+n+'&size='+f.size),off=(p.json.offset||0);
   var t0=Date.now(),r2=await call('PUT','/upload?name='+n+'&size='+f.size+'&offset='+off,f.slice(off),function(e){var d=off+e.loaded;bar.value=f.size?d/f.size:1;
    st.textContent=size(d)+' of '+size(f.size)+' · '+size(e.loaded/Math.max(.2,(Date.now()-t0)/1000))+'/s'});
   if(r2.code===200){bar.value=1;st.textContent='Sent · '+size(f.size);st.className='s ok'}else{st.textContent=r2.json.error||'Failed';st.className='s bad'}
  }catch(e){st.textContent=e.message;st.className='s bad'}}
 }finally{busy=false}}
var drop=document.getElementById('drop');document.getElementById('pick').onchange=function(e){add(e.target.files);e.target.value=''};
drop.ondragover=function(e){e.preventDefault();drop.classList.add('over')};drop.ondragleave=function(){drop.classList.remove('over')};
drop.ondrop=function(e){e.preventDefault();drop.classList.remove('over');add(e.dataTransfer.files)};
</script></body></html>"""
}
