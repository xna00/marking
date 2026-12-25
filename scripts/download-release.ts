#!/usr/bin/env node
/// <reference types="node" />

// 下载最新 GitHub Release，解压到 dist/doc，并生成 compress-static 的 .br 旁车

import { execFileSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { zstdDecompressSync } from "node:zlib";

const REPO = "xna00/marking";
const ASSET = "marking-release.tar.zst";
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
for (const asset of assets) {
  if (isRecord(asset) && asset.name === ASSET && typeof asset.browser_download_url === "string") {
    assetUrl = asset.browser_download_url;
    break;
  }
}
if (!assetUrl) throw new Error(`未找到资产: ${ASSET}`);

const archiveRes = await fetch(assetUrl);
if (!archiveRes.ok) throw new Error(`下载失败: ${archiveRes.status}`);
const buf = new Uint8Array(await archiveRes.arrayBuffer());
const tarBuf = zstdDecompressSync(buf);
fs.mkdirSync(path.dirname(tarPath), { recursive: true });
fs.writeFileSync(tarPath, tarBuf);
console.log(`Downloaded ${ASSET} (${(buf.byteLength / 1048576).toFixed(2)}MB) -> tar ${(tarBuf.byteLength / 1048576).toFixed(2)}MB`);

fs.rmSync(destDir, { recursive: true, force: true });
fs.mkdirSync(destDir, { recursive: true });
execFileSync("tar", ["-xf", tarPath, "-C", destDir], { stdio: "inherit" });
fs.rmSync(tarPath, { force: true });
console.log(`Extracted to ${path.relative(root, destDir)}`);

execFileSync(process.execPath, [path.join(root, "scripts/compress-static.ts")], { stdio: "inherit" });
