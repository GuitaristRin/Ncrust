#!/usr/bin/env node

import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { dirname, join, relative, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import parser from "./agent-notes-parser.mjs";

const __filename = fileURLToPath(import.meta.url);
const scriptFallbackRoot = resolve(dirname(__filename), "../../../..");
const { extractSection, markdownLinks, proseLines } = parser;

function findRepoRoot(startDir) {
    let current = resolve(startDir);
    while (true) {
        if (
            existsSync(join(current, ".agents", "notes")) ||
            existsSync(join(current, ".git")) ||
            existsSync(join(current, "AGENTS.md"))
        ) {
            return current;
        }
        const parent = dirname(current);
        if (parent === current) break;
        current = parent;
    }
    return scriptFallbackRoot;
}

function requireArgValue(argv, index, flag) {
    const value = argv[index + 1];
    if (value === undefined || value.startsWith("-")) {
        console.error(`参数 ${flag} 缺少有效取值`);
        process.exit(2);
    }
    return value;
}

function parseCliArgs(argv) {
    const options = { root: null, notesDir: null, help: false };
    for (let i = 0; i < argv.length; i += 1) {
        const arg = argv[i];
        if (arg === "--root") {
            options.root = requireArgValue(argv, i, arg);
            i += 1;
        } else if (arg === "--notes-dir") {
            options.notesDir = requireArgValue(argv, i, arg);
            i += 1;
        } else if (arg === "--help" || arg === "-h") {
            options.help = true;
        } else {
            console.error(`未知参数：${arg}`);
            process.exit(2);
        }
    }
    return options;
}

const cli = parseCliArgs(process.argv.slice(2));
if (cli.help) {
    console.log(
        [
            "用法：node verify-agent-notes.mjs [--root <仓库根>] [--notes-dir <Notes目录>]",
            "默认从当前工作目录向上查找最近的 .agents/notes、.git 或 AGENTS.md 所在目录。",
        ].join("\n"),
    );
    process.exit(0);
}

const rootDir = cli.root ? resolve(cli.root) : findRepoRoot(process.cwd());
const notesRoot = cli.notesDir
    ? resolve(rootDir, cli.notesDir)
    : resolve(rootDir, ".agents/notes");
const notesRootRel = relative(rootDir, notesRoot).replaceAll("\\", "/");

if (!existsSync(notesRoot)) {
    console.log(`ok: ${notesRootRel} 不存在，跳过 Agent Note 校验`);
    process.exit(0);
}

const manifestPath = join(notesRoot, "manifest.json");
const knownLifecycles = new Set(["implemented", "proposed", "rejected", "archived"]);
const manifest = loadManifest();
const allLifecycles = new Set(manifest.lifecycles);
const lifecycles = new Set([...allLifecycles].filter((lifecycle) => lifecycle !== "archived"));
const classes = new Set(manifest.classes);
const noteFileNamePattern = noteFilePatternToRegExp(manifest.noteFilePattern);

const statusByLifecycle = {
    proposed: /^状态：提议中$/,
    implemented: /^状态：已实现$/,
    rejected: /^状态：已否决：.+$/,
};

const requiredHeadings = {
    proposed: ["## 问题", "## 提案", "## 考虑过的备选方案", "## 验收标准", "## 风险", "## 适用范围"],
    implemented: ["## 问题", "## 决策", "## 考虑过的备选方案", "## 后果", "## 验证", "## 适用范围"],
    rejected: ["## 问题", "## 提案", "## 考虑过的备选方案", "## 否决理由", "## 适用范围"],
};

const errors = [];

function fail(scope, message) {
    errors.push(`${scope} — ${message}`);
}

function loadManifest() {
    if (!existsSync(manifestPath)) {
        console.error(
            `structure: ${notesRootRel}/manifest.json — 缺少 manifest.json，无法确定生命周期、分类与文件名规则`,
        );
        process.exit(1);
    }
    let parsed;
    try {
        parsed = JSON.parse(readFileSync(manifestPath, "utf8"));
    } catch (error) {
        console.error(`structure: ${notesRootRel}/manifest.json — 不是合法 JSON：${error.message}`);
        process.exit(1);
    }
    if (!Array.isArray(parsed.lifecycles) || parsed.lifecycles.length === 0) {
        console.error(`structure: ${notesRootRel}/manifest.json — lifecycles 必须是非空数组`);
        process.exit(1);
    }
    if (!Array.isArray(parsed.classes) || parsed.classes.length === 0) {
        console.error(`structure: ${notesRootRel}/manifest.json — classes 必须是非空数组`);
        process.exit(1);
    }
    if (typeof parsed.noteFilePattern !== "string" || parsed.noteFilePattern.length === 0) {
        console.error(
            `structure: ${notesRootRel}/manifest.json — noteFilePattern 必须是非空字符串，例如 yyyy-mm-dd-topic.md`,
        );
        process.exit(1);
    }
    if (!parsed.lifecycles.includes("archived")) {
        console.error(`structure: ${notesRootRel}/manifest.json — lifecycles 必须包含 archived`);
        process.exit(1);
    }
    for (const lifecycle of parsed.lifecycles) {
        if (!knownLifecycles.has(lifecycle)) {
            console.error(
                `structure: ${notesRootRel}/manifest.json — 未知生命周期 ${lifecycle}；` +
                    "新增生命周期需同时在 verify-agent-notes.mjs 的 statusByLifecycle 与 requiredHeadings 中定义规则",
            );
            process.exit(1);
        }
    }
    return parsed;
}

function escapeRegExp(value) {
    return value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

function noteFilePatternToRegExp(pattern) {
    const tokens = {
        yyyy: "\\d{4}",
        mm: "\\d{2}",
        dd: "\\d{2}",
        topic: "[a-z0-9][a-z0-9-]*",
    };
    let source = "";
    let lastIndex = 0;
    for (const match of pattern.matchAll(/yyyy|mm|dd|topic/g)) {
        source += escapeRegExp(pattern.slice(lastIndex, match.index));
        source += tokens[match[0]];
        lastIndex = match.index + match[0].length;
    }
    source += escapeRegExp(pattern.slice(lastIndex));
    const leftovers = pattern.replaceAll(/yyyy|mm|dd|topic/g, "").replace(/\.md$/i, "");
    if (/[a-z]/i.test(leftovers)) {
        console.error(
            `structure: ${notesRootRel}/manifest.json — noteFilePattern 含未知占位符：${leftovers}；仅支持 yyyy / mm / dd / topic`,
        );
        process.exit(1);
    }
    return new RegExp(`^${source}$`);
}

function toRepoRelative(path) {
    return relative(rootDir, path).replaceAll("\\", "/");
}

function listMarkdownFiles(dir) {
    const files = [];
    if (!existsSync(dir)) return files;
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
        if (entry.name.startsWith(".")) continue;
        const path = join(dir, entry.name);
        if (entry.isDirectory()) {
            files.push(...listMarkdownFiles(path));
        } else if (entry.isFile() && entry.name.endsWith(".md")) {
            files.push(path);
        }
    }
    return files.sort((a, b) => a.localeCompare(b));
}

function isLifecycleGuide(path) {
    const relToNotesRoot = relative(notesRoot, path).replaceAll("\\", "/");
    const segments = relToNotesRoot.split("/");
    return segments.length === 2 && allLifecycles.has(segments[0]) && segments[1] === "AGENTS.md";
}

function listNoteMarkdownFiles(dir) {
    return listMarkdownFiles(dir).filter((path) => !isLifecycleGuide(path));
}

function validateRequiredStructure() {
    const requiredFiles = ["AGENTS.md", "README.md", "manifest.json"];
    for (const file of requiredFiles) {
        if (!existsSync(resolve(notesRoot, file))) {
            fail(`structure: ${notesRootRel}/${file}`, "缺少 Note 目录入口文件");
        }
    }

    for (const lifecycle of allLifecycles) {
        const lifecycleDir = resolve(notesRoot, lifecycle);
        if (!existsSync(lifecycleDir)) {
            fail(`structure: ${notesRootRel}/${lifecycle}`, "缺少生命周期目录");
            continue;
        }
        if (!existsSync(resolve(lifecycleDir, "AGENTS.md"))) {
            fail(`structure: ${notesRootRel}/${lifecycle}/AGENTS.md`, "缺少生命周期局部规则");
        }
        for (const cls of classes) {
            if (!existsSync(resolve(lifecycleDir, cls))) {
                fail(`structure: ${notesRootRel}/${lifecycle}/${cls}`, "缺少分类目录");
            }
        }
    }
}

function globSegmentToRegExp(segment) {
    const escaped = segment.replace(/[.+^${}()|[\]\\]/g, "\\$&").replaceAll("*", ".*");
    return new RegExp(`^${escaped}$`);
}

function pathPatternExists(repoPattern) {
    const normalized = repoPattern.replace(/^\.\//, "").replace(/\/+$/, "");
    const requireDirectory = repoPattern.endsWith("/");
    const segments = normalized.split("/").filter(Boolean);
    let candidates = [rootDir];
    for (let index = 0; index < segments.length; index += 1) {
        const segment = segments[index];
        const isLast = index === segments.length - 1;
        const next = [];
        for (const base of candidates) {
            if (!existsSync(base)) continue;
            if (segment.includes("*")) {
                const pattern = globSegmentToRegExp(segment);
                for (const entry of readdirSync(base, { withFileTypes: true })) {
                    if (entry.name.startsWith(".")) continue;
                    if (!pattern.test(entry.name)) continue;
                    if (!isLast && !entry.isDirectory()) continue;
                    if (isLast && requireDirectory && !entry.isDirectory()) continue;
                    next.push(join(base, entry.name));
                }
            } else {
                const path = join(base, segment);
                if (!existsSync(path)) continue;
                if (!isLast && !statSync(path).isDirectory()) continue;
                if (isLast && requireDirectory && !statSync(path).isDirectory()) continue;
                next.push(path);
            }
        }
        candidates = next;
        if (candidates.length === 0) return false;
    }
    return candidates.length > 0;
}

function validateScopePaths(noteRel, lines) {
    const scope = extractSection(lines, "## 适用范围").split(/\r?\n/);
    for (const line of scope) {
        const match = /^\s*-\s+`([^`]+)`/.exec(line);
        if (!match) continue;
        const target = match[1].trim();
        if (!target || target.includes("<") || /^[a-z][a-z0-9+.-]*:/i.test(target)) continue;
        if (!pathPatternExists(target)) {
            fail(`scope: ${noteRel}`, `适用范围路径不存在：${target}`);
        }
    }
}

const SCRIPT_RUNNERS = new Set([
    "node",
    "bash",
    "sh",
    "zsh",
    "pwsh",
    "powershell",
    "python",
    "python3",
    "bun",
    "deno",
]);

function extractLocalScriptTarget(command) {
    const tokens = command.split(/\s+/).filter(Boolean);
    if (tokens.length === 0) return null;
    const clean = (token) => token.replace(/^["']|["']$/g, "").replace(/^\.\//, "");
    const first = clean(tokens[0]);
    if (first.startsWith("scripts/") || first.startsWith(".agents/")) {
        return first;
    }
    if (!SCRIPT_RUNNERS.has(first.toLowerCase())) return null;
    for (let i = 1; i < tokens.length; i += 1) {
        const token = clean(tokens[i]);
        if (!token || token.startsWith("-")) continue;
        if (token.startsWith("scripts/") || token.startsWith(".agents/")) {
            return token;
        }
        return null;
    }
    return null;
}

function validateVerificationCommands(noteRel, lines) {
    const verification = extractSection(lines, "## 验证").split(/\r?\n/);
    for (const line of verification) {
        for (const match of line.matchAll(/`([^`]+)`/g)) {
            const command = match[1].trim();
            const target = extractLocalScriptTarget(command);
            if (!target) continue;
            if (!existsSync(resolve(rootDir, target))) {
                fail(`verification: ${noteRel}`, `验证命令不存在：${target}`);
            }
        }
    }
}

