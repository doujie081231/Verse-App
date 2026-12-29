#!/usr/bin/env python3
"""把 Horizon 官方模组目录裁剪成 App 用的轻量索引。

官方 index.json 约 7MB，移动网络下直连 GitHub Pages 很慢；这里只保留
App 列表与安装需要的字段和每个项目的最新版本，gzip 后约 120KB。
输出由 GitHub Actions 上传到本仓库 release，App 通过 gh-proxy.com /
ghproxy.net 等镜像源下载，不再走官网服务器。
"""
import gzip
import io
import json
import sys
import urllib.request

SRC = "https://horizon-rust.github.io/horizon-mods/index.json"

PROJECT_KEYS = [
    "id", "kind", "name", "summary", "authors", "license", "icon", "source",
    "downloads", "categories", "tags",
]
VERSION_KEYS = ["version", "published", "game"]
FILE_KEYS = ["name", "url", "size", "sha256"]


def main(out_path: str) -> None:
    req = urllib.request.Request(
        SRC,
        headers={
            "User-Agent": "VerseApp-Mirror/1.0",
            "Accept": "application/json",
        },
    )
    with urllib.request.urlopen(req, timeout=60) as resp:
        raw = resp.read()
    data = json.loads(raw.decode("utf-8"))
    schema = data.get("schema", 1)
    if schema > 1:
        raise ValueError("unsupported schema %r" % (schema,))

    projects = []
    for p in data.get("projects") or []:
        q = {k: p[k] for k in PROJECT_KEYS if k in p}
        versions = []
        for v in p.get("versions") or []:
            f = v.get("file")
            if not isinstance(f, dict) or not f.get("url") or not f.get("sha256"):
                continue
            w = {k: v[k] for k in VERSION_KEYS if k in v}
            w["file"] = {k: f[k] for k in FILE_KEYS if k in f}
            versions.append(w)
            break
        q["versions"] = versions
        projects.append(q)

    if not projects:
        raise ValueError("empty projects")

    out = {
        "schema": 1,
        "generated": data.get("generated") or "",
        "mirror": True,
        "projects": projects,
    }
    body = json.dumps(out, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    buf = io.BytesIO()
    with gzip.GzipFile(filename="", mode="wb", fileobj=buf, compresslevel=9, mtime=0) as gz:
        gz.write(body)
    blob = buf.getvalue()
    with open(out_path, "wb") as fh:
        fh.write(blob)
    print(
        "projects=%d raw=%d gz=%d generated=%s"
        % (len(projects), len(body), len(blob), out["generated"])
    )


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "horizon-mods-index.json.gz")
