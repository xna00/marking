#!/usr/bin/env node
/// <reference types="node" />

// 组装发布产物：extension zip + 下载清单/bat → tar+zstd（GitHub Release 分发）
// 顺序：zip → setUpdateUrl → generate-start-bat → tar+zstd

import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";

const root = path.resolve(import.meta.dirname, "..");
const docDir = path.join(root, "dist/doc");
const archive = path.join(root, "dist/marking-release.tar.zst");

execFileSync("zip", ["-r", "../doc/extension.zip", "."], {
  cwd: "dist/extension",
  stdio: "inherit",
});

for (const script of ["setUpdateUrl.ts", "generate-start-bat.ts"]) {
  execFileSync(process.execPath, [path.join(root, "scripts", script)], { stdio: "inherit" });
}

function removeBrotliSidecars(dir: string): number {
  if (!fs.existsSync(dir)) return 0;
  let removed = 0;
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      removed += removeBrotliSidecars(p);
    } else if (entry.isFile() && entry.name.endsWith(".br")) {
      fs.rmSync(p, { force: true });
      removed++;
    }
  }
  return removed;
}

const removed = removeBrotliSidecars(docDir);
if (removed > 0) console.log(`[postbuild] removed ${removed} stale .br sidecars`);

execFileSync(
  "bash",
  [
    "-c",
    'set -euo pipefail; tar -C "$1" -cf - . | zstd -19 -T0 -f -o "$2" -',
    "postbuild",
    docDir,
    archive,
  ],
  { stdio: "inherit" },
);

const sizeMb = (fs.statSync(archive).size / 1048576).toFixed(2);
console.log(`[postbuild] ${path.relative(root, archive)} (${sizeMb}MB)`);
