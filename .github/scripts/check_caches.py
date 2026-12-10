#!/usr/bin/env python3
"""Checks that no cache a fork's pull request can restore ever holds the private test kit.

Any workflow run, a fork's pull request included, can restore a cache entry written on the
default branch (and on the branch a pull request targets), and a fork's pull request runs the
fork's own workflow file, so it can ask for any key. A key namespace protects nothing: what must
hold is that no job that has the kit writes a cache that could contain it.

A job has the kit when it can read the secret PCX_REPO_TOKEN (the read token for
repo.pcx.sh/private): the kit then arrives as the plugwright Gradle plugin and MockBukkit in
~/.gradle/caches (io.github.drownek, org.mockbukkit.mockbukkit), and as the e2e runner's tarball
in src/test/e2e/.kit, node_modules and the npm cache (~/.npm). So, in every workflow here and in
every composite action under .github/actions:

- an actions/cache step never caches the Gradle user home, the whole of ~/.m2, the kit's groups
  (drownek, plugwright), node_modules, the npm cache, the runner's .kit directory or $RUNNER_TEMP;
- a job that can read PCX_REPO_TOKEN decides whether it has the token before setup-gradle runs (a
  step with id `kit` whose output `kit` is 'true' or 'false'), and its setup-gradle step is
  read-only whenever that output is 'true' (cache-read-only names steps.kit.outputs.kit ==
  'true'), so ~/.gradle is never saved by such a job;
- such a job has no setup-java or setup-node step that caches (their `cache` input saves
  ~/.gradle or ~/.npm; setup-node must also say package-manager-cache: false), and the token is
  never given to a whole workflow;
- the old deploy-key secret PLUGWRIGHT_KIT_KEY is referenced nowhere.

Run it from the repository root: python3 .github/scripts/check_caches.py. --self-test checks
that it refuses the patterns it exists to refuse.
"""
import pathlib
import sys

import yaml

ROOT = pathlib.Path(__file__).resolve().parents[2]
TOKEN = "secrets.PCX_REPO_TOKEN"
OLD_KEY = "PLUGWRIGHT_KIT_KEY"
FORBIDDEN_CACHE_PATHS = ("drownek", "plugwright", "pcx-forks", ".gradle",
                         "runner_temp", "node_modules", ".npm", "npm-cache", "/.kit", ".kit/")
KIT_READ_ONLY = "steps.kit.outputs.kit == 'true'"


def uses(step, action):
    return str(step.get("uses", "")).split("@")[0] == action


def cache_problems(where, steps):
    problems = []
    for step in steps:
        if not (uses(step, "actions/cache") or uses(step, "actions/cache/save")):
            continue
        paths = [p.strip() for p in str((step.get("with") or {}).get("path", "")).splitlines() if p.strip()]
        for path in paths:
            low = path.lower()
            bad = [word for word in FORBIDDEN_CACHE_PATHS if word in low]
            if bad or low.rstrip("/") in ("~/.m2", "~/.m2/repository") or low.startswith(".kit"):
                problems.append(f"{where}: step '{step.get('name')}' caches {path}, which can hold the private test kit")
    return problems


def setup_cache_problems(where, steps):
    problems = []
    for step in steps:
        options = step.get("with") or {}
        if uses(step, "actions/setup-java") and str(options.get("cache", "")).strip():
            problems.append(f"{where}: setup-java caches {options.get('cache')} in a job with the test kit")
        if uses(step, "actions/setup-node"):
            if str(options.get("cache", "")).strip():
                problems.append(f"{where}: setup-node caches {options.get('cache')} in a job with the test kit")
            if str(options.get("package-manager-cache", "")).lower() != "false":
                problems.append(f"{where}: setup-node may cache the npm cache in a job with the test kit "
                                "(package-manager-cache must be false)")
    return problems


def job_problems(where, job):
    steps = job.get("steps") or []
    problems = cache_problems(where, steps)
    if TOKEN not in yaml.safe_dump(job):
        return problems
    problems += setup_cache_problems(where, steps)
    kit = [i for i, s in enumerate(steps) if s.get("id") == "kit"]
    gradle = [i for i, s in enumerate(steps) if uses(s, "gradle/actions/setup-gradle")]
    if not kit:
        problems.append(f"{where}: no step with id 'kit' decides whether the job has the test kit")
    for i in gradle:
        options = steps[i].get("with") or {}
        if str(options.get("cache-disabled", "")).lower() == "true":
            continue
        if KIT_READ_ONLY not in str(options.get("cache-read-only", "")):
            problems.append(f"{where}: setup-gradle may save ~/.gradle with the test kit in it "
                            f"(cache-read-only must name {KIT_READ_ONLY})")
        if str(options.get("cache-write-only", "")).lower() not in ("", "false"):
            problems.append(f"{where}: setup-gradle is write-only")
        if kit and i < kit[0]:
            problems.append(f"{where}: setup-gradle runs before the step that decides whether the job has the kit")
    return problems


