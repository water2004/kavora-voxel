"use strict";
const {pages,refs,files}=manual;
const $=id=>document.getElementById(id);
const escapeHTML=x=>String(x).replace(/[&<>"']/g,ch=>({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#39;"}[ch]));
const link=(key,label)=>'<a href="#'+escapeHTML(key)+'">'+escapeHTML(label)+'</a>';
const input=$("find"), hits=$("hits"), nav=$("nav"), page=$("page");
const root=document.documentElement;
const index=[], lookup=new Map();
let current="", selection=0, watch;
function dark(value) {
    root.classList.toggle("dark",value);
    try { localStorage.setItem("kv-theme",value?"dark":"light"); } catch {}
}
let mode;
try { mode=localStorage.getItem("kv-theme"); } catch {}
dark(mode?mode==="dark":matchMedia("(prefers-color-scheme:dark)").matches);
$("theme").onclick=()=>dark(!root.classList.contains("dark"));
$("menu").onclick=()=>$("menu").setAttribute("aria-expanded",String(nav.classList.toggle("open")));
const compact=s=>s.toLowerCase().replace(/[.\s_*\[\]()<>/:-]/g,"");
function add(key,title,desc,group,weight,keywords="") {
    index.push({key,title,desc,group,weight,label:compact(title),hay:compact(title+" "+desc+" "+keywords)});
}
const topics={
    "camera.medium":"isEyeInWater 眼睛 入水 水下","world.lightningFlash":"闪电 lightning",
    "player.mainHand.blockLight":"手持光源 heldBlockLightValue","player.offHand.blockLight":"手持光源 heldBlockLightValue2",
    "frame.state":"wetness 积湿 湿度 持久化","kvResolved":"倒置 翻转 upside down DLSS FSR XeSS",
    "kvViewRay":"view bobbing 晃动 天空方向","kvStoreFrame":"帧生成 插帧 motion vector",
    "scene.programs.*.attributes":"mc_midTexCoord 植被 根部 视差 POM QuadMidUV",
    "resources.images[].previous":"翻面 history 历史 回读","graph[].copy":"ping pong 快照 flip",
    "pack.host.owns":"接管 原版效果","resources.presentation.foreground":"手持物 手部 HUD 透明",
    "world.cells":"体素 世界坐标","terrain.mesh":"shadowtex 太阳阴影","scene.actors":"实体 动态模型",
    "sampleLab":"labpbr 矿石 发光 材质","worldMaterial":"block.properties 方块id","terrain.octree":"远景 LOD"
};
for (const [key,r] of Object.entries(refs)) {
    const desc=Object.values(r.data).join(" · ");
    add(key,r.name,desc,pages[r.page].title+" · "+r.group,30,(topics[r.fn]||"")+" "+r.group);
    for (const token of [r.fn,r.name,r.data["Binding macro"]]) if(token&&!lookup.has(token)) lookup.set(token,key);
}
const paths=new Map();
const tabs=Object.entries(manual.sections).map(([name,groups])=>{
    for (const [group,items] of Object.entries(groups)) {
        for (const id of Object.keys(items)) paths.set(id,{name,group,items,groups});
    }
    return link(Object.keys(Object.values(groups)[0])[0],name);
}).join("");
$("sections").innerHTML=tabs;
const topicsByName={
    wetness:"wetness moisture drying", "07-shadows":"shadow sun shadowtex0",
    view:"view.color view.depth", opaque:"opaque.color opaque.depth",
    attachments:"attachment.* hand.color hand.depth", images:"resources.images",
    assets:"resources.buffers resources.textures", history:"samplePrevious resources.images[].previous",
    camera:"camera viewEye viewOrigin kvViewPosition kvViewRay previousVP jitterPixels",
    expressions:"frame.parameters pack.parameters pack.sceneParameters frame.shared frame.state",
    queries:"camera.medium world.thunder world.lightningFlash", push:"push_constant",
    cells:"world.cells world.states worldMaterial worldState worldAttribute",
    regions:"world.geometry world.region", meshes:"terrain.mesh scene.actors scene.hands terrainQuad",
    lights:"scene.lights", reconstruction:"kvStoreFrame kvResolved", presentation:"resources.presentation",
    effects:"pack.host.owns", "scene-programs":"scene.programs", "quad-mid-uv":"mc_midTexCoord",
    "object-ref":"ObjectRef", "object-info":"ObjectInfo", "object-key":"ObjectKey", "object-material":"ObjectMaterial"
};
const routes=new Map();
for(const [id,names] of Object.entries(topicsByName)){
    for(const name of names.split(" ")){
        routes.set(compact(name),id);
        lookup.set(name,id);
    }
}
function navigate(section,hash){
    const target=paths.get(section)||paths.get("catalog");
    const {name,group,items,groups}=target;
    if(nav.dataset.section!==name){
        nav.dataset.section=name;
        nav.innerHTML='<div id="mobile-sections">'+tabs+'</div>';
        for(const [label,children] of Object.entries(groups)){
            const list=Object.entries(children).map(([k,t])=>link(k,t)).join("");
            const open=name!=="Reference"||label===group||label==="API 8";
            nav.insertAdjacentHTML("beforeend",Object.keys(children).length===1?
                '<div class="single">'+list+'</div>':
                '<details'+(open?" open":"")+'><summary>'+escapeHTML(label)+'</summary><div>'+list+'</div></details>');
        }
        nav.insertAdjacentHTML("beforeend",'<div class="sources"><strong>Source browser</strong>'+
            link("files/src/main/resources/voxel/api/","GLSL headers")+link("files/examples/","Example packs")+
            link("files/packs/","Renderer examples")+'</div>');
        nav.scrollTop=0;
    }
    for (const a of document.querySelectorAll("#sections a,#mobile-sections a,nav a")){
        const id=a.hash.slice(1);
        const on=a.closest("#sections,#mobile-sections") ? paths.get(id)?.name===name :
            id===section || id===hash || (id.startsWith("files/")&&hash.replace(/^file\//,"files/").startsWith(id));
        a.classList.toggle("active",on);
        if(on){
            a.setAttribute("aria-current","page");
            const parent=a.closest("details");
            if(parent) parent.open=true;
        }else a.removeAttribute("aria-current");
    }
    const active=nav.querySelector("details a.active");
    if(active){
        const r=active.getBoundingClientRect();
        if(r.bottom>innerHeight-32||r.top<nav.getBoundingClientRect().top) nav.scrollTop+=r.top-innerHeight/2;
    }
    const first=Object.keys(Object.values(groups)[0])[0];
    const crumbs=paths.has(section)?[link(first,name),link(Object.keys(items)[0],group)]:[link("files/","Source browser")];
    if(Object.hasOwn(refs,hash)) crumbs.push(link(section,pages[section].title));
    $("crumb").innerHTML=crumbs.join(" / ")+ '<button id="permalink">Copy link</button>';
    $("permalink").onclick=()=>copy($("permalink"),location.href.split("#")[0]+"#"+hash);
}
for (const [key,p] of Object.entries(pages)) {
    const parent=paths.get(key).name;
    add(key,p.title,p.group,parent,parent==="Index"?15:55,topicsByName[key]||"");
    const elem=document.createElement("template");
    elem.innerHTML=p.content;
    let section=null;
    for (const node of elem.content.children) {
        if (node.matches("h2,h3")) {
            if(section) add(...section);
            section=[key+"/"+node.id,node.textContent,"",p.title,10];
        } else if (section && !Object.hasOwn(refs,key) && !["fields","symbols","layouts","constants","endpoints"].includes(key)) {
            section[2]+=" "+node.textContent.replace(/\s+/g," ").trim();
        }
    }
    if(section) add(...section);
}
for(const name of Object.keys(files)) add("file/"+name,name.split("/").pop(),name,"Source",0);

function hide() {
    hits.hidden=true;
    input.setAttribute("aria-expanded","false");
    input.removeAttribute("aria-activedescendant");
}
function pick(i) {
    const items=hits.querySelectorAll("a");
    if(!items.length) return;
    selection=(i+items.length)%items.length;
    items.forEach((a,n)=>a.setAttribute("aria-selected",n===selection?"true":"false"));
    input.setAttribute("aria-activedescendant",items[selection].id);
    items[selection].scrollIntoView({block:"nearest"});
}
function search() {
    const raw=input.value.trim().toLowerCase();
    const query=compact(raw);
    const words=raw.split(/\s+/).map(compact).filter(Boolean);
    const results=[];
    for(const item of index) {
        const {label,hay,title,weight}=item;
        if(!words.length && !["overview","bindings","catalog","scene-programs","tasks","getting-started"].includes(item.key)) continue;
        if(!words.every(w=>hay.includes(w))) continue;
        const exact=title.toLowerCase()===raw || label===query || compact(refs[item.key]?.fn||"-")===query;
        const score=!query ? 0 : weight+(routes.get(query)===item.key?1200:0)+(exact?900:label.startsWith(query)?330:label.includes(query)?170:
            words.every(w=>label.includes(w))?130:hay.includes(query)?40:0)+
            (refs[item.key]?.data["Binding macro"]?.toLowerCase()===raw?800:0)-Math.min(title.length,100)/10;
        results.push({...item,score});
    }
    results.sort((a,b)=>b.score-a.score);
    hits.innerHTML="<p>"+(!query?"Jump to a page":results.length?results.length+" matches · ↑ ↓ to select · Enter to open":"No results. Try a shorter name or part of a JSON path.")+"</p>";
    for(const [i,item] of results.slice(0,60).entries()) {
        const a=document.createElement("a");
        a.setAttribute("role","option");
        a.id="hit"+i;
        a.href="#"+item.key;
        const at=Math.max(0,item.desc.toLowerCase().indexOf(raw)-20);
        const excerpt=(at?"…":"")+item.desc.slice(at,at+82)+(item.desc.length>at+82?"…":"");
        a.innerHTML="<b>"+escapeHTML(item.title)+"</b><small>"+escapeHTML(item.group+"  ·  "+excerpt)+"</small>";
        a.onclick=()=>{hide();input.blur();};
        hits.appendChild(a);
    }
    hits.hidden=false;
    input.setAttribute("aria-expanded","true");
    hits.scrollTop=0;
    pick(0);
}
input.oninput=search;
input.onfocus=search;
input.onkeydown=e=>{
    if(e.isComposing) return;
    if(e.key==="Escape") {hide();input.blur();return;}
    if(e.key==="ArrowDown"||e.key==="ArrowUp") {
        e.preventDefault();
        if(hits.hidden) search();
        pick(selection+(e.key==="ArrowDown"?1:-1));
    }
    if(e.key==="Enter"&&!hits.hidden) {
        e.preventDefault();
        hits.querySelectorAll("a")[selection]?.click();
    }
};
document.addEventListener("keydown",e=>{
    if(e.isComposing) return;
    if((e.key==="/"&&document.activeElement!==input)||((e.metaKey||e.ctrlKey)&&e.key==="k")) {
        e.preventDefault();input.focus();input.select();
    }
    if(e.key==="Escape") {hide();nav.classList.remove("open");$("menu").setAttribute("aria-expanded","false");}
});
document.addEventListener("pointerdown",e=>{if(!e.target.closest(".search")) hide();});
document.addEventListener("click",e=>{
    if(e.target.closest("a")) {
        nav.classList.remove("open");
        $("menu").setAttribute("aria-expanded","false");
    }
});
function codeBlock(text,lang="text") {
    return '<pre><code class="language-'+lang+'">'+escapeHTML(text)+'</code></pre>';
}
function related(key,r) {
    const parts=r.fn.split(".");
    const prefix=parts.slice(0,-1).join(".");
    const group=Object.entries(refs).filter(([,x])=>x.fn===r.fn ||
        x.page===r.page && x.group===r.group&&(!prefix||x.fn.startsWith(prefix+".")));
    const start=Math.max(0,Math.min(group.length-9,group.findIndex(([k])=>k===key)-4));
    return group.slice(start,start+9).filter(([k])=>k!==key).map(([k,x])=>link(k,x.name)).join(" · ");
}
function reference(key,r) {
    const data=r.data;
    const topic=routes.get(compact(r.fn))||r.guide;
    const guide=topic?link(topic,pages[topic].title):link("catalog","Reference overview");
    let body='<p><span class="badge">'+escapeHTML(r.group)+'</span></p><h1 class="ref-name">'+escapeHTML(r.name)+"</h1>";
    let rows="",blocks="";
    for(const [name,value] of Object.entries(data)) {
        if (["Call","Import","Example","Include"].includes(name)) {
            let lang=name==="Include"||name==="Call"?"glsl":"text", formatted=value;
            if(name==="Import"||name==="Example"){
                try {formatted=JSON.stringify(JSON.parse(value),null,2);lang="json";} catch {}
            }
            const help=r.page==="fields" && name==="Example"
                ?"<p>This fragment shows where the field belongs. Merge it into the file named above. Keep the other required fields and use the paths from your manifest.</p>":"";
            blocks+="<h3>"+escapeHTML(name)+"</h3>"+help+codeBlock(formatted,lang);
            continue;
        }
        const formatted=escapeHTML(value).replace(/\x60([^\x60]+)\x60/g,"<code>$1</code>");
        rows+="<dt>"+escapeHTML(name)+"</dt><dd>"+formatted+"</dd>";
    }
    body+="<dl>"+rows+"</dl>"+blocks;
    if(r.page==="symbols") body+="<p>"+link("file/src/main/resources/voxel/"+r.group,"Read the header and conditional declarations")+"</p>";
    if(r.learn?.length){
        body+="<h2>Try it in a pack</h2><ul>"+r.learn.map(target=>{
            const [id,step]=target.split("/");
            const lesson=pages[id], heading=lesson.heads.find(h=>h[0]===step)[1];
            return "<li>"+link(target,lesson.title+" · "+heading.replace(/^\d+\. /,""))+"</li>";
        }).join("")+"</ul>";
    }
    const examples=(r.uses||[]).slice(0,7);
    if(examples.length) body+="<h2>Used in</h2><ul>"+examples.map(n=>"<li>"+link("file/"+n,n)+"</li>").join("")+"</ul>";
    body+="<h2>Related pages</h2><p>"+guide+" · "+link(r.page+"/row-"+key.split("/")[1],"Locate in index")+"</p>";
    return body+"<p>"+related(key,r)+"</p>";
}
async function copy(button,text) {
    const original=button.textContent;
    try { await navigator.clipboard.writeText(text); }
    catch {
        const box=document.createElement("textarea");
        box.value=text;box.style.position="fixed";box.style.top="0";(button.closest("dialog")||document.body).append(box);box.select();
        const ok=document.execCommand("copy");box.remove();
        if(!ok) {button.textContent="Select the text to copy";return;}
    }
    button.textContent="Copied";setTimeout(()=>button.textContent=original,1200);
}
function highlight(pre) {
    const code=pre.querySelector("code");
    syntax.decorate(code);
    const button=document.createElement("button");
    button.className="copy";button.textContent="Copy";
    button.onclick=()=>copy(button,code.textContent);
    pre.prepend(button);
}
// Adjacent Before / After images remain ordinary pictures in Markdown.
function compareImages() {
    for(const before of page.querySelectorAll('p > img[alt^="Before · "]')) {
        const first=before.parentElement, second=first.nextElementSibling;
        const after=second?.querySelector(':scope > img[alt^="After · "]');
        if(!after || first.textContent.trim() || second.textContent.trim()) continue;
        const figure=document.createElement("figure");
        figure.className="comparison";
        figure.innerHTML='<div class="frames"><span></span><input type="range" min="0" max="100" value="50" '+
            'aria-label="Compare captures. Move right to reveal the earlier frame."></div>'+
            '<figcaption><a target="_blank" rel="noopener"></a><a target="_blank" rel="noopener"></a></figcaption>';
        const frames=figure.querySelector(".frames"), slider=frames.querySelector("input");
        const links=figure.querySelectorAll("a");
        for(const [index,img] of [before,after].entries()){
            links[index].href=img.src;
            links[index].textContent=img.alt;
            img.width=1280;img.height=720;
            frames.prepend(img);
        }
        const update=()=>{
            frames.style.setProperty("--split",slider.value+"%");
            slider.setAttribute("aria-valuetext",slider.value+"% before, "+(100-slider.value)+"% after");
        };
        slider.oninput=update;
        update();
        first.replaceWith(figure);
        second.remove();
    }
}

function enrich() {
    for(const sample of page.querySelectorAll("td:last-child > code")) {
        if(!/^[\[{]/.test(sample.textContent)) continue;
        const target=sample.closest("tr").querySelector("a.entry");
        if(target){
            const a=document.createElement("a");
            a.href=target.getAttribute("href");
            a.textContent="View JSON";
            sample.replaceWith(a);
        }
    }
    for (const el of page.querySelectorAll("pre")) highlight(el);
    for(const t of page.querySelectorAll("table")) {
        const wrap=document.createElement("div");wrap.className="scroll";
        t.before(wrap);wrap.append(t);
    }
    compareImages();
    for(const el of page.querySelectorAll("img")) {
        if(el.closest(".comparison")) continue;
        el.width=1280;el.height=720;el.loading="lazy";
        const a=document.createElement("a");
        a.href=el.src;a.target="_blank";a.rel="noopener";
        el.before(a);a.append(el);
        const cap=document.createElement("figcaption");cap.textContent=el.alt;a.after(cap);
    }
    for (const c of page.querySelectorAll("code")) {
        if(c.closest("a,button,pre,td:first-child")) continue;
        const key=lookup.get(c.textContent);
        if(!key) continue;
        const a=document.createElement("a");
        a.href="#"+key;c.before(a);a.append(c);
    }
}
function lessonFiles(lesson,number) {
    const keys=Object.keys(lesson.files);
    function openFile(key){
        const file=document.createElement("dialog");
        file.className="source-viewer";
        file.setAttribute("aria-labelledby","source-title");
        file.innerHTML='<div><strong id="source-title">Lesson '+number+' · kavora/'+escapeHTML(key)+'</strong>'+
            '<button autofocus>Close</button></div>'+codeBlock(lesson.files[key],syntax.language(key));
        page.append(file);
        file.querySelector("button").onclick=()=>file.close();
        file.onclose=()=>file.remove();
        file.onclick=e=>{ if(e.target===file) file.close(); };
        highlight(file.querySelector("pre"));
        file.showModal();
    }
    for(const c of page.querySelectorAll("p code, li code, td code")){
        if(c.closest("a,button,pre")) continue;
        const name=c.textContent.replace(/^.*?kavora\//,"");
        const matches=keys.filter(k=>k===name||k.endsWith("/"+name));
        if(matches.length!==1) continue;
        const key=matches[0];
        const button=document.createElement("button");
        button.className="inline-file";
        button.title="View kavora/"+key+" at the end of lesson "+number;
        button.setAttribute("aria-label",button.title);
        button.setAttribute("aria-haspopup","dialog");
        c.before(button);button.append(c);
        button.onclick=()=>openFile(key);
    }
}
function example(lesson,number){
    const box=document.createElement("div");
    box.className="example";
    const title=number?"Afterglow "+number:"Amber";
    const file=number?"afterglow-"+number:"amber";
    box.innerHTML='<a download="'+file+'.zip" href="'+lesson.url+'">↓ Download '+title+' ZIP</a>'+
        '<details><summary>Browse '+Object.keys(lesson.files).length+' files'+(number>1?" and changes":"")+'</summary>'+
        '<div class="controls"><select aria-label="Pack file"></select><label><input type="checkbox"> Changes only</label></div>'+
        '<pre><code></code></pre></details>';
    page.querySelector("h1").after(box);
    const select=box.querySelector("select"), diff=box.querySelector("input");
    const {files,changes}=lesson;
    const names=new Set([...Object.keys(changes),...Object.keys(files)]);
    for (const name of names) {
        const status=changes[name];
        const prefix=number>1&&status?(status==="Added"?"+ ":status==="Removed"?"− ":"~ "):"";
        select.add(new Option(prefix+"kavora/"+name,name));
    }
    diff.parentElement.hidden=!(number>1);
    select.onchange=diff.onchange=()=>{
        const key=select.value, status=changes[key];
        box.querySelector("pre").scrollTop=0;
        const changesOnly=diff.checked && !!status && !["Added","Removed"].includes(status);
        const text=diff.checked ?
            status==="Added"?files[key]:status||"Unchanged from the last lesson.":
            files[key]??"Removed in this lesson.";
        syntax.paint(box.querySelector("code"),text,syntax.language(key),changesOnly);
    };
    select.onchange();
    if(!number) return;
    lessonFiles(lesson,number);
    const edits=document.createElement("section");
    edits.className="edit-list";
    const rootLabel=number===1?"Create these four files in order":"Files to change in lesson "+number;
    edits.innerHTML="<h3>"+rootLabel+"</h3><p>Open <code>shaderpacks/Afterglow/</code> in your editor. Select a path to see the finished file.</p>";
    const viewer=box.querySelector("details");

    const order=["pack.json","resources.json","programs/start.comp","passes.json"];
    const changed=number===1?order:Object.keys(changes).filter(k=>{
        if(k!=="pack.json") return true;
        const content=manifest=>{
            const {id,name,...settings}=JSON.parse(manifest);
            return JSON.stringify(settings);
        };
        return content(files[k])!==content(manual.lessons[number-1].files[k]);
    });
    for(const key of changed) {
        const status=changes[key];
        const action=status==="Added"?"Create":status==="Removed"?"Retire":"Edit";
        const row=document.createElement("button");
        row.innerHTML='<span>'+action+'</span><code>kavora/'+escapeHTML(key)+'</code>';
        row.onclick=()=>{
            viewer.open=true;
            select.value=key;
            diff.checked=false;
            select.onchange();
            viewer.scrollIntoView({block:"start"});
        };
        edits.append(row);
    }
    if(number>1){
        edits.insertAdjacentHTML("beforeend","<p>Keep the other files from lesson "+(number-1)+". A retired program can stay on disk until its replacement works. In your own copy, keep your pack ID and name.</p>");
    }
    if(number===1) page.querySelector("table").after(edits);
    else page.querySelector("h2").before(edits);
}
function render() {
    let hash;
    try { hash=decodeURIComponent(location.hash.slice(1)); } catch { hash=""; }
    if(hash==="search") {if(!current) hash="README";input.focus();if(hash==="search") return;}
    if(!hash) hash="README";
    let [section,anchor]=hash.split("/");
    let title,markup,heads=[];
    watch?.disconnect();$("toc").innerHTML="";$("turn").innerHTML="";
    if(Object.hasOwn(refs,hash)) {
        const r=refs[hash];
        title=r.name;section=r.page;
        markup=reference(hash,r);
        anchor="";
    } else if(section==="files"||section==="file") {
        const dir=hash.slice(section.length+1);
        if(section==="file"&&Object.hasOwn(files,dir)) {
            title=dir.split("/").pop();
            markup="<h1>"+escapeHTML(title)+"</h1><p>"+link("files/"+dir.slice(0,dir.lastIndexOf("/")+1),dir)+"</p>"+codeBlock(files[dir],syntax.language(dir));
            if(dir.startsWith("src/")) markup+="<p>"+link("symbols","GLSL function index")+"</p>";
        } else {
            title=dir||"Public files";
            markup="<h1>"+escapeHTML(title)+"</h1><ul>"+Object.keys(files).filter(k=>k.startsWith(dir))
                .map(k=>"<li>"+link("file/"+k,k.slice(dir.length))+"</li>").join("")+"</ul>";
        }
        anchor="";
    } else {
        if(!Object.hasOwn(pages,section)) section="README";
        const p=pages[section];
        title=p.title;heads=p.heads;markup=p.content;
        const keys=Object.keys(pages).filter(k=>paths.get(k).name===paths.get(section).name);
        const i=keys.indexOf(section);
        $("turn").innerHTML=(i>0?link(keys[i-1],"← "+pages[keys[i-1]].title):"<span></span>")+
            (i+1<keys.length?link(keys[i+1],pages[keys[i+1]].title+" →"):"");
    }
    page.innerHTML=markup;current=hash;
    navigate(section,hash);
    document.title=title+" · Kavora API 8";
    const number=parseInt(section,10);
    const lesson=manual.lessons[number||section];
    if(lesson) example(lesson,number);
    enrich();
    if(heads.length) {
        $("toc").innerHTML="<strong>On this page</strong>"+heads.map(([id,t,n])=>'<a class="'+(n==="3"?"sub":"")+'" href="#'+section+"/"+id+'">'+escapeHTML(t)+"</a>").join("");
        watch=new IntersectionObserver(entries=>{
            for(const e of entries) if(e.isIntersecting) for(const a of $("toc").querySelectorAll("a"))
                a.classList.toggle("active",a.hash.endsWith("/"+e.target.id));
        },{rootMargin:"-12% 0px -70%"});
        for(const [id] of heads) watch.observe($(id));
    }
    const target=anchor&&$(anchor);
    if(target&&page.contains(target)) {
        target.scrollIntoView({block:"start"});
        if(anchor.startsWith("row-")) target.style.background="var(--light)";
    } else window.scrollTo(0,0);
}
window.addEventListener("hashchange",render);
render();
