#!/usr/bin/env node

import {
    existsSync,
    mkdirSync,
    readdirSync,
    readFileSync,
    writeFileSync,
} from "node:fs";
import { dirname, join, relative, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import parser from "./agent-notes-parser.mjs";

const __filename = fileURLToPath(import.meta.url);
const skillDir = resolve(dirname(__filename), "..");
const scriptFallbackRoot = resolve(skillDir, "../../..");
const templatePath = resolve(skillDir, "assets/agent-notes-board.html");
const parserPath = resolve(dirname(__filename), "agent-notes-parser.mjs");

const DEFAULT_TITLE = "工程决策看板";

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
    const options = {
        init: false,
        bundle: false,
        force: false,
        metadataOnly: false,
        root: null,
        repoUrl: "",
        positional: [],
        help: false,
    };
    for (let i = 0; i < argv.length; i += 1) {
        const arg = argv[i];
        if (arg === "--init") options.init = true;
        else if (arg === "--bundle") options.bundle = true;
        else if (arg === "--force" || arg === "-f") options.force = true;
        else if (arg === "--metadata-only") options.metadataOnly = true;
        else if (arg === "--root") {
            options.root = requireArgValue(argv, i, arg);
            i += 1;
        } else if (arg === "--repo-url") {
            options.repoUrl = requireArgValue(argv, i, arg);
            i += 1;
        } else if (arg === "--help" || arg === "-h") options.help = true;
        else if (arg.startsWith("-")) {
            console.error(`未知参数：${arg}`);
            process.exit(2);
        } else {
            options.positional.push(arg);
        }
    }
    return options;
}

function usage(exitCode = 1) {
    console.error(
        [
            "用法：",
            "  node build-agent-notes-board.mjs --init [输出路径] [看板标题] [--root <仓库根>] [--repo-url <URL>] [--force]",
            "  node build-agent-notes-board.mjs --bundle [Note目录] [输出路径] [看板标题] [--root <仓库根>] [--repo-url <URL>] [--metadata-only] [--force]",
        ].join("\n"),
    );
    process.exit(exitCode);
}

const cli = parseCliArgs(process.argv.slice(2));
if (cli.help) usage(0);

const repoRoot = cli.root ? resolve(cli.root) : findRepoRoot(process.cwd());

function escapeHtml(value) {
    return String(value)
        .replaceAll("&", "&amp;")
        .replaceAll("<", "&lt;")
        .replaceAll(">", "&gt;")
        .replaceAll('"', "&quot;")
        .replaceAll("'", "&#39;");
}

function checkTargetSafety(targetPath) {
    if (!existsSync(targetPath) || cli.force) return;
    try {
        const existing = readFileSync(targetPath, "utf8");
        const isBoard =
            existing.includes('generator" content="agent-notes-board"') ||
            existing.includes('id="brand-project-title"');
        if (!isBoard) {
            console.error(`目标文件已存在且不是 Agent Notes 看板：${targetPath}`);
            console.error("请指定其他输出路径，或传入 --force 确认覆盖。");
            process.exit(1);
        }
    } catch {
        // The write below will report an ordinary filesystem error.
    }
}

function ensureParentDirectory(path) {
    mkdirSync(dirname(path), { recursive: true });
}

function loadLifecycles(notesDir) {
    const manifestPath = join(notesDir, "manifest.json");
    if (!existsSync(manifestPath)) {
        console.error(`Note 目录缺少 manifest.json：${manifestPath}`);
        console.error("生命周期与分类以 manifest.json 为唯一来源，补齐后再生成看板。");
        process.exit(1);
    }
    let manifest;
    try {
        manifest = JSON.parse(readFileSync(manifestPath, "utf8"));
    } catch (error) {
        console.error(`manifest.json 不是合法 JSON：${error.message}`);
        process.exit(1);
    }
    if (!Array.isArray(manifest.lifecycles) || manifest.lifecycles.length === 0) {
        console.error("manifest.json 的 lifecycles 必须是非空数组");
        process.exit(1);
    }
    return new Set(manifest.lifecycles);
}

function walkNoteFiles(notesDir, lifecycles) {
    const files = new Map();

    function scan(currentDir) {
        for (const entry of readdirSync(currentDir, { withFileTypes: true })) {
            if (entry.name.startsWith(".")) continue;
            const fullPath = join(currentDir, entry.name);
            if (entry.isDirectory()) {
                scan(fullPath);
                continue;
            }
            if (!entry.isFile() || !entry.name.endsWith(".md")) continue;

            const relPath = relative(notesDir, fullPath).replaceAll("\\", "/");
            const parts = relPath.split("/");
            if (parts.length !== 3 || !lifecycles.has(parts[0])) continue;
            files.set(relPath, fullPath);
        }
    }

    scan(notesDir);
    return files;
}

