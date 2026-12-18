"use strict";

// Tokenize plain text only. Text nodes preserve both copying and preprocessor lines.
const syntax = (() => {
    const classes = new Map([
        ["json", "JSON"], ["glsl", "GLSL"], ["diff", "Changes"],
        ["powershell", "PowerShell"], ["properties", "Properties"], ["text", "Text"]
    ]);
    const keywords = new Set(("if else for while switch case default break continue return discard do " +
        "layout uniform in out inout flat smooth noperspective centroid sample buffer shared const readonly " +
        "writeonly restrict coherent volatile precise highp mediump lowp precision struct invariant attribute varying").split(" "));
    const types = /^(?:void|bool|int|uint|float|double|[biud]?vec[234]|d?mat[234](?:x[234])?|[ui]?(?:image|sampler)\w*|[iu]?int\d+_t|float\d+_t|rayQueryEXT|accelerationStructureEXT)$/;
    const tokens = /\/\/[^\n]*|\/\*[\s\S]*?(?:\*\/|$)|"(?:[^"\\\n]|\\.)*"|#\s*\w+|<[\w.:/-]+\.(?:glsl|vsh|fsh)>|0[xX][\da-fA-F]+[uU]?|(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?[uUfFlL]*|[a-zA-Z_]\w*/g;
    const json = /"(?:[^"\\\n]|\\.)*"(?=\s*:)|"(?:[^"\\\n]|\\.)*"|-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?|true|false|null/g;
    const shell = /#[^\n]*|'[^'\n]*'|"(?:[^"\\\n]|\\.)*"|\$[\w:]+|[-\w.\\]+/g;

    function language(file) {
        const extension=file.split(".").pop().toLowerCase();
        if (/^(?:vsh|fsh|glsl|vert|frag|comp|gsh)$/.test(extension)) return "glsl";
        return classes.has(extension) ? extension : "text";
    }
    function category(word,lang,tail) {
        if (lang==="json" && word.startsWith('"')) return /^\s*:/.test(tail)?"key":"str";
        if (lang==="powershell" && word.startsWith("#")) return "comment";
        if (lang==="powershell" && word.startsWith("$")) return "builtin";
        if (lang==="powershell" && word.startsWith("-")) return "key";
        if (word.startsWith("/")) return "comment";
        if (/^["'<]/.test(word)) return "str";
        if (word.startsWith("#")) return "directive";
        if (/^(?:true|false|null)$/.test(word)) return "literal";
        if (/^-?(?:[0-9]|\.\d)/.test(word)) return "num";
        if (keywords.has(word)) return "kw";
        if (types.test(word)) return "type";
        if (/^gl_|^[A-Z][A-Z0-9_]+$/.test(word)) return "builtin";
        if (/^\s*\(/.test(tail)) return "func";
        if (/^[A-Z]/.test(word)) return "type";
        return "";
    }
    function append(parent,kind,text) {
        if (!kind) {parent.append(text);return;}
        const span=document.createElement("span");
        span.className="tok-"+kind;
        span.textContent=text;
        parent.append(span);
    }
    function tokenize(parent,source,lang) {
        const regex=lang==="json"?json:lang==="powershell"?shell:tokens;
        let cursor=0;
        for(const match of source.matchAll(regex)) {
            const end=match.index+match[0].length;
            const kind=category(match[0],lang,source.slice(end,end+96));
            if(!kind) continue;
            if(match.index>cursor) parent.append(source.slice(cursor,match.index));
            append(parent,kind,match[0]);
            cursor=end;
        }
        if(cursor<source.length) parent.append(source.slice(cursor));
    }
    function paint(code,source,lang,changes=false) {
        const frag=document.createDocumentFragment();
        if(changes) {
            for(const line of source.split(/(?<=\n)/)) {
                if(/^(?:\+\+\+ |--- |@@)/.test(line)){
                    append(frag,"hunk",line);
                    continue;
                }
                const row=document.createElement("span");
                row.className="diff-line"+(line.startsWith("+")?" add":line.startsWith("-")?" del":"");
                tokenize(row,line,lang);
                frag.append(row);
            }
        } else if(lang==="properties") {
            for(const line of source.split(/(?<=\n)/)) {
                const i=line.indexOf("=");
                if(/^\s*[#!]/.test(line)) append(frag,"comment",line);
                else if(i>=0){append(frag,"key",line.slice(0,i));frag.append(line.slice(i));}
                else frag.append(line);
            }
        } else if(lang==="text") frag.append(source);
        else tokenize(frag,source,lang);
        code.replaceChildren(frag);
        code.dataset.language=lang;
        code.dataset.changes=String(changes);
        code.closest("pre").dataset.label=classes.get(lang)+(changes?" · Diff":"");
    }
    function decorate(code) {
        if(code.dataset.language) return;
        const declared=code.className.match(/\blanguage-([\w-]+)/)?.[1];
        paint(code,code.textContent,language(declared||"text"));
    }
    return {language,paint,decorate};
})();