function validateNote(path, lifecycle) {
    const noteRel = toRepoRelative(path);
    const relToNotesRoot = relative(notesRoot, path).replaceAll("\\", "/");
    const segments = relToNotesRoot.split("/");
    if (segments.length !== 3) {
        fail(`structure: ${noteRel}`, `路径必须是 {lifecycle}/{class}/${manifest.noteFilePattern}`);
        return;
    }
    const cls = segments[1];
    const filename = segments[2];
    if (!classes.has(cls)) {
        fail(`structure: ${noteRel}`, `未知分类 ${cls}`);
    }
    if (!noteFileNamePattern.test(filename)) {
        fail(`structure: ${noteRel}`, `文件名必须匹配 ${manifest.noteFilePattern}（topic 使用小写英文、数字和连字符）`);
    }

    const raw = readFileSync(path, "utf8");
    const lines = proseLines(raw);
    if (!/^# Agent 笔记：\S/.test(lines[0] ?? "")) {
        fail(`format: ${noteRel}`, "第一行必须是 `# Agent 笔记：标题`");
    }
    if ((lines[1] ?? "") !== "") {
        fail(`format: ${noteRel}`, "第二行必须为空行");
    }
    if (!statusByLifecycle[lifecycle].test(lines[2] ?? "")) {
        fail(`format: ${noteRel}`, `第三行状态必须匹配 ${statusByLifecycle[lifecycle]}`);
    }
    if ((lines[3] ?? "") !== "") {
        fail(`format: ${noteRel}`, "第四行必须为空行");
    }

    const statusCount = lines.filter((line) => line.startsWith("状态：")).length;
    if (statusCount !== 1) {
        fail(`format: ${noteRel}`, "状态行必须且只能出现一次");
    }

    const headings = lines.filter((line) => line.startsWith("## ")).map((line) => line.trimEnd());
    if (headings[0] !== "## 先说结论" || headings[1] !== "## 问题") {
        fail(`format: ${noteRel}`, "正文必须先有 `## 先说结论`，然后进入 `## 问题`");
    }
    for (const heading of requiredHeadings[lifecycle]) {
        if (!headings.includes(heading)) {
            fail(`format: ${noteRel}`, `缺少章节：${heading}`);
        }
    }
    if (lifecycle === "implemented") {
        const banned = ["## 提案", "## 计划", "## 迁移计划", "## 验收标准", "## Proposal", "## Plan", "## Acceptance criteria"];
        for (const heading of headings) {
            if (banned.some((item) => heading.startsWith(item))) {
                fail(`format: ${noteRel}`, `已实现 Note 不应包含提案口吻章节：${heading}`);
            }
        }
    }

    const archivedPrefix = `${notesRootRel}/archived/`;
    for (const href of markdownLinks(raw)) {
        const target = resolve(dirname(path), decodeURI(href));
        if (!existsSync(target)) {
            fail(`links: ${noteRel}`, `Markdown 相对链接不存在：${href}`);
        }
        const targetRel = toRepoRelative(target);
        if (targetRel.startsWith(archivedPrefix)) {
            fail(`links: ${noteRel}`, `active Note 不得把 archived Note 作为当前依据：${href}`);
        }
    }

    validateScopePaths(noteRel, lines);
    if (lifecycle === "implemented") {
        validateVerificationCommands(noteRel, lines);
    }
}

