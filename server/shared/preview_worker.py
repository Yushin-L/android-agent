"""Runs inside the document-only mount and network namespace."""
import base64
import csv
import io
import json
import re
import subprocess
import sys
import zipfile
from itertools import islice
from pathlib import Path

suffix,page=sys.argv[1],int(sys.argv[2])
source=Path("/input"+suffix)
if zipfile.is_zipfile(source):
    with zipfile.ZipFile(source) as archive:
        if sum(i.file_size for i in archive.infolist())>180*1024*1024 or len(archive.infolist())>20000:
            raise ValueError("document size")


def run(*args):
    return subprocess.run(args,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,check=True).stdout


def table(rows,names):
    values=[]
    clipped=False
    for row in islice(rows,501):
        if len(values)==500:
            clipped=True
            break
        clipped |= len(row)>100
        values.append([str(v)[:1500] if v is not None else "" for v in row[:100]])
    return dict(kind="table",rows=values,sheets=names,clipped=clipped)


def render():
    if suffix==".xlsx":
        from openpyxl import load_workbook
        book=load_workbook(source,read_only=True,data_only=True,keep_links=False)
        names=[s.title for s in book.worksheets]
        return table(book[names[page-1]].values,names)
    if suffix in (".csv",".tsv"):
        with source.open(encoding="utf-8-sig",newline="") as stream:
            return table(csv.reader(stream,delimiter="," if suffix==".csv" else "\t"),[])
    if suffix in (".hwp",".hwpx"):
        count=json.loads(run("rhwp","info",source,"--json"))["pageCount"]
        if not 1<=page<=count:raise ValueError("page")
        manifest=json.loads(run("rhwp","export-png",source,"-p",str(page-1),"-o","/tmp","--dpi","120","--json"))
        image=Path(manifest["pages"][0]["path"]).read_bytes()
        return dict(kind="page",pages=count,image=base64.b64encode(image).decode())
    if suffix in (".pdf",".docx",".pptx"):
        pdf=source
        if suffix!=".pdf":
            pdf=Path("/tmp/input.pdf")
            args=["/usr/lib/libreoffice/program/soffice.bin","-env:UserInstallation=file:///tmp/lo","--headless","--convert-to","pdf","--outdir","/tmp",source]
            first=subprocess.run(args,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
            if first.returncode==81:run(*args)
            else:first.check_returncode()
        count=int(re.search(rb"^Pages:\s+(\d+)",run("pdfinfo",pdf),re.M)[1])
        if not 1<=page<=count:raise ValueError("page")
        run("pdftoppm","-f",str(page),"-l",str(page),"-scale-to","1500","-singlefile","-png",pdf,"/tmp/page")
        return dict(kind="page",pages=count,image=base64.b64encode(Path("/tmp/page.png").read_bytes()).decode())
    with source.open("rb") as stream:
        raw=stream.read(2*1024*1024+1)
    clipped=len(raw)>2*1024*1024
    text=raw[:2*1024*1024].decode("utf-8-sig",errors="replace")
    result=dict(kind="text",text=text,clipped=clipped)
    if suffix in (".md",".markdown"):
        from markdown_it import MarkdownIt
        # Preserve the original text for source view. Present YAML as metadata.
        header=re.match(r"\A---[ \t]*\r?\n(.*?)^(?:---|\.\.\.)[ \t]*\r?$(?:\n|\Z)",text,re.M|re.S)
        body=text
        if header and re.search(r"^[\w-]+:",header[1],re.M):
            result["metadata"]=header[1].rstrip()
            body=text[header.end():]
        result["markdown"]=MarkdownIt("commonmark",{"html":False}).enable("table").render(body)
    if suffix==".json" and not clipped:
        try:result["text"]=json.dumps(json.loads(text),ensure_ascii=False,indent=2)
        except ValueError:pass
    return result


print(json.dumps(render(),ensure_ascii=False))
