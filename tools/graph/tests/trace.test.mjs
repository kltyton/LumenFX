import test from 'node:test';
import assert from 'node:assert/strict';
import {columns,parseTrace,decodeTrace,encodeTrace,analyze,csvTrace} from '../trace.mjs';

const head=columns.join('\t')+'\n';
const row=(sequence,overrides={})=>{
    const s={sequence,startedNanos:'96423456789012345',recordingNanos:1500000,firstRejection:'',
        truncated:false,birthScale:1,...overrides};
    return columns.map(k=>s[k]??0).join('\t')+'\n';
};
test('LFTR preserves long clocks, labels and missing sequences in a subarray',()=>{
    const data=parseTrace(head+row(4)+row(6,{firstRejection:'几何,"满"',rejected:1,truncated:true,
        jsonBufferBytes:20,trackedBytes:18,trackedPeak:19,birthScale:.45}));
    const binary=encodeTrace(data);
    const buffer=new Uint8Array(binary.length+2);buffer.set(binary,1);
    assert.deepEqual(decodeTrace(buffer.subarray(1,-1)),data);
    assert.deepEqual(analyze(data),{alerts:[0,1],missing:4,rejected:1,truncated:1,deficit:1,reduced:1,
        peak:18,p50:1.5,p95:1.5,p99:1.5});
    assert.match(csvTrace(data),/"几何,""满"""/);
    assert.match(csvTrace(parseTrace(head+row(1,{firstRejection:'=1+1'}))),/"'=1[+]1"/);
    assert.equal(analyze(parseTrace(head)).p99,null);
});
test('reject excessive line and field counts before parsing counters',()=>{
    assert.throws(()=>parseTrace(head+'\n'.repeat(70000)),/65536/);
    assert.throws(()=>parseTrace(head+'\t'.repeat(50000)),/记录过长/);
    assert.throws(()=>parseTrace(head+row(1).trimEnd()+'\t'),/列数/);
});
test('invalid TSV and LFTR reject corrupt clocks, counters, scales, flags and lengths',()=>{
    for(const line of [row(0),row(1)+row(1),row(1)+row(2,{startedNanos:-1}),row(1,{boxes:-1}),
        row(1,{birthScale:2}),row(1,{startedNanos:'9223372036854775808'}),row(1,{truncated:'yes'})])
        assert.throws(()=>parseTrace(head+line));
    const b=encodeTrace(parseTrace(head+row(1)));
    for(const index of [0,4,8,b.length-3,b.length-1]) {
        const bad=b.slice();bad[index]=255;
        assert.throws(()=>decodeTrace(bad));
    }
    assert.throws(()=>decodeTrace(b.subarray(0,-1)));
    assert.throws(()=>decodeTrace(new Uint8Array([...b,0])));
});