function parseNotes(notesDir) {
    const lifecycles = loadLifecycles(notesDir);
    const noteFiles = walkNoteFiles(notesDir, lifecycles);
    const slugToId = new Map();

    for (const relPath of noteFiles.keys()) {
        const slug = relPath.split("/").pop().replace(/\.md$/, "");
        slugToId.set(relPath, relPath);
        slugToId.set(slug, relPath);
    }

    const notes = [];
    for (const [relPath, fullPath] of noteFiles.entries()) {
        try {
            notes.push(parser.parseNote(readFileSync(fullPath, "utf8"), relPath, slugToId));
        } catch (error) {
            console.warn(`跳过无法读取的 Note ${relPath}:`, error);
        }
    }
    return notes.sort((left, right) => left.id.localeCompare(right.id));
}

function redactNotes(notes) {
    return notes.map((note) => ({
        ...note,
        problem: "[正文已脱敏]",
        decision: "[正文已脱敏]",
        alternatives: "",
        consequences: "",
        rawBody: `# Agent 笔记：${note.title}\n\n状态：${note.statusText}\n\n<!-- content redacted -->`,
    }));
}

function readBrowserParserSource() {
    return readFileSync(parserPath, "utf8").replace(
        /^\s*export default AgentNotesParser;\s*$/m,
        "",
    );
}

function renderTemplate(projectTitle, repoUrl, notes = null) {
    let template = readFileSync(templatePath, "utf8");
    const safeTitle = escapeHtml(projectTitle);
    const parserSource = readBrowserParserSource();

    // 使用函数式替换，防止动态标题、脚本源码或笔记正文中的 $& / $' / $$ 触发 JS 替换模式展开。
    template = template.replaceAll("{{BOARD_TITLE}}", () => safeTitle);
    template = template.replace("/* __AGENT_NOTES_PARSER__ */", () => parserSource);

    const safeUrl = repoUrl && /^https?:\/\//i.test(repoUrl) ? escapeHtml(repoUrl) : "";
    const repoHtml = safeUrl
        ? `<span>项目仓库:</span><a href="${safeUrl}" target="_blank" rel="noopener noreferrer" style="color: var(--brand-blue); text-decoration: none; font-weight: 600;">Repository</a>`
        : "";
    template = template.replace("<!-- __REPO_LINK_SLOT__ -->", () => repoHtml);

    if (notes) {
        const json = JSON.stringify(notes).replaceAll("<", "\\u003c");
        template = template.replace(
            "window.__INLINE_DATA__ = null;",
            () => `window.__INLINE_DATA__ = ${json};`,
        );
    }
    return template;
}

function build() {
    if (!existsSync(templatePath)) {
        console.error(`看板模板不存在：${templatePath}`);
        process.exit(1);
    }
    if (!cli.init && !cli.bundle) usage(1);
    if (cli.init && cli.bundle) {
        console.error("--init 和 --bundle 只能选择一个。");
        process.exit(1);
    }

    if (cli.init) {
        const targetPath = resolve(
            repoRoot,
            cli.positional[0] || ".artifacts/agent-notes-board/board.html",
        );
        const projectTitle = cli.positional[1] || DEFAULT_TITLE;
        checkTargetSafety(targetPath);
        ensureParentDirectory(targetPath);
        writeFileSync(targetPath, renderTemplate(projectTitle, cli.repoUrl), "utf8");
        console.log(`已生成本地开发看板：${targetPath}`);
        console.log("打开页面后选择项目根目录，浏览器会读取 .agents/notes 并定时刷新。");
        return;
    }

    const notesDir = resolve(repoRoot, cli.positional[0] || ".agents/notes");
    const outputPath = resolve(
        repoRoot,
        cli.positional[1] || ".artifacts/agent-notes-board/index.html",
    );
    const projectTitle = cli.positional[2] || DEFAULT_TITLE;
    if (!existsSync(notesDir)) {
        console.error(`Note 目录不存在：${notesDir}`);
        process.exit(1);
    }

    checkTargetSafety(outputPath);
    const notes = parseNotes(notesDir);
    const outputNotes = cli.metadataOnly ? redactNotes(notes) : notes;
    ensureParentDirectory(outputPath);
    writeFileSync(outputPath, renderTemplate(projectTitle, cli.repoUrl, outputNotes), "utf8");
    console.log(`已解析 ${notes.length} 篇 Note，生成看板：${outputPath}`);
    if (cli.metadataOnly) {
        console.log("已启用 --metadata-only，仅发布元数据和引用关系。");
    }
}

build();
