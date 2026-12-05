'use strict';
/*
 * Gratux Node.js compatibility shim.
 * Loaded into every Node process through NODE_OPTIONS="--require <this file>".
 *
 * Why it exists
 * -------------
 * 1. Node from the Termux repository has the shell path
 *    /data/data/com.termux/files/usr/bin/sh compiled in. Gratux keeps its own
 *    prefix, so child_process.exec/execSync/spawn({shell:true}) fail with
 *    "spawnSync .../com.termux/.../bin/sh ENOENT" (this broke `next typegen`,
 *    "Failed to get registry from npm", many postinstall scripts, ...).
 * 2. os.networkInterfaces() throws (uv_interface_addresses, error 13) on
 *    Android, which crashes `next dev`, vite, webpack-dev-server, ...
 * 3. os.cpus() can return an empty array, which makes worker pools size
 *    themselves to 0 workers.
 * 4. os.userInfo() throws when the app uid has no passwd entry.
 * 5. webpack's file watcher (watchpack) walks up to "/" and tries to watch and
 *    scan "/", "/data" and "/data/data". An Android app cannot read them, so every
 *    compile printed "Watchpack Error ... EACCES". Those three folders are treated
 *    as empty and unwatchable instead of failing.
 */
(function () {
  if (global.__gratuxShimLoaded) return;
  global.__gratuxShimLoaded = true;

  var fs = require('fs');
  var path = require('path');
  var util = require('util');
  var os = require('os');
  var cp = require('child_process');

  function firstExecutable(list) {
    for (var i = 0; i < list.length; i++) {
      var c = list[i];
      if (!c) continue;
      try {
        fs.accessSync(c, fs.constants.X_OK);
        return c;
      } catch (e) { /* try next */ }
    }
    return null;
  }

  var binDir = path.dirname(process.execPath);
  var prefix = process.env.PREFIX || path.dirname(binDir);
  var SH = firstExecutable([
    path.join(binDir, 'sh'),
    path.join(prefix, 'bin', 'sh'),
    '/system/bin/sh',
  ]) || '/system/bin/sh';
  var BASH = firstExecutable([
    path.join(binDir, 'bash'),
    path.join(prefix, 'bin', 'bash'),
  ]) || SH;

  var TERMUX_SH = '/data/data/com.termux/files/usr/bin/sh';
  var TERMUX_BASH = '/data/data/com.termux/files/usr/bin/bash';

  function mapPath(p) {
    if (typeof p !== 'string') return p;
    if (p === '/bin/sh' || p === '/usr/bin/sh' || p === TERMUX_SH) return SH;
    if (p === '/bin/bash' || p === '/usr/bin/bash' || p === TERMUX_BASH) return BASH;
    return p;
  }

  function isObj(v) {
    return v !== null && typeof v === 'object' && !Array.isArray(v);
  }

  // Options for exec/execSync: the shell defaults to "true" (= compiled-in path).
  function withShell(opts) {
    var o = Object.assign({}, opts);
    if (o.shell === undefined || o.shell === null || o.shell === true) o.shell = SH;
    else if (typeof o.shell === 'string') o.shell = mapPath(o.shell);
    return o;
  }

  // Options for spawn-like calls: only touch an explicit shell setting.
  function fixShell(opts) {
    if (opts.shell === true) return Object.assign({}, opts, { shell: SH });
    if (typeof opts.shell === 'string' && mapPath(opts.shell) !== opts.shell) {
      return Object.assign({}, opts, { shell: mapPath(opts.shell) });
    }
    return opts;
  }

  function copyProps(from, to) {
    var keys = Reflect.ownKeys(from);
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      if (k === 'length' || k === 'name' || k === 'prototype') continue;
      try { to[k] = from[k]; } catch (e) { /* ignore */ }
    }
  }

  function promisified(fn) {
    return function () {
      var args = Array.prototype.slice.call(arguments);
      var child;
      var p = new Promise(function (resolve, reject) {
        child = fn.apply(null, args.concat([function (err, stdout, stderr) {
          if (err) {
            err.stdout = stdout;
            err.stderr = stderr;
            reject(err);
          } else {
            resolve({ stdout: stdout, stderr: stderr });
          }
        }]));
      });
      p.child = child;
      return p;
    };
  }

  function wrapExec(name) {
    var orig = cp[name];
    if (typeof orig !== 'function') return;
    var wrapped = function (command) {
      var rest = Array.prototype.slice.call(arguments, 1);
      if (isObj(rest[0])) {
        rest[0] = withShell(rest[0]);
      } else if (rest.length > 0 && (rest[0] === undefined || rest[0] === null)) {
        rest[0] = withShell({});
      } else {
        rest.unshift(withShell({}));
      }
      return orig.apply(this, [command].concat(rest));
    };
    copyProps(orig, wrapped);
    if (name === 'exec') wrapped[util.promisify.custom] = promisified(wrapped);
    cp[name] = wrapped;
  }

  function wrapSpawn(name) {
    var orig = cp[name];
    if (typeof orig !== 'function') return;
    var wrapped = function (file) {
      var rest = Array.prototype.slice.call(arguments, 1);
      for (var i = 0; i < rest.length; i++) {
        if (isObj(rest[i])) { rest[i] = fixShell(rest[i]); break; }
      }
      return orig.apply(this, [mapPath(file)].concat(rest));
    };
    copyProps(orig, wrapped);
    if (name === 'execFile') wrapped[util.promisify.custom] = promisified(wrapped);
    cp[name] = wrapped;
  }

  try {
    wrapExec('exec');
    wrapExec('execSync');
    wrapSpawn('spawn');
    wrapSpawn('spawnSync');
    wrapSpawn('execFile');
    wrapSpawn('execFileSync');
  } catch (e) { /* never break node startup */ }

  // ---- child_process.fork under the linker64 launch model ------------------
  // Gratux starts node through /system/bin/linker64. In that process
  // process.execPath is the linker (/apex/.../linker64), not node, so
  // child_process.fork() tries to run linker64 with a .js file and the child
  // exits with code 1. typescript-language-server forks tsserver this way, so
  // every TypeScript completion failed. Rebuild fork as
  //   linker64 <prefix>/bin/node <module> <args...>
  // with an IPC stdio channel, which is what fork() promises.
  try {
    var realNode = firstExecutable([
      path.join(prefix, 'bin', 'node'),
      process.argv[0],
    ]);
    var linker = firstExecutable(['/system/bin/linker64', '/system/bin/linker']);
    // process.execPath is /apex/com.android.runtime/bin/linker64, not the
    // /system/bin/linker64 symlink, so compare the file name.
    var execName = path.basename(process.execPath || '');
    var runningUnderLinker = !!linker && (execName === 'linker64' || execName === 'linker');
    if (realNode && runningUnderLinker) {
      var origFork = cp.fork;
      if (typeof origFork === 'function') {
        var wrappedFork = function (modulePath, args, options) {
          if (!Array.isArray(args)) {
            options = args;
            args = [];
          }
          options = options || {};
          var execArgv = options.execArgv || process.execArgv || [];
          var stdio = options.stdio ||
            (options.silent
              ? ['pipe', 'pipe', 'pipe', 'ipc']
              : ['inherit', 'inherit', 'inherit', 'ipc']);
          if (stdio.indexOf('ipc') < 0) stdio = stdio.concat('ipc');
          return cp.spawn(linker, [realNode].concat(execArgv, [modulePath], args || []), {
            cwd: options.cwd,
            env: options.env || process.env,
            detached: options.detached,
            uid: options.uid,
            gid: options.gid,
            serialization: options.serialization,
            windowsHide: options.windowsHide,
            stdio: stdio,
          });
        };
        copyProps(origFork, wrappedFork);
        cp.fork = wrappedFork;
      }
    }
  } catch (e) { /* never break node startup */ }

  // ---- os fixes -----------------------------------------------------------
  try {
    var origNetworkInterfaces = os.networkInterfaces;
    os.networkInterfaces = function () {
      try {
        return origNetworkInterfaces.call(os);
      } catch (e) {
        return {
          lo: [{
            address: '127.0.0.1', netmask: '255.0.0.0', family: 'IPv4',
            mac: '00:00:00:00:00:00', internal: true, cidr: '127.0.0.1/8',
          }],
        };
      }
    };
  } catch (e) { /* ignore */ }

  try {
    var origCpus = os.cpus;
    os.cpus = function () {
      try {
        var list = origCpus.call(os);
        if (list && list.length) return list;
      } catch (e) { /* fall through */ }
      var n = 4;
      try {
        var found = fs.readdirSync('/sys/devices/system/cpu').filter(function (x) {
          return /^cpu\d+$/.test(x);
        }).length;
        if (found > 0) n = found;
      } catch (e) { /* keep default */ }
      var out = [];
      for (var i = 0; i < n; i++) {
        out.push({ model: 'cpu', speed: 0, times: { user: 0, nice: 0, sys: 0, idle: 0, irq: 0 } });
      }
      return out;
    };
  } catch (e) { /* ignore */ }

  try {
    var origUserInfo = os.userInfo;
    os.userInfo = function () {
      try {
        return origUserInfo.apply(os, arguments);
      } catch (e) {
        return {
          uid: typeof process.getuid === 'function' ? process.getuid() : -1,
          gid: typeof process.getgid === 'function' ? process.getgid() : -1,
          username: process.env.USER || 'gratux',
          homedir: process.env.HOME || os.homedir(),
          shell: SH,
        };
      }
    };
  } catch (e) { /* ignore */ }

  // ---- watchpack noise: "/", "/data" and "/data/data" are not readable ------
  // Only these exact folders and only the "permission denied" case are touched; every
  // other path, and every other error, behaves exactly like before.
  try {
    var UNREADABLE = { '/': true, '/data': true, '/data/data': true };
    var isUnreadable = function (p) { return typeof p === 'string' && UNREADABLE[p] === true; };
    var isDenied = function (e) { return !!e && (e.code === 'EACCES' || e.code === 'EPERM'); };

    var origWatch = fs.watch;
    var wrappedWatch = function (p) {
      if (!isUnreadable(p)) return origWatch.apply(this, arguments);
      try {
        return origWatch.apply(this, arguments);
      } catch (e) {
        if (!isDenied(e)) throw e;
        // A watcher that never reports anything: enough for watchpack.
        var dummy = new (require('events'))();
        dummy.close = function () {};
        dummy.ref = function () { return dummy; };
        dummy.unref = function () { return dummy; };
        return dummy;
      }
    };
    copyProps(origWatch, wrappedWatch);
    fs.watch = wrappedWatch;

    var origReaddir = fs.readdir;
    var wrappedReaddir = function (p) {
      var args = Array.prototype.slice.call(arguments);
      var last = args.length - 1;
      if (isUnreadable(p) && typeof args[last] === 'function') {
        var cb = args[last];
        args[last] = function (err, list) {
          if (isDenied(err)) return cb(null, []);
          return cb(err, list);
        };
      }
      return origReaddir.apply(this, args);
    };
    copyProps(origReaddir, wrappedReaddir);
    fs.readdir = wrappedReaddir;

    var origReaddirSync = fs.readdirSync;
    var wrappedReaddirSync = function (p) {
      try {
        return origReaddirSync.apply(this, arguments);
      } catch (e) {
        if (isUnreadable(p) && isDenied(e)) return [];
        throw e;
      }
    };
    copyProps(origReaddirSync, wrappedReaddirSync);
    fs.readdirSync = wrappedReaddirSync;
  } catch (e) { /* never break node startup */ }

  try { require('module').syncBuiltinESMExports(); } catch (e) { /* ignore */ }
})();