def check(files):
    problems = []
    for path in files:
        text = path.read_text()
        doc = yaml.safe_load(text)
        rel = path.relative_to(ROOT) if path.is_relative_to(ROOT) else path
        if OLD_KEY in text:
            problems.append(f"{rel}: still names {OLD_KEY}, the deploy key the repository token replaced")
        if "runs" in doc:
            steps = doc["runs"].get("steps") or []
            problems += cache_problems(str(rel), steps)
            problems += setup_cache_problems(str(rel), steps)
        if TOKEN in yaml.safe_dump(doc.get("env") or {}):
            problems.append(f"{rel}: PCX_REPO_TOKEN in the workflow's env reaches every job and step")
        for name, job in (doc.get("jobs") or {}).items():
            if TOKEN in yaml.safe_dump(job.get("env") or {}):
                problems.append(f"{rel} job {name}: PCX_REPO_TOKEN in the job's env reaches every step")
            problems += job_problems(f"{rel} job {name}", job)
    return problems


def self_test():
    import tempfile
    token_build = """
      - name: Build
        run: ./gradlew build
        env:
          PCX_REPO_TOKEN: ${{ secrets.PCX_REPO_TOKEN }}
"""
    leaky = {
        "cached kit in ~/.m2": """
runs:
  using: composite
  steps:
    - uses: actions/cache@x
      with:
        path: ~/.m2/repository/io/github/drownek
        key: k
""",
        "cached Gradle module cache": """
jobs:
  build:
    steps:
      - uses: actions/cache@x
        with:
          path: |
            ~/.gradle/caches/modules-2
          key: k
""",
        "cached node_modules": """
jobs:
  build:
    steps:
      - uses: actions/cache@x
        with:
          path: hardcoreban-backend/src/test/e2e/node_modules
          key: k
""",
        "cached npm cache": """
jobs:
  build:
    steps:
      - uses: actions/cache/save@x
        with:
          path: ~/.npm
          key: k
""",
        "cached runner tarball": """
jobs:
  build:
    steps:
      - uses: actions/cache@x
        with:
          path: hardcoreban-backend/src/test/e2e/.kit
          key: k
""",
        "writable gradle home with the token": """
jobs:
  build:
    steps:
      - id: kit
        run: echo
      - uses: gradle/actions/setup-gradle@x
""" + token_build,
        "kit decided too late": """
jobs:
  build:
    steps:
      - uses: gradle/actions/setup-gradle@x
        with:
          cache-read-only: ${{ steps.kit.outputs.kit == 'true' }}
      - id: kit
        run: echo
""" + token_build,
        "no kit step": """
jobs:
  build:
    steps:
      - uses: gradle/actions/setup-gradle@x
        with:
          cache-read-only: true
""" + token_build,
        "setup-java caching gradle with the token": """
jobs:
  build:
    steps:
      - id: kit
        run: echo
      - uses: actions/setup-java@x
        with:
          cache: gradle
""" + token_build,
        "setup-node caching npm with the token": """
jobs:
  build:
    steps:
      - id: kit
        run: echo
      - uses: actions/setup-node@x
        with:
          node-version: 22
""" + token_build,
        "token in the workflow env": """
env:
  PCX_REPO_TOKEN: ${{ secrets.PCX_REPO_TOKEN }}
jobs:
  build:
    steps:
      - run: ./gradlew build
""",
        "old deploy key": """
jobs:
  build:
    steps:
      - uses: ./.github/actions/bootstrap-forks
        with:
          plugwright-kit-key: ${{ secrets.PLUGWRIGHT_KIT_KEY }}
""",
    }
    failed = False
    with tempfile.TemporaryDirectory() as tmp:
        for name, text in leaky.items():
            path = pathlib.Path(tmp, "w.yml")
            path.write_text(text)
            if not check([path]):
                print(f"self-test: '{name}' was not refused")
                failed = True
    return failed


def main():
    if "--self-test" in sys.argv:
        if self_test():
            sys.exit(1)
        print("self-test: every leaky pattern refused")
    files = sorted((ROOT / ".github/workflows").glob("*.y*ml")) + sorted((ROOT / ".github/actions").glob("*/action.y*ml"))
    problems = check(files)
    for problem in problems:
        print(f"::error::{problem}")
    if problems:
        sys.exit(1)
    print(f"caches: no cache of {len(files)} workflow and action files can hold the test kit")


if __name__ == "__main__":
    main()
