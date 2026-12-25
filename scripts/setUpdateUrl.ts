#!/usr/bin/env node

// @ts-ignore
import fs from "fs";
import manifest from "../extension/manifest.json" with { type: "json" };
const HOST = "https://marking.112287.xyz";

fs.copyFileSync(
  "dist/doc/extension.zip",
  `dist/doc/extension_${manifest.version}.zip`
);

fs.copyFileSync(
  "doc/public/MarkingMaster.exe",
  `dist/doc/MarkingMaster_${manifest.version}.exe`
);

// 安卓 APK：从 android/app/build.gradle 读版本（唯一真源），
// 拷贝 release APK 到 dist/doc 并版本化命名，写入 update.json 的 apk 字段
// 供安卓应用内更新（UpdateChecker）解析。APK 缺失则跳过（无更新）。
const APK_SRC = "android/app/build/outputs/apk/release/app-release.apk";
const gradle = fs.readFileSync("android/app/build.gradle", "utf8");
const versionCode = Number(gradle.match(/versionCode\s*=\s*(\d+)/)?.[1] ?? 0);
const versionName = gradle.match(/versionName\s*=\s*'([^']+)'/)?.[1] ?? "";

let apk: { versionCode: number; versionName: string; downloadUrls: string[] } | null = null;
if (versionCode > 0 && versionName && fs.existsSync(APK_SRC)) {
  const apkName = `marking_${versionName}_${versionCode}.apk`;
  fs.copyFileSync(APK_SRC, `dist/doc/${apkName}`);
  // 发布 tar 内额外保留一份固定中文名 APK，内容与版本化 APK 相同，便于直接分发安装。
  fs.copyFileSync(APK_SRC, "dist/doc/改卷仙人.apk");
  apk = { versionCode, versionName, downloadUrls: [new URL(apkName, HOST).href] };
}

const timestamp = Date.now();

const setupUrl = new URL(`改卷仙人.bat`, HOST);
setupUrl.searchParams.set("t", String(timestamp));

fs.writeFileSync(
  "dist/doc/update.json",
  JSON.stringify({
    version: manifest.version,
    extensionUrls: [
      new URL(`extension_${manifest.version}.zip`, HOST).href,
    ],
    setupUrls: [
      setupUrl.href,
    ],
    exeUrls: [
      new URL(`MarkingMaster_${manifest.version}.exe`, HOST).href,
    ],
    ...(apk ? { apk } : {}),
  })
);
