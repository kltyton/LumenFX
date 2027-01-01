import {check,finite} from './values.mjs';

// Both scalar and typed material programs use these exact guarded operations.
export const emitFormula=(op,args)=>functions[op][1](...args);
export const evaluateFormula=(op,args)=>functions[op][2](...args);
// Numbers and references to graph inputs are the only terminals. Every operation
// has a known arity and paired GLSL / external-CPU implementations.
const functions={
    add:[2,(a,b)=>a+' + '+b,(a,b)=>a+b],
    subtract:[2,(a,b)=>a+' - '+b,(a,b)=>a-b],
    multiply:[2,(a,b)=>a+' * '+b,(a,b)=>a*b],
    divide:[2,(a,b)=>'(abs('+b+') < 1e-7 ? 0.0 : '+a+' / '+b+')',(a,b)=>Math.abs(b)<1e-7?0:a/b],
    sin:[1,a=>'sin('+a+')',Math.sin],
    cos:[1,a=>'cos('+a+')',Math.cos],
    abs:[1,a=>'abs('+a+')',Math.abs],
    floor:[1,a=>'floor('+a+')',Math.floor],
    ceil:[1,a=>'ceil('+a+')',Math.ceil],
    fract:[1,a=>'fract('+a+')',a=>a-Math.floor(a)],
    sign:[1,a=>'sign('+a+')',Math.sign],
    sqrt:[1,a=>'sqrt(max(0.0, '+a+'))',a=>Math.sqrt(Math.max(a,0))],
    saturate:[1,a=>'clamp('+a+', 0.0, 1.0)',a=>Math.min(1,Math.max(0,a))],
    min:[2,(a,b)=>'min('+a+', '+b+')',Math.min],
    max:[2,(a,b)=>'max('+a+', '+b+')',Math.max],
    step:[2,(a,b)=>'step('+a+', '+b+')',(a,b)=>b<a?0:1],
    length:[2,(a,b)=>'length(vec2('+a+', '+b+'))',Math.hypot],
    pulse:[2,(a,b)=>'0.5 + 0.5 * sin('+a+' * 6.2831853 + '+b+')',(a,b)=>.5+.5*Math.sin(a*6.2831853+b)],
    mix:[3,(a,b,c)=>'mix('+a+', '+b+', '+c+')',(a,b,c)=>a*(1-c)+b*c],
    clamp:[3,(a,b,c)=>'clamp('+a+', min('+b+', '+c+'), max('+b+', '+c+'))',
        (a,b,c)=>Math.min(Math.max(b,c),Math.max(Math.min(b,c),a))],
    smooth:[1,a=>'smoothstep(0.0, 1.0, '+a+')',a=>a<=0?0:a>=1?1:a*a*(3-2*a)]
};
export const formulaFunctions=Object.fromEntries(Object.entries(functions).map(([op,[arity]])=>[op,arity]));
const rules={'+':['add',1],'-':['subtract',1],'*':['multiply',2],'/':['divide',2]};
const token=/\s*((?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?|[a-z]+|[-+*/(),])/y;
export function parseFormula(p,path) {
    const source=p.formula.trim();
    let next, offset=0, count=0;
    const assert=(yes,message)=>check(yes,'FORMULA',path+'.formula@'+offset,message);
    function advance() {
        if(offset===source.length){next='';return;}
        token.lastIndex=offset;
        const match=token.exec(source);
        assert(match,'Unexpected character');
        offset=token.lastIndex;
        assert(++count<=192,'More than 192 tokens');
        next=match[1];
    }
    function apply(op,args) {
        const [arity,,evaluate]=functions[op];
        assert(args.length===arity,op+' expects '+arity+' arguments');
        if(args.every(v=>typeof v==='number')) {
            const result=evaluate(...args);
            assert(finite(result),'Constant exceeds numeric range');
            return result;
        }
        return {op,args};
    }
    function parse(minimum,depth) {
        assert(depth<=24,'Expression nested too deeply');
        const t=next;
        assert(t,'Expected expression');
        advance();
        let left;
        if(t==='-') left=apply('subtract',[0,parse(3,depth+1)]);
        else if(t==='(') {
            left=parse(0,depth+1);
            assert(next===')','Missing closing parenthesis');
            advance();
        } else if(/^[abcd]$/.test(t)) left=p[t];
        else if(t==='pi') left=Math.PI;
        else if(/^[.\d]/.test(t)) {
            left=Number(t);
            assert(finite(left),'Invalid numeric literal');
        } else {
            assert(Object.hasOwn(functions,t),'Unknown function or variable '+t);
            assert(next==='(','Expected ( after '+t);
            advance();
            const args=[parse(0,depth+1)];
            while(next===','){advance();args.push(parse(0,depth+1));}
            assert(next===')','Expected ) after arguments');
            advance();
            left=apply(t,args);
        }
        while(Object.hasOwn(rules,next)&&rules[next][1]>=minimum) {
            const [op,precedence]=rules[next];
            advance();
            left=apply(op,[left,parse(precedence+1,depth+1)]);
        }
        return left;
    }
    advance();
    const tree=parse(0,0);
    assert(!next,'Unexpected token '+next);
    return tree;
}

// Convert the DAG once to bounded SSA instructions. Reference numbers index
// earlier instructions, preventing exponential source growth on shared branches.
export function program(outputs,channel,path,limit) {
    const lines=[], ir=[], intern=new Map(), refs=new Map();
    function visit(value,depth) {
        if(typeof value==='number')return {constant:value};
        if(refs.has(value))return refs.get(value);
        check(depth<=limit,'SHADER',path,'Shader nesting exceeds '+limit);
        if(value.slot)return {slot:value.slot,offset:value.offset??0,...(value.edge?{edge:value.edge}:{})};
        const [arity,glsl]=functions[value.op];
        const args=(value.args??[value.a,value.b].slice(0,arity)).map(x=>visit(x,depth+1));
        const key=JSON.stringify([value.op,args]);
        let result=intern.get(key);
        if(!result) {
            check(ir.length<limit,'SHADER',path,'At most '+limit+' shader instructions');
            result={index:ir.length};
            lines.push('float lfxValue'+ir.length+' = '+glsl(...args.map(emit))+';');
            ir.push({op:value.op,args});
            intern.set(key,result);
        }
        refs.set(value,result);
        return result;
    }
    function emit(x) {
        if(x.index!==undefined)return 'lfxValue'+x.index;
        if(x.slot!==undefined)return channel(x);
        return x.constant.toExponential(8);
    }
    const roots=outputs.map(x=>visit(x,0));
    return {lines,values:roots.map(emit),ir,roots};
}

export function evaluate({ir,roots},read) {
    const locals=[];
    function value(x) {
        if(x.index!==undefined)return locals[x.index];
        if(x.slot!==undefined)return read(x);
        return x.constant;
    }
    for(const {op,args} of ir)locals.push(Math.fround(functions[op][2](...args.map(value))));
    return roots.map(value);
}
