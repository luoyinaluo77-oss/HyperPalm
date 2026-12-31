// 极简 WASI 运行器：用 Node 内置 node:wasi 运行 zig 编译出的 wasm32-wasi 主机工具。
// 目的：在没有可用原生执行环境（或沙箱禁止运行自编译 exe）时，仍能离线跑 C 测试/回放。
// 用法：node algo/wasi_run.js <tool.wasm> [args...]（工作目录需为仓库根，文件按相对路径访问）
'use strict';
const fs = require('fs');
const path = require('path');
const { WASI } = require('node:wasi');

const wasmPath = process.argv[2];
const toolArgs = process.argv.slice(3);
if (!wasmPath) {
  console.error('usage: node algo/wasi_run.js <tool.wasm> [args...]');
  process.exit(2);
}

// 可选 HP_WASI_EXTRA：将外部数据目录映射为 WASI 客户机路径 /ext，
// 使 C 回放工具可读取工作区外的 evrec 录制数据。
const extraRoot = process.env.HP_WASI_EXTRA;
const preopens = { '.': process.cwd() };
if (extraRoot) preopens['/ext'] = extraRoot;

const wasi = new WASI({
  version: 'preview1',
  args: [path.basename(wasmPath), ...toolArgs],
  env: {},
  preopens,
  returnOnExit: true,
});

(async () => {
  try {
    const module = await WebAssembly.compile(fs.readFileSync(wasmPath));
    const instance = await WebAssembly.instantiate(module, wasi.getImportObject());
    process.exitCode = wasi.start(instance) || 0;
  } catch (err) {
    console.error('wasi_run failed: ' + (err && err.message ? err.message : err));
    process.exitCode = 1;
  }
})();
