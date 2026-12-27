#!/usr/bin/env python3
"""Rebuilds the offline place list from GeoNames cities1000 (CC BY 4.0).

Usage: python3 scripts/build-places.py cities1000.zip app/src/main/assets/places.tsv.gz
"""
import gzip, io, sys, zipfile

rows = []
with zipfile.ZipFile(sys.argv[1]) as z, z.open("cities1000.txt") as f:
    for line in io.TextIOWrapper(f, "utf-8"):
        c = line.rstrip("\n").split("\t")
        # Skip parts of towns, and historical, abandoned and destroyed places.
        if c[7] in ("PPLX", "PPLH", "PPLQ", "PPLW", "PPLCH"):
            continue
        rows.append((c[8], c[1], f"{float(c[4]):.4f}", f"{float(c[5]):.4f}"))
rows.sort()
with open(sys.argv[2], "wb") as raw, gzip.GzipFile(fileobj=raw, mode="wb", mtime=0, compresslevel=9) as g:
    g.write("# GeoNames (geonames.org), CC BY 4.0. Trimmed to name, position and country.\n".encode())
    for cc, name, lat, lon in rows:
        g.write(f"{name}\t{lat}\t{lon}\t{cc}\n".encode())
print(len(rows), "places")
