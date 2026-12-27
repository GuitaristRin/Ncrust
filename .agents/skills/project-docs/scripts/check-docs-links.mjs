#!/usr/bin/env node

// 文档引用体检：相对 Markdown 链接与反引号内的受检仓库路径必须真实存在。
// 规则刻意保持窄，避免把示例、占位符或分支名误报为错误：
// - 默认只检查 .agents/、docs/、.github/ 前缀（可通过 --prefixes 覆盖）。
// - 只检查“以 / 结尾的目录”或“最后一段带扩展名的文件”。
// - 自动跳过代码围栏、HTML 注释、外链、含 *{}<>$… 的占位路径与全大写占位 token。

import { existsSync, readdirSync, readFileSync } from "node:fs";
import { dirname, join, relative, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const __filename = fileURLToPath(import.meta.url);
const scriptFallbackRoot = resolve(dirname(__filename), "../../../..");

function findRepoRoot(startDir) {
    let current = resolve(startDir);
    while (true) {
        if (
            existsSync(join(current, ".git")) ||
            existsSync(join(current, "AGENTS.md")) ||
            existsSync(join(current, ".agents"))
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
    const options = {
        root: null,
        rootDocs: ["README.md", "AGENTS.md", "CONTRIBUTING.md", "SECURITY.md"],
        scanDirs: [".agents", "docs", ".github"],
        checkedPrefixes: [".agents/", "docs/", ".github/"],
        help: false,
    };
    for (let i = 0; i < argv.length; i += 1) {
        const arg = argv[i];
        if (arg === "--root") {
            options.root = requireArgValue(argv, i, arg);
            i += 1;
        } else if (arg === "--dirs") {
            options.scanDirs = requireArgValue(argv, i, arg)
                .split(",")
                .map((s) => s.trim())
                .filter(Boolean);
            i += 1;
        } else if (arg === "--prefixes") {
            options.checkedPrefixes = requireArgValue(argv, i, arg)
                .split(",")
                .map((s) => s.trim())
                .filter(Boolean);
            i += 1;
        } else if (arg === "--root-docs") {
            options.rootDocs = requireArgValue(argv, i, arg)
                .split(",")
                .map((s) => s.trim())
                .filter(Boolean);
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
            "用法：node check-docs-links.mjs [--root <仓库根>] [--dirs dir1,dir2] [--prefixes p1/,p2/] [--root-docs f1,f2]",
            "默认扫描根文档与 .agents、docs、.github 下的所有 Markdown 文件。",
        ].join("\n"),
    );
    process.exit(0);
}

const rootDir = cli.root ? resolve(cli.root) : findRepoRoot(process.cwd());
const skippedDirs = new Set([
    ".git",
    ".zcode",
    ".artifacts",
    "node_modules",
    "dist",
    "build",
    "target",
    "coverage",
    ".next",
    ".nuxt",
    "vendor",
]);

const errors = [];

function toRepoRelative(path) {
    return relative(rootDir, path).replaceAll("\\", "/");
}

function listMarkdownFiles(dir, out = []) {
    if (!existsSync(dir)) return out;
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
        if (skippedDirs.has(entry.name)) continue;
        const path = join(dir, entry.name);
        if (entry.isDirectory()) {
            listMarkdownFiles(path, out);
        } else if (
            entry.isFile() &&
            entry.name.endsWith(".md") &&
            !entry.name.endsWith(".template.md")
        ) {
            out.push(path);
        }
    }
    return out;
}

function stripFencedCode(raw) {
    let fence = null;
    return raw
        .split(/\r?\n/)
        .map((line) => {
            const trimmed = line.trimStart();
            const match = /^(`{3,}|~{3,})/.exec(trimmed);
            if (!fence) {
                if (match) {
                    fence = match[1];
                    return "";
                }
                return line;
            }
            if (match && match[1][0] === fence[0] && match[1].length >= fence.length) {
                fence = null;
            }
            return "";
        })
        .join("\n");
}

function stripHtmlComments(raw) {
    return raw.replaceAll(/<!--[\s\S]*?-->/g, "");
}

function checkRelativeLinks(file, relPath, prose) {
    for (const match of prose.matchAll(/!?\[[^\]]*]\(([^)\s]+)(?:\s+"[^"]*")?\)/g)) {
        const href = match[1].trim();
        if (!href || href.startsWith("#")) continue;
        if (/^[a-z][a-z0-9+.-]*:/i.test(href)) continue;
        if (/[\*\{\}<>$…]/.test(href) || href.includes("...")) continue;
        const clean = href.split("#")[0].split("?")[0];
        if (!clean) continue;
        const target = resolve(dirname(file), decodeURI(clean));
        if (!existsSync(target)) {
            errors.push(`[链接] ${relPath} → ${href}`);
        }
    }
}

function checkInlinePaths(relPath, prose) {
    const isSkillDoc = relPath.startsWith(".agents/skills/") || relPath.startsWith("skills/");
    for (const match of prose.matchAll(/`([^`\r\n]+)`/g)) {
        const value = match[1].trim();
        if (!value || /\s/.test(value)) continue;
        if (/[\*\{\}<>$…]/.test(value) || value.includes("...")) continue;
        if (/[A-Z]{2,}/.test(value)) continue;
        if (/^[a-z][a-z0-9+.-]*:/i.test(value)) continue;
        const normalized = value.replace(/^\.\//, "");
        if (!cli.checkedPrefixes.some((prefix) => normalized.startsWith(prefix))) continue;
        const clean = normalized.split("#")[0].replace(/\/+$/, "");
        const isDirectoryHint = normalized.endsWith("/");
        const hasExtension = /\.[A-Za-z0-9]+$/.test(clean);
        if (!isDirectoryHint && !hasExtension) continue;
        // 通用 Skill 文档中常提及按需创建的 docs/ 与 .agents/notes/ 可选约定目录，
        // 避免新项目尚未建齐全部目录时误报；具体文件路径与 Markdown 相对链接仍严格校验。
        if (
            isSkillDoc &&
            isDirectoryHint &&
            (normalized.startsWith("docs/") || normalized.startsWith(".agents/notes/"))
        ) {
            continue;
        }
        if (!clean || !existsSync(resolve(rootDir, clean))) {
            errors.push(`[路径] ${relPath} → ${value}`);
        }
    }
}

const files = [];
for (const name of cli.rootDocs) {
    const path = resolve(rootDir, name);
    if (existsSync(path)) files.push(path);
}
for (const name of cli.scanDirs) {
    listMarkdownFiles(resolve(rootDir, name), files);
}

const uniqueFiles = [...new Set(files)].sort();
for (const file of uniqueFiles) {
    const relPath = toRepoRelative(file);
    const prose = stripHtmlComments(stripFencedCode(readFileSync(file, "utf8")));
    checkRelativeLinks(file, relPath, prose);
    checkInlinePaths(relPath, prose);
}

if (errors.length > 0) {
    for (const error of errors) console.error(error);
    console.error(`\n文档引用检查失败：${errors.length} 条`);
    process.exit(1);
}

console.log(`ok: ${uniqueFiles.length} 篇文档的相对链接与仓库路径引用均存在`);