function validateArchivedNote(path) {
    const noteRel = toRepoRelative(path);
    const relToNotesRoot = relative(notesRoot, path).replaceAll("\\", "/");
    const segments = relToNotesRoot.split("/");
    if (segments.length !== 3 || segments[0] !== "archived" || !classes.has(segments[1])) {
        fail(`structure: ${noteRel}`, `归档路径必须是 archived/{class}/${manifest.noteFilePattern}`);
        return;
    }
    const raw = readFileSync(path, "utf8");
    const lines = proseLines(raw);
    if (!/^# Agent 笔记：\S/.test(lines[0] ?? "")) {
        fail(`format: ${noteRel}`, "第一行必须是 `# Agent 笔记：标题`");
    }
    if (!/^状态：已实现$/.test(lines[2] ?? "")) {
        fail(`format: ${noteRel}`, "归档 Note 保留 `状态：已实现`");
    }
    if (!lines.some((line) => /^归档日期：\d{4}-\d{2}-\d{2}$/.test(line))) {
        fail(`format: ${noteRel}`, "归档 Note 必须包含 `归档日期：yyyy-mm-dd`");
    }
}

validateRequiredStructure();

for (const entry of readdirSync(notesRoot, { withFileTypes: true })) {
    if (entry.name === "INDEX.md") {
        fail(`structure: ${notesRootRel}/INDEX.md`, "禁止集中索引；按生命周期和分类检索");
    }
    if (entry.name.startsWith(".")) continue;
    if (entry.isDirectory() && !allLifecycles.has(entry.name)) {
        fail(`structure: ${notesRootRel}/${entry.name}`, "未知生命周期目录");
    }
}

for (const lifecycle of lifecycles) {
    const lifecycleDir = resolve(notesRoot, lifecycle);
    for (const path of listNoteMarkdownFiles(lifecycleDir)) {
        validateNote(path, lifecycle);
    }
}

for (const path of listNoteMarkdownFiles(resolve(notesRoot, "archived"))) {
    validateArchivedNote(path);
}

if (errors.length > 0) {
    for (const error of errors) {
        console.error(error);
    }
    process.exit(1);
}

const count = [...lifecycles]
    .flatMap((lifecycle) => listNoteMarkdownFiles(resolve(notesRoot, lifecycle)))
    .length;
console.log(`ok: ${count} active Agent Note(s) verified`);
