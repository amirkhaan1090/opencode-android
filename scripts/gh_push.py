#!/usr/bin/env python3
"""Push the working tree to GitHub through the Git Data API (no git remote needed).

usage: gh_push.py "commit message"   (run from the repo root)
Auth is injected on the wire for api.github.com; no token is read here.
Only blobs whose content differs from the remote tree are uploaded; files missing locally are deleted remotely.
"""
import base64, hashlib, json, os, sys, urllib.error, urllib.request

REPO = os.environ.get("GH_REPO", "amirkhaan1090/opencode-android")
BRANCH = os.environ.get("GH_BRANCH", "main")
API = f"https://api.github.com/repos/{REPO}"
SKIP_DIRS = {".git", "build", ".gradle", ".idea", "__pycache__", ".kotlin"}


def call(method, path, body=None):
    req = urllib.request.Request(API + path, method=method, data=None if body is None else json.dumps(body).encode(),
                                 headers={"Accept": "application/vnd.github+json", "Content-Type": "application/json",
                                          "User-Agent": "gh-push"})
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.loads(r.read() or b"null")


def git_sha(data: bytes) -> str:
    return hashlib.sha1(b"blob %d\0" % len(data) + data).hexdigest()


def local_files(root="."):
    out = {}
    for d, dirs, files in os.walk(root):
        dirs[:] = [x for x in dirs if x not in SKIP_DIRS]
        for f in files:
            p = os.path.relpath(os.path.join(d, f), root).replace(os.sep, "/")
            if p == "local.properties" or p.endswith(".iml"):
                continue
            out[p] = os.path.join(d, f)
    return out


def main():
    msg = sys.argv[1] if len(sys.argv) > 1 else "Update"
    try:
        head = call("GET", f"/git/ref/heads/{BRANCH}")["object"]["sha"]
    except urllib.error.HTTPError as e:
        if e.code != 404:
            raise
        head = call("GET", "/git/ref/heads/main")["object"]["sha"]
        call("POST", "/git/refs", {"ref": f"refs/heads/{BRANCH}", "sha": head})
        print("created branch", BRANCH)
    base_tree = call("GET", f"/git/commits/{head}")["tree"]["sha"]
    remote = {e["path"]: e for e in call("GET", f"/git/trees/{base_tree}?recursive=1")["tree"] if e["type"] == "blob"}
    files = local_files()
    tree = []
    for path, full in sorted(files.items()):
        data = open(full, "rb").read()
        mode = "100755" if os.access(full, os.X_OK) and path.endswith((".sh", ".py")) else "100644"
        r = remote.get(path)
        if r and r["sha"] == git_sha(data) and r["mode"] == mode:
            continue
        blob = call("POST", "/git/blobs", {"content": base64.b64encode(data).decode(), "encoding": "base64"})
        tree.append({"path": path, "mode": mode, "type": "blob", "sha": blob["sha"]})
        print("up", path)
    for path in remote:
        # never delete CI-fetched native libs that only exist remotely
        if path not in files and not path.startswith("app/src/full/jniLibs/"):
            tree.append({"path": path, "mode": "100644", "type": "blob", "sha": None})
            print("rm", path)
    if not tree:
        print("nothing to push; head", head)
        return
    new_tree = call("POST", "/git/trees", {"base_tree": base_tree, "tree": tree})["sha"]
    commit = call("POST", "/git/commits", {"message": msg, "tree": new_tree, "parents": [head]})["sha"]
    call("PATCH", f"/git/refs/heads/{BRANCH}", {"sha": commit, "force": BRANCH != "main"})
    print("pushed", commit)


if __name__ == "__main__":
    main()
