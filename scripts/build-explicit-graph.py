"""Rearranges the explicit check's steps so a graphics chip can run them.

Usage: python scripts/build-explicit-graph.py <nsfw_image_detector_int8.tflite> <output asset>
Needs: ai-edge-litert, flatbuffers, numpy.

A .tflite file holds a description of the steps, then the weights. LiteRT's graphics chip
code rejects this model for two reasons: some steps use five dimensions, and some treat the
1025 patches of one photo as 1025 separate photos. This writes a new description that does
the same arithmetic without either, and keeps the numbers inside it to sizes that 16 bits can
hold. The weights are not touched and not included, so the asset is small. PhotoSort joins it to the weights in the file it already has and checks the
SHA-256 of the result (FastExplicit.kt).

The script then runs both versions and stops unless every answer is the same.
"""
import collections
import gzip
import hashlib
import sys

import flatbuffers
import numpy as np
from ai_edge_litert import schema_py_generated as S
from ai_edge_litert.interpreter import Interpreter

src, dst = sys.argv[1:3]
raw=open(src,'rb').read(); m=S.ModelT.InitFromPackedBuf(raw,0); g=m.subgraphs[0]
B=S.BuiltinOperator; name={v:k for k,v in vars(B).items() if isinstance(v,int)}
code=[max(c.builtinCode,c.deprecatedBuiltinCode) for c in m.operatorCodes]
opn=lambda o:name[code[o.opcodeIndex]]
T=g.tensors
def const(i): b=m.buffers[T[i].buffer]; return b.data is not None and len(b.data)>0
def val(i,dt=np.int32): return np.frombuffer(bytes(m.buffers[T[i].buffer].data),dt)
out=set(g.outputs)|set(g.inputs); prod={t:o for o in g.operators for t in o.outputs}
def newconst(arr,nm,like):
    b=S.BufferT(); b.data=np.frombuffer(arr.tobytes(),np.uint8); m.buffers.append(b)
    t=S.TensorT(); t.shape=np.array(arr.shape,np.int32); t.type=like; t.buffer=len(m.buffers)-1; t.name=nm.encode(); T.append(t); return len(T)-1
def code_for(b,ver=1):
    for i,c in enumerate(code):
        if c==b: return i
F32,I32=S.TensorType.FLOAT32,S.TensorType.INT32
# 1. rotary step: four-dimensional pair swap by a constant matrix instead of a 5-D stack
R=np.zeros((64,64),np.float32)
for k in range(32): R[2*k,2*k+1]=-1; R[2*k+1,2*k]=1   # out[2k]=-x[2k+1], out[2k+1]=x[2k]
rot=newconst(R,'rotate_pairs',F32); drop=set(); n=0
for o in g.operators:
    if opn(o)!='CONCATENATION' or len(T[o.outputs[0]].shape)!=5: continue
    a,b=[prod[i] for i in o.inputs]                      # reshapes
    pa,pb=prod[a.inputs[0]],prod[b.inputs[0]]
    neg,pos=pa,pb; assert opn(neg)=='MUL' and opn(pos)=='STRIDED_SLICE'
    c=[i for i in neg.inputs if const(i)]; assert val(c[0],np.float32).tolist()==[-1.0]
    odd=prod[[i for i in neg.inputs if not const(i)][0]]; assert opn(odd)=='STRIDED_SLICE'
    assert odd.inputs[0]==pos.inputs[0]
    assert val(odd.inputs[1]).tolist()[-1]==1 and val(pos.inputs[1]).tolist()[-1]==0 and val(odd.inputs[3]).tolist()==val(pos.inputs[3]).tolist()==[1,1,1,2]
    last=[q for q in g.operators if o.outputs[0] in q.inputs]; assert len(last)==1 and opn(last[0])=='RESHAPE'; last=last[0]
    x=odd.inputs[0]; assert list(T[x].shape)==list(T[last.outputs[0]].shape)
    last.opcodeIndex=code_for(B.FULLY_CONNECTED); last.inputs=[x,rot,-1]
    last.builtinOptionsType=S.BuiltinOptions.FullyConnectedOptions; q=S.FullyConnectedOptionsT(); q.keepNumDims=True; last.builtinOptions=q
    drop|={id(z) for z in (o,a,b,neg,pos,odd)}; n+=1
print('rotary steps',n); g.operators=[o for o in g.operators if id(o) not in drop]
# 2. shapes: keep one photo in the first place everywhere
for i,t in enumerate(T):
    if const(i) or i in out or t.type!=F32: continue
    s=list(t.shape)
    if not any(i in o.outputs for o in g.operators): continue
    if len(s)==1: s=[1,s[0],1]
    elif len(s)==2 and s[0]!=1: s=[1]+s
    elif len(s)==3 and s[0]==12: s=[1]+s
    t.shape=np.array(s,np.int32); t.shapeSignature=None
alias={}
def res(i):
    while i in alias: i=alias[i]
    return i
