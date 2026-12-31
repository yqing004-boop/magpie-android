#!/usr/bin/env python3
"""Resolve the kernel source ref/version and whether an automatic build is needed.

Scheduled runs compare the official manifest version with existing kernel Actions
artifacts.  Manual runs may pass explicit values or leave "auto".
Prints GitHub Actions output key=value lines to stdout.
"""
import json
import os
import re
import sys
import urllib.request

TIMEOUT = 25


def fetch_json(url, token=None):
    headers = {"Accept": "application/vnd.github+json", "User-Agent": "magpie-android-kernel-ci"}
    if token:
        headers["Authorization"] = "Bearer " + token
    with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=TIMEOUT) as r:
        return json.load(r)


def latest_manifest():
    return fetch_json("https://usemagpie.ai/api/latest")


def put(v):
    print(str(v).replace("\n", " ").replace("\r", " "))


def main():
    event = os.environ.get("GITHUB_EVENT_NAME", "")
    manual_ref = (os.environ.get("INPUT_UPSTREAM_REF") or "").strip()
    manual_ver = (os.environ.get("INPUT_VERSION") or "").strip()
    manual = event == "workflow_dispatch" and (manual_ref not in ("", "auto") or manual_ver not in ("", "auto"))
    try:
        if manual:
            ref = manual_ref if manual_ref not in ("", "auto") else None
            ver = manual_ver if manual_ver not in ("", "auto") else None
            if ver is None and ref and re.match(r"^v?\d+(\.\d+)+$", ref):
                ver = ref.lstrip("v")
            if ref is None:
                raise RuntimeError("workflow_dispatch needs upstream_ref when version is explicit")
            print("should_build=true")
            print("upstream_ref=" + ref)
            print("version=" + (ver or ref.lstrip("v")))
            print("reason=manual")
            return
        manifest = latest_manifest()
        version = str(manifest.get("version", "")).strip()
        if not re.match(r"^\d+(\.\d+)+$", version):
            raise RuntimeError("bad manifest version")
        ref = "v" + version
        # Check whether a complete, unexpired prebuild artifact already exists
        # instead of publishing it to Releases.
        repo = os.environ.get("GITHUB_REPOSITORY", "")
        token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
        if not repo:
            raise RuntimeError("GITHUB_REPOSITORY missing")
        artifacts = fetch_json(
            "https://api.github.com/repos/%s/actions/artifacts?per_page=100" % repo, token
        )
        artifact_name = "magpie-bun-kernel-" + version
        for artifact in artifacts.get("artifacts", []):
            if artifact.get("expired"):
                continue
            if artifact.get("name") == artifact_name:
                print("should_build=false")
                print("version=" + version)
                print("reason=already-prebuild")
                return
        print("should_build=true")
        print("upstream_ref=" + ref)
        print("version=" + version)
        print("reason=new-version")
    except Exception as e:
        # A flaky check must not start a build. A scheduled run fails softly and retries in 4h.
        print("should_build=false", file=sys.stdout)
        print("reason=check-failed:" + str(e).splitlines()[0][:120], file=sys.stdout)
        if os.environ.get("GITHUB_EVENT_NAME") == "workflow_dispatch":
            raise


if __name__ == "__main__":
    main()
