// 构建脚本：编译主机端回放/测试工具、WASI 模块与 aarch64 静态守护进程。
// 用法：node algo/build.js [host|wasm|android|daemon|all]
// 环境变量：ZIG（zig 路径，默认 PATH）、PF_OUT（输出目录，默认 algo/build）。
'use strict';
const fs = require('fs');
const path = require('path');
const { spawnSync } = require('child_process');

const OUT = process.env.PF_OUT || path.join(__dirname, 'build');
const ZIG = process.env.ZIG || 'zig';

fs.mkdirSync(OUT, { recursive: true });

function run(label, args) {
  console.log('[' + label + '] zig ' + args.join(' '));
  const r = spawnSync(ZIG, args, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });
  if (r.stdout) process.stdout.write(r.stdout);
  if (r.stderr) process.stderr.write(r.stderr);
  if (r.error) console.error(r.error.message);
  if (r.status !== 0) {
    console.error('[' + label + '] FAILED status=' + r.status);
    process.exit(1);
  }
  console.log('[' + label + '] ok');
}

const what = process.argv[2] || 'all';

if (what === 'host' || what === 'all') {
  run('host', [
    'cc', '-O2', '-std=c99', '-Wall', '-Wextra',
    path.join(__dirname, 'palm_filter.c'),
    path.join(__dirname, 'palm_filter_casual.c'),
    path.join(__dirname, 'pf_replay.c'),
    '-o', path.join(OUT, 'pf_replay.exe'),
  ]);
  run('host-test', [
    'cc', '-O2', '-std=c99', '-Wall', '-Wextra',
    path.join(__dirname, 'palm_filter.c'),
    path.join(__dirname, 'palm_filter_casual.c'),
    path.join(__dirname, 'test_casual.c'),
    '-o', path.join(OUT, 'test_casual.exe'),
  ]);
}

if (what === 'wasm' || what === 'all') {
  run('wasm-replay', [
    'cc', '-target', 'wasm32-wasi', '-O2', '-std=c99', '-Wall', '-Wextra',
    path.join(__dirname, 'palm_filter.c'),
    path.join(__dirname, 'palm_filter_casual.c'),
    path.join(__dirname, 'pf_replay.c'),
    '-o', path.join(OUT, 'pf_replay.wasm'),
  ]);
  run('wasm-test-casual', [
    'cc', '-target', 'wasm32-wasi', '-O2', '-std=c99', '-Wall', '-Wextra',
    path.join(__dirname, 'palm_filter.c'),
    path.join(__dirname, 'palm_filter_casual.c'),
    path.join(__dirname, 'test_casual.c'),
    '-o', path.join(OUT, 'test_casual.wasm'),
  ]);
}

if (what === 'android' || what === 'daemon' || what === 'all') {
  run('android', [
    'cc', '-target', 'aarch64-linux-musl', '-static', '-O2', '-std=c99',
    '-Wall', '-Wextra',
    '-c', path.join(__dirname, 'palm_filter.c'),
    '-o', path.join(OUT, 'palm_filter_aarch64.o'),
  ]);
  run('android-casual', [
    'cc', '-target', 'aarch64-linux-musl', '-static', '-O2', '-std=c99',
    '-Wall', '-Wextra',
    '-c', path.join(__dirname, 'palm_filter_casual.c'),
    '-o', path.join(OUT, 'palm_filter_casual_aarch64.o'),
  ]);
}

if (what === 'daemon' || what === 'all') {
  run('daemon', [
    'cc', '-target', 'aarch64-linux-musl', '-static', '-O2', '-std=c99',
    '-Wall', '-Wextra',
    path.join(__dirname, 'palm_filter.c'),
    path.join(__dirname, 'palm_filter_casual.c'),
    path.join(__dirname, 'palmd.c'),
    '-o', path.join(OUT, 'palmd-arm64'),
  ]);
}

console.log('done ->', OUT);
