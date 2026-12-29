#!/usr/bin/env python3
"""CI helper. usage:
  gh_ci.py status            -> latest run for main head (id, status, conclusion)
  gh_ci.py errors RUN_ID     -> Kotlin/build errors from failed jobs
  gh_ci.py artifact RUN_ID NAME DEST_DIR -> download + unzip an artifact
"""
import io, json, os, re, sys, urllib.request, zipfile

REPO = os.environ.get("GH_REPO", "amirkhaan1090/opencode-android")
API = f"https://api.github.com/repos/{REPO}"


def get(path, raw=False):
    req = urllib.request.Request(path if path.startswith("http") else API + path,
                                 headers={"Accept": "application/vnd.github+json", "User-Agent": "gh-ci"})
    with urllib.request.urlopen(req, timeout=100) as r:
        b = r.read()
        return b if raw else json.loads(b)


def status():
    head = get("/git/ref/heads/main")["object"]["sha"]
    runs = get(f"/actions/runs?head_sha={head}")["workflow_runs"]
    print("head", head)
    for r in runs:
        print(r["id"], r["name"], r["status"], r["conclusion"], r["created_at"], r["updated_at"])
        for j in get(f"/actions/runs/{r['id']}/jobs")["jobs"]:
            steps = [(s["name"], s["status"], s["conclusion"]) for s in j["steps"]]
            cur = [s for s in steps if s[1] != "completed"]
            print("  job", j["id"], j["status"], j["conclusion"], "current:", cur[:1], "failed:", [s[0] for s in steps if s[2] == "failure"])


def errors(run):
    for j in get(f"/actions/runs/{run}/jobs")["jobs"]:
        if j["conclusion"] != "failure":
            continue
        log = get(f"/actions/jobs/{j['id']}/logs", raw=True).decode("utf-8", "replace")
        open(f"/tmp/job_{j['id']}.log", "w").write(log)
        lines = [re.sub(r"^\S+Z ", "", l) for l in log.splitlines()]
        errs = [l for l in lines if l.startswith("e: ") or "error:" in l.lower() or "What went wrong" in l or "FAILED" in l]
        seen = set()
        for l in errs:
            if l not in seen:
                seen.add(l); print(l[:400])
        print("full log: /tmp/job_%s.log (%d lines)" % (j["id"], len(lines)))


def artifact(run, name, dest):
    arts = get(f"/actions/runs/{run}/artifacts")["artifacts"]
    a = next(x for x in arts if x["name"] == name)
    data = get(a["archive_download_url"], raw=True)
    os.makedirs(dest, exist_ok=True)
    zipfile.ZipFile(io.BytesIO(data)).extractall(dest)
    for f in os.listdir(dest):
        print(os.path.join(dest, f), os.path.getsize(os.path.join(dest, f)))


if __name__ == "__main__":
    c = sys.argv[1]
    if c == "status": status()
    elif c == "errors": errors(sys.argv[2])
    elif c == "artifact": artifact(sys.argv[2], sys.argv[3], sys.argv[4])
