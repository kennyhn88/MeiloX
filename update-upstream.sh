#!/usr/bin/env bash
set -euo pipefail

script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
repo_root="$(git -C "$script_dir" rev-parse --show-toplevel)"
cd "$repo_root"

branch="$(git branch --show-current)"
if [[ "$branch" != "am-music-beta253" ]]; then
  echo "请先切换到 am-music-beta253 分支；当前分支：${branch:-（detached HEAD）}" >&2
  exit 2
fi

if [[ -n "$(git status --porcelain)" ]]; then
  echo "工作区有未提交改动。请先提交或暂存，避免更新时混淆本地修改。" >&2
  exit 2
fi

if ! git remote get-url upstream >/dev/null 2>&1; then
  git remote add upstream https://github.com/NEORUAA/MeiloX.git
fi

git fetch --prune upstream main
git merge --no-edit upstream/main
