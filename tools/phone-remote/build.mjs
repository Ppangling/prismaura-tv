#!/usr/bin/env node
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { buildSync } from "esbuild";

const TOOL_DIR = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(TOOL_DIR, "..", "..");

export const PATHS = Object.freeze({
  toolDir: TOOL_DIR,
  template: path.join(TOOL_DIR, "template.html"),
  stylesDir: path.join(TOOL_DIR, "styles"),
  srcDir: path.join(TOOL_DIR, "src"),
  output: path.join(REPO_ROOT, "app", "src", "main", "assets", "phone_remote.html"),
});

const CSS_PLACEHOLDER = "/*__CSS__*/";
const JS_PLACEHOLDER = "/*__JS__*/";
const BASE_SENTINEL = "__PRISMAURA_PHONE_REMOTE_BASE__";

function asciiCompare(a, b) {
  return a < b ? -1 : a > b ? 1 : 0;
}

export function listOrderedFiles(dir, ext) {
  const entries = fs
    .readdirSync(dir, { withFileTypes: true })
    .filter((entry) => entry.isFile() && entry.name.endsWith(ext))
    .map((entry) => entry.name)
    .sort(asciiCompare);

  if (entries.length === 0) {
    throw new Error(`No ${ext} modules found in ${dir}`);
  }
  return entries.map((name) => path.join(dir, name));
}

function normalizeLf(text) {
  return text.replace(/\r\n/g, "\n").replace(/\n+$/, "");
}

function indentBlock(text, spaces = 2) {
  const prefix = " ".repeat(spaces);
  return normalizeLf(text)
    .split("\n")
    .map((line) => (line.length === 0 ? "" : prefix + line))
    .join("\n");
}

function assertSinglePlaceholder(text, placeholder, source) {
  const first = text.indexOf(placeholder);
  if (first < 0) {
    throw new Error(`Missing placeholder ${placeholder} in ${source}`);
  }
  if (text.indexOf(placeholder, first + placeholder.length) >= 0) {
    throw new Error(`Duplicate placeholder ${placeholder} in ${source}`);
  }
}

export function buildPhoneRemote() {
  const template = fs.readFileSync(PATHS.template, "utf8").replace(/\r\n/g, "\n");
  assertSinglePlaceholder(template, CSS_PLACEHOLDER, PATHS.template);
  assertSinglePlaceholder(template, JS_PLACEHOLDER, PATHS.template);

  const styleFiles = listOrderedFiles(PATHS.stylesDir, ".css");

  const vinyl = fs.readFileSync(path.join(REPO_ROOT, "app/src/main/res/drawable-nodpi/home_empty_vinyl.webp"));
  const cssBlock = styleFiles
    .map((file) => indentBlock(fs.readFileSync(file, "utf8"), 2))
    .join("\n\n")
    .replace("__EMPTY_VINYL__", () => "data:image/webp;base64," + vinyl.toString("base64"));

  const { outputFiles } = buildSync({
    absWorkingDir: TOOL_DIR,
    entryPoints: [path.join(PATHS.srcDir, "main.ts")],
    bundle: true,
    write: false,
    platform: "browser",
    format: "iife",
    target: "es5",
    charset: "utf8",
    minifyWhitespace: true,
    minifyIdentifiers: false,
    minifySyntax: false,
    define: { __PHONE_REMOTE_BASE__: JSON.stringify(BASE_SENTINEL) },
  });
  if (outputFiles.length !== 1) {
    throw new Error("Phone remote must produce a single inline JavaScript bundle");
  }
  const script = outputFiles[0].text;
  const baseAssignment = `var base=${JSON.stringify(BASE_SENTINEL)};`;
  // LanHttpServer substitutes the request-specific base after loading the asset.
  assertSinglePlaceholder(script, BASE_SENTINEL, "bundled JavaScript");
  assertSinglePlaceholder(script, baseAssignment, "bundled JavaScript");
  const jsBlock = script.trimEnd().replace(baseAssignment, "var base = {{base}};");

  const html =
    template
      .replace(CSS_PLACEHOLDER, () => cssBlock)
      .replace(JS_PLACEHOLDER, () => jsBlock)
      .replace(/\n*$/, "\n");

  if (!html.includes('nonce="{{nonce}}"') || !html.includes("var base = {{base}};")) {
    throw new Error("Built phone_remote.html is missing required {{nonce}} or {{base}} runtime placeholders");
  }

  return { html, styleFiles };
}

export function checkPhoneRemote() {
  const { html } = buildPhoneRemote();
  if (!fs.existsSync(PATHS.output)) {
    return {
      ok: false,
      reason: `Output file does not exist: ${PATHS.output}`,
    };
  }
  const actual = fs.readFileSync(PATHS.output);
  const expected = Buffer.from(html, "utf8");
  if (!actual.equals(expected)) {
    return {
      ok: false,
      reason:
        "app/src/main/assets/phone_remote.html is out of sync with tools/phone-remote/. " +
        "Run `node tools/phone-remote/build.mjs` to rebuild.",
    };
  }
  return { ok: true, bytes: expected.length };
}

function isMainModule() {
  if (!process.argv[1]) return false;
  try {
    return fs.realpathSync(fileURLToPath(import.meta.url)) === fs.realpathSync(process.argv[1]);
  } catch {
    return false;
  }
}

if (isMainModule()) {
  const args = process.argv.slice(2);
  if (args.length > 1 || (args.length === 1 && args[0] !== "--check")) {
    console.error("Usage: node tools/phone-remote/build.mjs [--check]");
    process.exit(2);
  }

  if (args[0] === "--check") {
    const result = checkPhoneRemote();
    if (!result.ok) {
      console.error(`[phone-remote] CHECK FAILED: ${result.reason}`);
      process.exit(1);
    }
    console.log(`[phone-remote] OK: phone_remote.html matches modular sources (${result.bytes} bytes).`);
  } else {
    const { html, styleFiles } = buildPhoneRemote();
    fs.mkdirSync(path.dirname(PATHS.output), { recursive: true });
    fs.writeFileSync(PATHS.output, html, "utf8");
    const bytes = Buffer.byteLength(html, "utf8");
    const lines = html.split("\n").length - 1;
    console.log(
      `[phone-remote] Built ${path.relative(REPO_ROOT, PATHS.output)} ` +
        `(${styleFiles.length} CSS files and bundled JavaScript, ${lines} lines, ${bytes} bytes).`
    );
  }
}
