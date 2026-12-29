#!/usr/bin/env python3
"""Prints failed tests from the last Gradle test run, briefly."""
import glob, re, sys, html
for f in glob.glob('**/build/test-results/**/*.xml', recursive=True) + glob.glob('**/build/outputs/androidTest-results/**/*.xml', recursive=True):
    text = open(f, encoding='utf-8').read()
    for m in re.finditer(r'<testcase name="([^"]+)"[^>]*>\s*<failure[^>]*>(.*?)</failure>', text, re.S):
        lines = html.unescape(m[2]).strip().splitlines()
        own = [l.strip() for l in lines if 'photosort' in l][:4]
        print(m[1], '|', lines[0][:300], '|', *own, sep='\n  ')