keep=[]
for o in g.operators:
    o.inputs=[res(i) for i in o.inputs]; k=opn(o)
    if k=='RESHAPE':
        a,b=list(T[o.inputs[0]].shape),list(T[o.outputs[0]].shape)
        if a==b and o.outputs[0] not in out: alias[o.outputs[0]]=o.inputs[0]; continue
        o.inputs=[o.inputs[0],newconst(np.array(b,np.int32),'shape',I32)]
        if o.builtinOptions is not None: o.builtinOptions.newShape=np.array(b,np.int32)
    elif k=='MEAN': 
        ax=val(o.inputs[1]).tolist()
        if ax==[1]: assert o.builtinOptions.keepDims or len(T[o.outputs[0]].shape)==2; keep.append(o); continue
        assert ax==[0,2] and T[o.inputs[0]].shape[0]==1 and len(T[o.outputs[0]].shape)==3,(ax,T[o.outputs[0]].shape)
        o.inputs=[o.inputs[0],newconst(np.array([2],np.int32),'axis',I32)]; o.builtinOptions.keepDims=True
    elif k=='FULLY_CONNECTED' and len(T[o.inputs[0]].shape)>2: o.builtinOptions.keepNumDims=True
    keep.append(o)
g.operators=keep; print(len(keep),collections.Counter(map(opn,keep)))
# 3. keep numbers inside what 16 bits can hold, which is twice as quick.
# The most is 65,504, and graphics chips may round anything under 0.00006 to zero. 37 steps even
# out the values by squaring them and dividing by the average square. In some the squares reached
# 500,000. In one the average was as low as 0.0001, too small to be shrunk with the rest: zero
# there makes every answer unusable. So each step has its own scale, chosen from the numbers seen
# in 20 photos. A power of two changes no digits, and the step cancels it out again.
SCALE = dict.fromkeys((2, 27, 28, 30, 31, 33, 34), 0.125) | dict.fromkeys((18, 19, 21, 22, 24, 25, 32, 36), 0.25) | {35: 2.0}
made = {t: o for o in keep for t in o.outputs}
scales = {v: newconst(np.array([v], np.float32), "scale", F32) for v in set(SCALE.values())}
before = {}
steps = 0
for o in keep:
    if opn(o) != "RSQRT":
        continue
    steps += 1
    if steps - 1 not in SCALE:
        continue
    by = SCALE[steps - 1]
    add = made[o.inputs[0]]
    spread, tiny = [(i, j) for i, j in (add.inputs, add.inputs[::-1]) if const(j)][0]
    square = made[made[spread].inputs[0]]
    assert opn(add) == "ADD" and opn(made[spread]) == "MEAN" and opn(square) == "SQUARED_DIFFERENCE"
    (mean,) = [made[i] for i in square.inputs if i in made and opn(made[i]) == "MEAN" and made[i].inputs[0] in square.inputs]
    x = mean.inputs[0]
    scale = [q for q in keep if o.outputs[0] in q.inputs]
    (last,) = [q for q in keep if opn(q) == "MUL" and x in q.inputs and any(i in (*scale[0].outputs, o.outputs[0]) for i in q.inputs)]
    t = S.TensorT()
    t.shape, t.type, t.buffer, t.name = np.array(T[x].shape, np.int32), F32, 0, b"scaled;%d" % (steps - 1)
    T.append(t)
    q = S.OperatorT()
    q.opcodeIndex, q.inputs, q.outputs = code_for(B.MUL), [x, scales[by]], [len(T) - 1]
    q.builtinOptionsType, q.builtinOptions = S.BuiltinOptions.MulOptions, S.MulOptionsT()
    before[id(mean)] = q
    for z in (mean, square, last):
        z.inputs = [len(T) - 1 if i == x else i for i in z.inputs]
    add.inputs = [spread, newconst(val(tiny, np.float32).reshape(T[tiny].shape) * np.float32(by**2), "tiny", F32)]
assert steps == 37 and len(before) == len(SCALE)
keep = [z for o in keep for z in ([before[id(o)]] if id(o) in before else []) + [o]]
g.operators = keep
# 4. leave out what nothing uses
used={i for o in keep for i in list(o.inputs)+list(o.outputs) if i>=0}|out
remap={}; nt=[]
for i in range(len(T)):
    if i in used: remap[i]=len(nt); nt.append(T[i])
for o in keep: o.inputs=[remap.get(i,-1) for i in o.inputs]; o.outputs=[remap[i] for i in o.outputs]
for sd in m.signatureDefs or []:
    for z in (sd.inputs or [])+(sd.outputs or []): z.tensorIndex=remap[z.tensorIndex]
g.inputs=[remap[i] for i in g.inputs]; g.outputs=[remap[i] for i in g.outputs]; g.tensors=nt
f = flatbuffers.Builder(2 * 10**6)
f.Finish(m.Pack(f), b"TFL3")
head = bytes(f.Output())
start = min(b.offset for b in m.buffers if b.offset and b.offset > 1)
assert len(head) <= start, "the new description must fit where the old one was"
new = head + bytes(start - len(head)) + raw[start:]


def answers(model, pictures):
    i = Interpreter(model_content=model, num_threads=4)
    i.allocate_tensors()
    for p in pictures:
        i.set_tensor(i.get_input_details()[0]["index"], p)
        i.invoke()
        yield i.get_tensor(i.get_output_details()[0]["index"]).ravel().copy()


r = np.random.default_rng(1)
pictures = [r.normal(size=(1, 3, 448, 448)).astype("f4") * k for k in (0.3, 1, 2)]
pictures += [np.kron(r.normal(size=(1, 3, 7 * k, 7 * k)), np.ones((1, 1, 64 // k, 64 // k))).astype("f4") for k in (1, 2, 4, 8)]
worst = max(np.abs(a - b).max() for a, b in zip(answers(raw, pictures), answers(new, pictures)))
print("largest difference in any answer:", worst)
assert worst < 1e-5
with open(dst, "wb") as out:
    out.write(gzip.compress(head, 9, mtime=0))
print("weights start at", start, "| bytes", len(new), "| sha256", hashlib.sha256(new).hexdigest())
