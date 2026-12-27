#!/usr/bin/env node

// 跨语言测试稳定性静态扫描门禁（零依赖 Node.js）。
// 默认只检查 Git diff 中的新增行与未跟踪测试文件，也可通过 --all 扫描全仓。
// 合法豁免需在目标行或上一行注明（reason 不少于 16 字符）：
//   test-stability: allow(<rule-id>) reason: <架构约束说明>

import { execFileSync } from "node:child_process";
import { existsSync, readFileSync, readdirSync, statSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const SCRIPT_DIRECTORY = path.dirname(fileURLToPath(import.meta.url));
const SCRIPT_FALLBACK_ROOT = path.resolve(SCRIPT_DIRECTORY, "../../../..");

const RULES = {
  ts: [
    {
      id: "ts-real-timer",
      pattern: /\b(?:globalThis\.|window\.)?set(?:Timeout|Interval)\s*\(/,
      message: "Use fake timers or an injected scheduler instead of real setTimeout/setInterval in tests.",
    },
    {
      id: "ts-atomic-wait",
      pattern: /\bAtomics\.wait\s*\(/,
      message: "Atomics.wait blocks the test worker; use a deferred promise with bounded cleanup.",
    },
    {
      id: "ts-infinite-loop",
      pattern: /\bwhile\s*\(\s*true\s*\)/,
      message: "Polling loops in tests require an explicit monotonic deadline and timeout diagnostic.",
    },
  ],
  java: [
    {
      id: "java-real-sleep",
      pattern: /\b(?:Thread\.sleep|TimeUnit\.\w+\.sleep)\s*\(/,
      message: "Do not use Thread.sleep to synchronize test state; inject Clock, events, or use Awaitility.",
    },
    {
      id: "java-unbounded-wait",
      pattern: /\.(?:await|join)\s*\(\s*\)/,
      message: "Use bounded await(timeout, unit) / join(millis) instead of unbounded waits in tests.",
    },
    {
      id: "java-infinite-loop",
      pattern: /\bwhile\s*\(\s*true\s*\)/,
      message: "Polling loops in tests require an explicit deadline and diagnostic output.",
    },
  ],
  rust: [
    {
      id: "rust-real-sleep",
      pattern: /\b(?:std::)?thread::sleep\s*\(/,
      message: "Use a channel, barrier, or injected clock instead of thread::sleep in tests.",
    },
    {
      id: "rust-unbounded-receive",
      pattern: /\.recv\s*\(\s*\)/,
      message: "Use recv_timeout or another bounded wait in test synchronization.",
    },
  ],
  swift: [
    {
      id: "swift-real-sleep",
      pattern: /\b(?:Task|Thread)\.sleep\s*\(|\busleep\s*\(/,
      message: "Use an injected clock, event, or continuation instead of real-time sleep.",
    },
    {
      id: "swift-unbounded-wait",
      pattern: /\.wait\s*\(\s*\)|\.wait\s*\([^)]*\.\s*distantFuture\b[^)]*\)/,
      message: "Use a finite timeout and assert its result; bare waits and distantFuture can hang CI.",
    },
    {
      id: "swift-process-wait",
      pattern: /\.waitUntilExit\s*\(/,
      message: "Wait for subprocesses through a bounded watchdog that can terminate the process tree.",
    },
    {
      id: "swift-run-loop-wait",
      pattern: /RunLoop\.current\.run\s*\(/,
      message: "Do not spin a run loop to synchronize a test; await an observable event.",
    },
  ],
  go: [
    {
      id: "go-real-sleep",
      pattern: /\btime\.Sleep\s*\(/,
      message: "Use channels, context with timeout, or an injected clock instead of time.Sleep in tests.",
    },
  ],
};

const SKIPPED_DIRS = new Set([
  ".git",
  ".build",
  ".artifacts",
  ".agents",
  "target",
  "build",
  "dist",
  "node_modules",
  "vendor",
  ".gradle",
  "__pycache__",
  ".venv",
]);

function findRepoRoot(startDir) {
  let current = path.resolve(startDir);
  while (true) {
    if (
      existsSync(path.join(current, ".git")) ||
      existsSync(path.join(current, "AGENTS.md"))
    ) {
      return current;
    }
    const parent = path.dirname(current);
    if (parent === current) break;
    current = parent;
  }
  return SCRIPT_FALLBACK_ROOT;
}

function normalizePath(filePath) {
  return filePath.split(path.sep).join("/").replace(/^\.\//, "");
}

export function languageFor(filePath) {
  const normalized = normalizePath(filePath);
  if (/\.(?:test|spec)\.[cm]?[jt]sx?$/.test(normalized)) return "ts";
  if (
    normalized.endsWith(".java") &&
    (normalized.includes("/src/test/") || /(?:Test|Tests|IT)\.java$/.test(normalized))
  ) {
    return "java";
  }
  if (normalized.endsWith(".rs")) return "rust";
  if (
    normalized.endsWith(".swift") &&
    (normalized.includes("/Tests/") || normalized.startsWith("Tests/"))
  ) {
    return "swift";
  }
  if (normalized.endsWith("_test.go")) return "go";
  return null;
}

function stripCommentsAndStrings(lines) {
  let inBlockComment = false;
  return lines.map((line) => {
    let result = "";
    let quote = null;
    let escaped = false;
    for (let index = 0; index < line.length; index += 1) {
      const character = line[index];
      const next = line[index + 1];
      if (inBlockComment) {
        if (character === "*" && next === "/") {
          inBlockComment = false;
          result += "  ";
          index += 1;
        } else {
          result += " ";
        }
        continue;
      }
      if (quote) {
        if (escaped) escaped = false;
        else if (character === "\\") escaped = true;
        else if (character === quote) quote = null;
        result += " ";
        continue;
      }
      if (character === "/" && next === "/") break;
      if (character === "/" && next === "*") {
        inBlockComment = true;
        result += "  ";
        index += 1;
        continue;
      }
      if (character === '"' || character === "'" || character === "`") {
        quote = character;
        result += " ";
        continue;
      }
      result += character;
    }
    return result;
  });
}

function rustTestLineMask(strippedLines, filePath) {
  const normalized = normalizePath(filePath);
  if (normalized.includes("/tests/") || /(?:^|\/)tests\.rs$/.test(normalized)) {
    return strippedLines.map(() => true);
  }
  const mask = strippedLines.map(() => false);
  let depth = 0;
  let pendingTestModule = false;
  let pendingTestFunction = false;
  const activeDepths = [];

  for (let index = 0; index < strippedLines.length; index += 1) {
    const structural = strippedLines[index];
    if (/^\s*#\s*\[\s*cfg\s*\(\s*test\s*\)\s*\]/.test(structural)) pendingTestModule = true;
    if (/^\s*#\s*\[\s*(?:[A-Za-z_][\w:]*::)?test(?:\s*\([^\]]*\))?\s*\]/.test(structural)) {
      pendingTestFunction = true;
    }
    const startsModule = pendingTestModule && /\bmod\s+[A-Za-z_]\w*\s*\{/.test(structural);
    const startsFunction = pendingTestFunction && /\bfn\s+[A-Za-z_]\w*[^;]*\{/.test(structural);
    const startsTestRegion = startsModule || startsFunction;
    if (activeDepths.length > 0 || pendingTestFunction || startsTestRegion) mask[index] = true;

    const opens = (structural.match(/\{/g) ?? []).length;
    const closes = (structural.match(/\}/g) ?? []).length;
    if (startsTestRegion) activeDepths.push(depth + 1);
    depth += opens - closes;
    while (activeDepths.length > 0 && depth < activeDepths[activeDepths.length - 1]) {
      activeDepths.pop();
    }
    if (startsModule) pendingTestModule = false;
    if (startsFunction) pendingTestFunction = false;
  }
  return mask;
}

function exceptionReason(lines, lineIndex, ruleID) {
  const candidates = [lines[lineIndex], lines[lineIndex - 1]].filter(Boolean);
  const escapedRule = ruleID.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const pattern = new RegExp(`test-stability:\\s*allow\\(${escapedRule}\\)\\s*reason:\\s*(.+)$`);
  for (const candidate of candidates) {
    const match = candidate.match(pattern);
    if (match) return match[1].replace(/\*\/\s*$/, "").trim();
  }
  return null;
}

export function scanFile(filePath, content, selectedLineNumbers = null, langFilter = "all") {
  const normalized = normalizePath(filePath);
  const language = languageFor(normalized);
  if (!language) return [];
  if (langFilter !== "all" && language !== langFilter) return [];

  const lines = content.split(/\r?\n/);
  const strippedLines = stripCommentsAndStrings(lines);
  const rustMask = language === "rust" ? rustTestLineMask(strippedLines, normalized) : null;
  const selected = selectedLineNumbers ? new Set(selectedLineNumbers) : null;
  const violations = [];

  for (let index = 0; index < lines.length; index += 1) {
    const lineNumber = index + 1;
    if (selected && !selected.has(lineNumber)) continue;
    if (rustMask && !rustMask[index]) continue;

    const codeOnly = strippedLines[index];
    for (const rule of RULES[language]) {
      if (!rule.pattern.test(codeOnly)) continue;
      const reason = exceptionReason(lines, index, rule.id);
      if (reason && reason.length >= 16) continue;
      violations.push({
        file: normalized,
        line: lineNumber,
        rule: rule.id,
        message: reason
          ? `Exception reason is too short (<16 chars). ${rule.message}`
          : rule.message,
        source: lines[index].trim(),
      });
    }
  }
  return violations;
}

export function parseAddedLines(diff) {
  const files = new Map();
  let currentPath = null;
  let newLine = 0;
  for (const line of diff.split(/\r?\n/)) {
    if (line.startsWith("+++ ")) {
      const value = line.slice(4);
      currentPath = value === "/dev/null" ? null : value.replace(/^b\//, "");
      continue;
    }
    const hunk = line.match(/^@@ -\d+(?:,\d+)? \+(\d+)(?:,\d+)? @@/);
    if (hunk) {
      newLine = Number(hunk[1]);
      continue;
    }
    if (!currentPath || line.startsWith("\\ No newline")) continue;
    if (line.startsWith("+") && !line.startsWith("+++")) {
      if (!files.has(currentPath)) files.set(currentPath, new Set());
      files.get(currentPath).add(newLine);
      newLine += 1;
    } else if (!line.startsWith("-")) {
      newLine += 1;
    }
  }
  return files;
}

function walk(directory, repoRoot, result = []) {
  if (!existsSync(directory) || !statSync(directory).isDirectory()) return result;
  for (const entry of readdirSync(directory, { withFileTypes: true })) {
    if (SKIPPED_DIRS.has(entry.name)) continue;
    const absolute = path.join(directory, entry.name);
    if (entry.isDirectory()) walk(absolute, repoRoot, result);
    else result.push(normalizePath(path.relative(repoRoot, absolute)));
  }
  return result;
}

function git(repoRoot, ...arguments_) {
  return execFileSync("git", ["-c", `safe.directory=${repoRoot}`, ...arguments_], {
    cwd: repoRoot,
    encoding: "utf8",
    maxBuffer: 32 * 1024 * 1024,
  });
}

function requireArgValue(arguments_, index, flag) {
  const value = arguments_[index + 1];
  if (value === undefined || value.startsWith("-")) {
    throw new Error(`Missing value for argument: ${flag}`);
  }
  return value;
}

function parseArguments(arguments_) {
  const options = {
    all: false,
    lang: "all",
    root: null,
    base: null,
    head: "HEAD",
    help: false,
  };
  for (let index = 0; index < arguments_.length; index += 1) {
    const argument = arguments_[index];
    if (argument === "--all") options.all = true;
    else if (argument === "--lang") {
      options.lang = requireArgValue(arguments_, index, argument);
      index += 1;
    } else if (argument === "--root") {
      options.root = requireArgValue(arguments_, index, argument);
      index += 1;
    } else if (argument === "--base") {
      options.base = requireArgValue(arguments_, index, argument);
      index += 1;
    } else if (argument === "--head") {
      options.head = requireArgValue(arguments_, index, argument);
      index += 1;
    } else if (argument === "--help" || argument === "-h") options.help = true;
    else throw new Error(`Unknown argument: ${argument}`);
  }
  if (!["all", "ts", "java", "rust", "swift", "go"].includes(options.lang)) {
    throw new Error(`Unsupported language filter: ${options.lang}`);
  }
  return options;
}

function hasHeadCommit(repoRoot) {
  try {
    git(repoRoot, "rev-parse", "--verify", "--quiet", "HEAD");
    return true;
  } catch {
    return false;
  }
}

function changedFiles(repoRoot, options) {
  const diffArguments = ["-c", "core.quotePath=false", "diff", "--unified=0", "--no-color"];
  if (options.base) {
    diffArguments.push(options.base, options.head);
  } else if (hasHeadCommit(repoRoot)) {
    diffArguments.push("HEAD");
  } else {
    // 尚无首次提交的新仓库，扫描已暂存变更与未跟踪文件。
    diffArguments.push("--cached");
  }
  diffArguments.push("--");
  const changed = parseAddedLines(git(repoRoot, ...diffArguments));

  if (!options.base) {
    const untracked = git(repoRoot, "ls-files", "--others", "--exclude-standard")
      .split(/\r?\n/)
      .filter(Boolean);
    for (const file of untracked) changed.set(normalizePath(file), null);
  }
  return changed;
}

export function run(options) {
  const repoRoot = options.root ? path.resolve(options.root) : findRepoRoot(process.cwd());
  const candidates = options.all
    ? new Map(walk(repoRoot, repoRoot).map((file) => [file, null]))
    : changedFiles(repoRoot, options);
  const violations = [];
  for (const [file, selectedLines] of candidates) {
    const language = languageFor(file);
    if (!language) continue;
    if (options.lang !== "all" && language !== options.lang) continue;
    const absolute = path.resolve(repoRoot, file);
    let content;
    try {
      content = readFileSync(absolute, "utf8");
    } catch {
      continue;
    }
    violations.push(...scanFile(file, content, selectedLines, options.lang));
  }
  return violations;
}

function main() {
  let options;
  try {
    options = parseArguments(process.argv.slice(2));
  } catch (error) {
    console.error(error.message);
    process.exitCode = 2;
    return;
  }
  if (options.help) {
    console.log(
      "Usage: verify-test-stability.mjs [--all] [--root DIR] [--lang all|ts|java|rust|swift|go] [--base REV --head REV]",
    );
    return;
  }

  let violations;
  try {
    violations = run(options);
  } catch (error) {
    console.error(`Failed to run test stability check: ${error.message}`);
    process.exitCode = 2;
    return;
  }

  if (violations.length === 0) {
    console.log(
      `Test stability check passed (${options.all ? "full tree" : "added lines"}, lang=${options.lang}).`,
    );
    return;
  }

  console.error(`Test stability check found ${violations.length} blocking issue(s):`);
  for (const violation of violations) {
    console.error(`${violation.file}:${violation.line}: [${violation.rule}] ${violation.message}`);
    console.error(`  ${violation.source}`);
  }
  console.error(
    "Use deterministic synchronization. Exceptions require a bounded implementation and a reasoned `test-stability: allow(<rule-id>) reason: ...` comment.",
  );
  process.exitCode = 1;
}

if (path.resolve(process.argv[1] ?? "") === fileURLToPath(import.meta.url)) main();
