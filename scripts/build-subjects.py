"""Builds app/src/main/assets/subjects.bin from scripts/subjects.txt.

Turns each subject into a vector with SigLIP 2's text half (google/siglip2-base-patch16-224,
Apache-2.0), so the phone can name photos without that model. Needs torch and transformers.

Usage: python3 scripts/build-subjects.py <folder with the Hugging Face model> <output>
File: gzip of big-endian int count, int size, float scale, float bias, then for each subject
a Java modified UTF-8 name and `size` signed bytes (the vector, scaled so its largest value is 127).
"""
import gzip, os, struct, sys
import torch
from transformers import AutoModel, AutoTokenizer

folder, out = sys.argv[1:3]
rows = [l.strip().split(" | ") for l in open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "subjects.txt")) if l.strip() and not l.startswith("#")]
tok = AutoTokenizer.from_pretrained(folder); model = AutoModel.from_pretrained(folder).eval()
total = 0
with torch.no_grad():
    for prompt in ("this is a photo of {}.", "{}"):
        t = tok([prompt.format(d.lower()) for _, d in rows], padding="max_length", max_length=64, truncation=True, return_tensors="pt")
        v = model.text_model(input_ids=t["input_ids"]).pooler_output
        total = total + torch.nn.functional.normalize(v, dim=-1)
v = torch.nn.functional.normalize(total, dim=-1)
data = struct.pack(">iiff", len(rows), v.shape[1], model.logit_scale.exp().item(), model.logit_bias.item())
for (name, _), x in zip(rows, v):
    n = name.encode()
    data += struct.pack(">H", len(n)) + n + bytes((round(a) & 255) for a in (x / x.abs().max() * 127).tolist())
with open(out, "wb") as f, gzip.GzipFile(fileobj=f, mode="wb", mtime=0, filename="") as g: g.write(data)
print(len(rows), "subjects", os.path.getsize(out), "bytes")
