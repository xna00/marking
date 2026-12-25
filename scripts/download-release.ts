#!/usr/bin/env node
/// <reference types="node" />

// 下载最新 GitHub Release，解压到 dist/doc，并生成 compress-static 的 .br 旁车

import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { zstdDecompressSync } from "node:zlib";

const REPO = "xna00/marking";
const ASSET = "marking-release.tar.zst";
const MIRRORS = ["https://cors.isteed.cc", "https://proxy.vvvv.ee"];
const TIMEOUT_MS = 30_000;
const root = path.resolve(import.meta.dirname, "..");
const destDir = path.join(root, "dist/doc");
const tarPath = path.join(root, "dist/marking-release.tar");

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

const headers: Record<string, string> = {
  Accept: "application/vnd.github+json",
  "User-Agent": "marking-download-release",
};
const token = process.env.GH_TOKEN ?? process.env.GITHUB_TOKEN;
if (token) headers.Authorization = `Bearer ${token}`;

const releaseRes = await fetch(`https://api.github.com/repos/${REPO}/releases/latest`, { headers });
if (!releaseRes.ok) throw new Error(`GitHub API ${releaseRes.status}`);

const releaseData: unknown = await releaseRes.json();
if (!isRecord(releaseData) || typeof releaseData.tag_name !== "string") {
  throw new Error("GitHub API 返回格式异常");
}

const tag = releaseData.tag_name;
const name = typeof releaseData.name === "string" ? releaseData.name : "";
console.log(`Release: ${tag}${name ? ` (${name})` : ""}`);

const assets = Array.isArray(releaseData.assets) ? releaseData.assets : [];
let assetUrl = "";
let digest = "";
for (const asset of assets) {
  if (isRecord(asset) && asset.name === ASSET && typeof asset.browser_download_url === "string") {
    assetUrl = asset.browser_download_url;
    digest = typeof asset.digest === "string" ? asset.digest : "";
    break;
  }
}
if (!assetUrl) throw new Error(`未找到资产: ${ASSET}`);
if (!digest.startsWith("sha256:")) throw new Error("资产缺少 sha256 digest");
const expectedSha256 = digest.slice("sha256:".length);

const candidates = [
  ...MIRRORS.map((base) => ({ source: base, url: `${base}/${assetUrl}` })),
  { source: "direct", url: assetUrl },
];

let buf: Uint8Array | null = null;
for (const candidate of candidates) {
  const started = Date.now();
  try {
    const res = await fetch(candidate.url, { signal: AbortSignal.timeout(TIMEOUT_MS) });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const data = new Uint8Array(await res.arrayBuffer());
    const sha256 = createHash("sha256").update(data).digest("hex");
    if (sha256 !== expectedSha256) throw new Error("SHA-256 不一致");
    const elapsed = (Date.now() - started) / 1000;
    const speed = data.byteLength / 1048576 / elapsed;
    console.log(
      `Downloaded from ${candidate.source} in ${elapsed.toFixed(2)}s ` +
        `(${(data.byteLength / 1048576).toFixed(2)}MB, ${speed.toFixed(2)}MB/s)`,
    );
    buf = data;
    break;
  } catch (err) {
    const msg = err instanceof Error ? err.message : String(err);
    console.warn(`Download failed (${candidate.source}): ${msg}`);
  }
}
if (!buf) throw new Error(`全部下载源失败: ${ASSET}`);

const tarBuf = zstdDecompressSync(buf);
fs.mkdirSync(path.dirname(tarPath), { recursive: true });
fs.writeFileSync(tarPath, tarBuf);
console.log(`Decompressed ${ASSET} -> tar ${(tarBuf.byteLength / 1048576).toFixed(2)}MB`);

fs.rmSync(destDir, { recursive: true, force: true });
fs.mkdirSync(destDir, { recursive: true });
execFileSync("tar", ["-xf", tarPath, "-C", destDir], { stdio: "inherit" });
fs.rmSync(tarPath, { force: true });
console.log(`Extracted to ${path.relative(root, destDir)}`);

execFileSync(process.execPath, [path.join(root, "scripts/compress-static.ts")], { stdio: "inherit" });
