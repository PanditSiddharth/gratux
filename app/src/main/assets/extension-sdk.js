/* Gratux Native SDK runtime — generated from sdk/src by scripts/build-host-asset.mjs. Do not edit. */
"use strict";
var GratuxSdk = (() => {
  var __defProp = Object.defineProperty;
  var __getOwnPropDesc = Object.getOwnPropertyDescriptor;
  var __getOwnPropNames = Object.getOwnPropertyNames;
  var __hasOwnProp = Object.prototype.hasOwnProperty;
  var __export = (target, all) => {
    for (var name in all)
      __defProp(target, name, { get: all[name], enumerable: true });
  };
  var __copyProps = (to, from, except, desc) => {
    if (from && typeof from === "object" || typeof from === "function") {
      for (let key of __getOwnPropNames(from))
        if (!__hasOwnProp.call(to, key) && key !== except)
          __defProp(to, key, { get: () => from[key], enumerable: !(desc = __getOwnPropDesc(from, key)) || desc.enumerable });
    }
    return to;
  };
  var __toCommonJS = (mod) => __copyProps(__defProp({}, "__esModule", { value: true }), mod);

  // src/host-entry.ts
  var host_entry_exports = {};
  __export(host_entry_exports, {
    CancellationTokenSource: () => CancellationTokenSource,
    EventEmitter: () => EventEmitter,
    MANIFEST_SCHEMA_VERSION: () => MANIFEST_SCHEMA_VERSION,
    PERMISSIONS: () => PERMISSIONS,
    Position: () => Position,
    Range: () => Range,
    SDK_VERSION: () => SDK_VERSION,
    Selection: () => Selection,
    StatusBarAlignment: () => StatusBarAlignment,
    Uri: () => Uri,
    buildDocument: () => buildDocument,
    createExtensionApi: () => createExtensionApi,
    createState: () => createState,
    defineManifest: () => defineManifest,
    disposeAll: () => disposeAll,
    invokeProvider: () => invokeProvider,
    normaliseProviderResults: () => normaliseProviderResults
  });

  // src/types.ts
  var EventEmitter = class {
    constructor() {
      this.listeners = [];
      this.event = (listener, thisArg, disposables) => {
        const bound = thisArg ? listener.bind(thisArg) : listener;
        this.listeners.push(bound);
        const disposable2 = {
          dispose: () => {
            const index = this.listeners.indexOf(bound);
            if (index >= 0) this.listeners.splice(index, 1);
          }
        };
        disposables == null ? void 0 : disposables.push(disposable2);
        return disposable2;
      };
    }
    fire(event) {
      for (const listener of this.listeners.slice()) {
        try {
          listener(event);
        } catch (error) {
          console.error("Gratux event handler failed", error);
        }
      }
    }
    dispose() {
      this.listeners = [];
    }
  };
  var CancellationTokenSource = class {
    constructor() {
      this.emitter = new EventEmitter();
      this.cancelled = false;
      this.token = {
        isCancellationRequested: false,
        onCancellationRequested: this.emitter.event
      };
    }
    cancel() {
      if (this.cancelled) return;
      this.cancelled = true;
      this.token.isCancellationRequested = true;
      this.emitter.fire();
    }
    dispose() {
      this.emitter.dispose();
    }
  };
  var Position = class _Position {
    constructor(line, character) {
      this.line = line;
      this.character = character;
    }
    with(line, character) {
      return new _Position(line ?? this.line, character ?? this.character);
    }
    isBefore(other) {
      return this.line < other.line || this.line === other.line && this.character < other.character;
    }
    toJSON() {
      return { line: this.line, character: this.character };
    }
    static from(value) {
      return value instanceof _Position ? value : new _Position(value.line, value.character);
    }
  };
  var Range = class _Range {
    constructor(start, end) {
      this.start = start;
      this.end = end;
    }
    get isEmpty() {
      return this.start.line === this.end.line && this.start.character === this.end.character;
    }
    toJSON() {
      return { start: this.start.toJSON(), end: this.end.toJSON() };
    }
    static from(value) {
      if (value instanceof _Range) return value;
      return new _Range(Position.from(value.start), Position.from(value.end));
    }
  };
  var Selection = class extends Range {
    constructor(anchor, active) {
      super(
        anchor.isBefore(active) ? anchor : active,
        anchor.isBefore(active) ? active : anchor
      );
      this.anchor = anchor;
      this.active = active;
    }
  };
  var Uri = class _Uri {
    constructor(value) {
      this.value = value;
    }
    static file(path) {
      return new _Uri(path.startsWith("file:") ? path : `file://${encodeURI(path)}`);
    }
    static parse(value) {
      return new _Uri(value);
    }
    static joinPath(base, ...segments) {
      const joined = [base.value.replace(/\/+$/, ""), ...segments.map((s) => s.replace(/^\/+|\/+$/g, ""))].filter(Boolean).join("/");
      return new _Uri(joined);
    }
    get scheme() {
      const match = /^([a-zA-Z][a-zA-Z0-9+.-]*):/.exec(this.value);
      return match ? match[1].toLowerCase() : "file";
    }
    get path() {
      if (this.scheme === "file") {
        try {
          return decodeURI(this.value.replace(/^file:\/\//, ""));
        } catch {
          return this.value.replace(/^file:\/\//, "");
        }
      }
      return this.value;
    }
    get fsPath() {
      return this.path;
    }
    toString() {
      return this.value;
    }
    with(change) {
      if (change.path !== void 0) {
        return this.scheme === "file" ? _Uri.file(change.path) : new _Uri(`${this.scheme}:${change.path}`);
      }
      return new _Uri(this.value);
    }
  };
  function positionAt(text, offset) {
    let line = 0;
    let lastLineStart = 0;
    const max = Math.max(0, Math.min(offset, text.length));
    for (let i = 0; i < max; i++) {
      if (text.charCodeAt(i) === 10) {
        line++;
        lastLineStart = i + 1;
      }
    }
    return new Position(line, max - lastLineStart);
  }
  var StatusBarAlignment = /* @__PURE__ */ ((StatusBarAlignment2) => {
    StatusBarAlignment2[StatusBarAlignment2["Left"] = 0] = "Left";
    StatusBarAlignment2[StatusBarAlignment2["Right"] = 1] = "Right";
    return StatusBarAlignment2;
  })(StatusBarAlignment || {});

  // src/host.ts
  function createState() {
    return {
      commands: /* @__PURE__ */ Object.create(null),
      providers: /* @__PURE__ */ Object.create(null),
      listeners: /* @__PURE__ */ Object.create(null),
      webviewViews: /* @__PURE__ */ Object.create(null),
      document: void 0,
      documentVersion: 0,
      diagnostics: /* @__PURE__ */ Object.create(null),
      statusItems: /* @__PURE__ */ Object.create(null),
      outputChannels: /* @__PURE__ */ Object.create(null),
      storage: /* @__PURE__ */ Object.create(null)
    };
  }
  function invokeProvider(registration, type, payload) {
    const provider = registration.provider;
    const document = buildDocument(payload);
    const position = { line: payload.line, character: payload.character };
    const token = { isCancellationRequested: false, onCancellationRequested: () => ({ dispose() {
    } }) };
    switch (type) {
      case "completion": {
        const fn = provider.provideCompletionItems;
        if (typeof fn !== "function") return void 0;
        return fn.call(provider, document, position, token, {
          triggerKind: payload.triggerKind ?? 0,
          triggerCharacter: payload.triggerCharacter
        });
      }
      case "hover": {
        const fn = provider.provideHover;
        return typeof fn === "function" ? fn.call(provider, document, position, token) : void 0;
      }
      case "definition": {
        const fn = provider.provideDefinition;
        return typeof fn === "function" ? fn.call(provider, document, position, token) : void 0;
      }
      case "references": {
        const fn = provider.provideReferences;
        return typeof fn === "function" ? fn.call(provider, document, position, token) : void 0;
      }
      case "formatting": {
        const fn = provider.provideDocumentFormattingEdits;
        return typeof fn === "function" ? fn.call(provider, document, { tabSize: payload.tabSize ?? 2, insertSpaces: payload.insertSpaces ?? true }, token) : void 0;
      }
      case "codeActions": {
        const fn = provider.provideCodeActions;
        return typeof fn === "function" ? fn.call(
          provider,
          document,
          payload.range ?? { start: position, end: position },
          { diagnostics: payload.diagnostics ?? [] },
          token
        ) : void 0;
      }
      case "symbols": {
        const fn = provider.provideDocumentSymbols;
        return typeof fn === "function" ? fn.call(provider, document, token) : void 0;
      }
      default:
        return void 0;
    }
  }
  function normaliseProviderResults(type, results) {
    const flat = [];
    for (const result of results) {
      if (result == null) continue;
      if (Array.isArray(result)) flat.push(...result);
      else if (type === "completion" && typeof result === "object" && Array.isArray(result.items)) {
        flat.push(...result.items ?? []);
      } else flat.push(result);
    }
    return flat;
  }
  function buildDocument(payload) {
    const text = payload.text ?? "";
    const lines = text.split("\n");
    const uri = {
      scheme: payload.uri.startsWith("file:") ? "file" : "gratux",
      path: payload.path || payload.uri,
      fsPath: payload.path || payload.uri,
      toString: () => payload.uri
    };
    const lineCount = lines.length;
    const offsetAt2 = (position) => {
      let line = 0;
      let offset = 0;
      while (line < position.line) {
        const next = text.indexOf("\n", offset);
        if (next < 0) return text.length;
        offset = next + 1;
        line++;
      }
      const end = text.indexOf("\n", offset);
      return Math.min(offset + Math.max(0, position.character), end < 0 ? text.length : end);
    };
    const positionAt2 = (offset) => {
      let line = 0;
      let last = 0;
      for (let i = 0; i < Math.min(offset, text.length); i++) {
        if (text.charCodeAt(i) === 10) {
          line++;
          last = i + 1;
        }
      }
      return { line, character: Math.min(offset, text.length) - last };
    };
    const lineAt = (lineOrPosition) => {
      const number = typeof lineOrPosition === "number" ? lineOrPosition : lineOrPosition.line;
      const safe = Math.max(0, Math.min(number, lineCount - 1));
      const value = lines[safe] ?? "";
      return {
        lineNumber: safe,
        text: value,
        range: {
          start: { line: safe, character: 0 },
          end: { line: safe, character: value.length }
        },
        firstNonWhitespaceCharacterIndex: value.length - value.trimStart().length,
        isEmptyOrWhitespace: value.trim().length === 0
      };
    };
    return {
      uri,
      fileName: payload.path || payload.uri,
      languageId: payload.languageId,
      version: payload.version ?? 0,
      isDirty: false,
      isClosed: false,
      lineCount,
      eol: "\n",
      getText: (range) => {
        if (!range) return text;
        return text.slice(offsetAt2(range.start), offsetAt2(range.end));
      },
      lineAt,
      offsetAt: offsetAt2,
      positionAt: positionAt2,
      save: async () => true
    };
  }
  function disposeAll(disposables) {
    var _a, _b;
    const copy = disposables.slice();
    for (let i = copy.length - 1; i >= 0; i--) {
      try {
        (_b = (_a = copy[i]) == null ? void 0 : _a.dispose) == null ? void 0 : _b.call(_a);
      } catch {
      }
    }
  }

  // src/runtime.ts
  var SDK_VERSION = "1.0.0";
  function disposable(fn) {
    let done = false;
    return {
      dispose() {
        if (done) return;
        done = true;
        try {
          fn();
        } catch {
        }
      }
    };
  }
  function selectorToJson(selector) {
    if (selector === void 0) return void 0;
    return selector;
  }
  function decodeBase64(value) {
    const binary = atob(value);
    const bytes = new Uint8Array(binary.length);
    for (let index = 0; index < binary.length; index++) bytes[index] = binary.charCodeAt(index);
    return bytes;
  }
  function createExtensionApi(binding) {
    const transport = binding.transport;
    const state = binding.state;
    const post = (method, params = {}) => transport.post(method, params);
    const sync = (method, params = {}) => transport.callSync(method, params);
    const nativeEmitters = /* @__PURE__ */ new Map();
    const nativeTopics = /* @__PURE__ */ new Set();
    function nativeEvent(topic) {
      let emitter = nativeEmitters.get(topic);
      if (!emitter) {
        emitter = new EventEmitter();
        nativeEmitters.set(topic, emitter);
        const bound = emitter;
        if (!nativeTopics.has(topic)) {
          nativeTopics.add(topic);
          if (!state.listeners[topic]) state.listeners[topic] = [];
          state.listeners[topic].push((payload) => bound.fire(payload));
        }
      }
      return emitter.event;
    }
    const onDidExecuteCommand = nativeEvent("commands.didExecute");
    function snapshot() {
      try {
        const raw = sync("editor.getState");
        if (!raw) return void 0;
        state.document = raw;
        state.documentVersion = raw.version;
        return raw;
      } catch {
        return void 0;
      }
    }
    function documentFrom(snap) {
      const payload = {
        uri: snap.uri,
        path: snap.path,
        languageId: snap.languageId,
        text: snap.text,
        version: snap.version,
        line: 0,
        character: 0,
        offset: 0
      };
      const base = buildDocument(payload);
      const doc = base;
      Object.defineProperty(base, "isDirty", { get: () => snap.dirty, enumerable: true });
      Object.defineProperty(base, "save", {
        value: async () => (await post("editor.save")).saved,
        enumerable: false
      });
      return doc;
    }
    function activeDocument() {
      const snap = snapshot();
      return snap ? documentFrom(snap) : void 0;
    }
    function currentSnapshot() {
      const snap = snapshot();
      if (!snap) {
        return {
          uri: "file:///gratux/untitled",
          path: "",
          languageId: "",
          text: "",
          version: 0,
          dirty: false,
          selections: []
        };
      }
      return snap;
    }
    function selectionOf(snap, index = 0) {
      const range = snap.selections[index];
      if (!range) return void 0;
      const text = snap.text;
      const start = Math.min(range.anchor, range.head);
      const end = Math.max(range.anchor, range.head);
      return new Selection(positionAt(text, range.anchor), positionAt(text, range.head));
    }
    function documentPayload(extra = {}) {
      const snap = currentSnapshot();
      return {
        uri: snap.uri,
        path: snap.path,
        languageId: snap.languageId,
        text: snap.text,
        version: snap.version,
        dirty: snap.dirty,
        ...extra
      };
    }
    const commands = {
      registerCommand(id, callback, thisArg) {
        if (!id) throw new Error("registerCommand: id is required");
        state.commands[id] = thisArg ? callback.bind(thisArg) : callback;
        void post("commands.register", { id });
        return disposable(() => {
          delete state.commands[id];
          void post("commands.unregister", { id });
        });
      },
      executeCommand(id, ...args) {
        return post("commands.execute", { id, args });
      },
      getCommands() {
        return post("commands.list");
      },
      onDidExecuteCommand
    };
    function message(severity, messageText, optionsOrItem, ...rest) {
      let options = {};
      let items = rest;
      if (typeof optionsOrItem === "string") {
        items = [optionsOrItem, ...rest];
      } else if (optionsOrItem) {
        options = optionsOrItem;
      }
      return post("window.showMessage", {
        severity,
        message: messageText,
        detail: options.detail ?? "",
        modal: options.modal ?? false,
        items
      }).then((result) => result && result.index >= 0 ? items[result.index] : void 0);
    }
    const webviewViewEmitters = /* @__PURE__ */ new Map();
    function viewEmitters(viewId) {
      let entry = webviewViewEmitters.get(viewId);
      if (!entry) {
        entry = {
          message: new EventEmitter(),
          visibility: new EventEmitter(),
          dispose: new EventEmitter()
        };
        webviewViewEmitters.set(viewId, entry);
      }
      return entry;
    }
    const windowApi = {
      showInformationMessage: (m, o, ...items) => message("info", m, o, ...items),
      showWarningMessage: (m, o, ...items) => message("warning", m, o, ...items),
      showErrorMessage: (m, o, ...items) => message("error", m, o, ...items),
      showQuickPick: async (items, options) => {
        const normalised = items.map(
          (item) => typeof item === "string" ? { label: item } : item
        );
        const result = await post("window.showQuickPick", {
          title: (options == null ? void 0 : options.title) ?? "",
          placeholder: (options == null ? void 0 : options.placeHolder) ?? "",
          canPickMany: (options == null ? void 0 : options.canPickMany) ?? false,
          items: normalised.map((item) => ({
            label: item.label,
            description: item.description ?? "",
            detail: item.detail ?? "",
            picked: item.picked ?? false
          }))
        });
        if (!result) return void 0;
        if ((options == null ? void 0 : options.canPickMany) && Array.isArray(result.indices)) {
          return result.indices.map((i) => normalised[i]).filter(Boolean);
        }
        if (typeof result.index === "number" && result.index >= 0) {
          const picked = normalised[result.index];
          return (picked == null ? void 0 : picked.value) ?? picked;
        }
        return void 0;
      },
      showInputBox: (options) => post("window.showInputBox", {
        title: (options == null ? void 0 : options.title) ?? "",
        prompt: (options == null ? void 0 : options.prompt) ?? "",
        placeHolder: (options == null ? void 0 : options.placeHolder) ?? "",
        value: (options == null ? void 0 : options.value) ?? "",
        password: (options == null ? void 0 : options.password) ?? false
      }).then((result) => result == null ? void 0 : result.value),
      showCustomDialog: (options) => post("window.showDialog", {
        title: options.title,
        message: options.message ?? "",
        buttons: options.buttons ?? ["OK"]
      }).then((result) => (result == null ? void 0 : result.index) ?? 0),
      createStatusBarItem(options) {
        const id = `status-${Date.now()}-${Math.floor(Math.random() * 1e6)}`;
        let text = "";
        let tooltip;
        let commandId;
        let visible = false;
        const push = (show) => {
          void post("window.setStatusBarItem", {
            id,
            text,
            tooltip: tooltip ?? "",
            command: commandId ?? "",
            alignment: (options == null ? void 0 : options.alignment) ?? 0 /* Left */,
            priority: (options == null ? void 0 : options.priority) ?? 0,
            visible: show
          });
        };
        const item = {
          id,
          get text() {
            return text;
          },
          set text(value) {
            text = value ?? "";
            if (visible) push(true);
          },
          get tooltip() {
            return tooltip;
          },
          set tooltip(value) {
            tooltip = value;
            if (visible) push(true);
          },
          get command() {
            return commandId;
          },
          set command(value) {
            commandId = value;
            if (visible) push(true);
          },
          show() {
            visible = true;
            push(true);
          },
          hide() {
            visible = false;
            push(false);
          },
          dispose() {
            void post("window.disposeStatusBarItem", { id });
          }
        };
        state.statusItems[id] = {};
        return item;
      },
      createOutputChannel(name) {
        const id = `out-${name}`;
        if (!state.outputChannels[id]) state.outputChannels[id] = [];
        void post("window.createOutputChannel", { id, name });
        return {
          name,
          append(value) {
            state.outputChannels[id].push(value);
            void post("window.appendOutput", { id, text: value, name });
          },
          appendLine(value) {
            this.append(`${value}
`);
          },
          clear() {
            state.outputChannels[id] = [];
            void post("window.clearOutput", { id });
          },
          show() {
            void post("window.showOutput", { id });
          },
          hide() {
            void post("window.hideOutput", { id });
          },
          dispose() {
            delete state.outputChannels[id];
            void post("window.disposeOutput", { id });
          }
        };
      },
      createLogOutputChannel(name) {
        const channel = this.createOutputChannel(name);
        const stamp = () => (/* @__PURE__ */ new Date()).toISOString().substring(11, 23);
        const original = channel.appendLine.bind(channel);
        channel.appendLine = (value) => original(`[${stamp()}] ${value}`);
        channel.info = (m) => channel.appendLine(`INFO ${m}`);
        channel.warn = (m) => channel.appendLine(`WARN ${m}`);
        channel.error = (m) => channel.appendLine(`ERROR ${m instanceof Error ? m.message : m}`);
        channel.debug = (m) => channel.appendLine(`DEBUG ${m}`);
        return channel;
      },
      async withProgress(options, task) {
        const started = await post("window.progressStart", {
          title: options.title,
          cancellable: options.cancellable ?? false
        });
        const id = (started == null ? void 0 : started.id) ?? "";
        const cts = new CancellationTokenSource();
        const cancelListener = nativeEvent("window.progressCancelled")((event) => {
          if ((event == null ? void 0 : event.id) === id) cts.cancel();
        });
        const progress = {
          report(value) {
            void post("window.progressReport", { id, ...value });
          }
        };
        try {
          return await task(progress, cts.token);
        } finally {
          cancelListener.dispose();
          cts.dispose();
          void post("window.progressEnd", { id });
        }
      },
      registerWebviewViewProvider(viewId, provider) {
        state.webviewViews[viewId] = { provider };
        void post("window.registerWebviewViewProvider", { viewId });
        return disposable(() => {
          delete state.webviewViews[viewId];
          void post("window.unregisterWebviewViewProvider", { viewId });
        });
      },
      async showView(viewId) {
        await post("window.showView", { viewId });
      },
      async hideView(viewId) {
        await post("window.hideView", { viewId });
      },
      async closeView(viewId) {
        await post("window.closeView", { viewId });
      },
      onDidChangeActiveWebviewView: nativeEvent("window.activeWebviewView")
    };
    function resolveWebviewView(viewId, payload) {
      const registration = state.webviewViews[viewId];
      if (!registration) return;
      const emitters = viewEmitters(viewId);
      let html = "";
      const webview = {
        get html() {
          return html;
        },
        set html(value) {
          html = value ?? "";
          void post("window.webviewHtml", { viewId, html });
        },
        options: { enableScripts: true },
        postMessage: (message2) => post("window.webviewPostMessage", { viewId, message: message2 }).then(
          (result) => Boolean(result == null ? void 0 : result.delivered)
        ),
        onDidReceiveMessage: emitters.message.event,
        asWebviewUri: (path) => {
          const extensionPath2 = String(binding.manifest.__extensionPath ?? "").replace(/[\\/]+$/, "");
          let relativePath = path;
          if (path.startsWith("file:")) relativePath = Uri.parse(path).fsPath;
          if (extensionPath2 && (relativePath === extensionPath2 || relativePath.startsWith(`${extensionPath2}/`))) {
            relativePath = relativePath.slice(extensionPath2.length);
          } else if (relativePath.startsWith("/")) {
            throw new Error("Webview resources must be inside the extension package");
          }
          const segments = relativePath.split(/[\\/]+/).filter((segment) => segment && segment !== ".");
          if (segments.some((segment) => segment === "..")) {
            throw new Error("Webview resource path cannot escape the extension package");
          }
          return Uri.parse(
            `https://gratux.extension/${encodeURIComponent(binding.extensionId)}/${segments.map(encodeURIComponent).join("/")}`
          );
        }
      };
      const view = {
        viewId,
        title: payload.title ?? viewId,
        visible: payload.visible ?? true,
        webview,
        show() {
          void post("window.showView", { viewId });
        },
        onDidChangeVisibility: emitters.visibility.event,
        onDidDispose: emitters.dispose.event
      };
      const subscriptions = [];
      try {
        void Promise.resolve(
          state.webviewViews[viewId].provider.resolveWebviewView(view, { subscriptions }, {
            isCancellationRequested: false,
            onCancellationRequested: () => disposable(() => {
            })
          })
        ).catch((error) => {
          binding.log("error", `view provider ${viewId} failed: ${String(error)}`);
        });
      } catch (error) {
        binding.log("error", `view provider ${viewId} failed: ${String(error)}`);
      }
    }
    function workspaceInfo() {
      try {
        return sync("workspace.info");
      } catch {
        return { root: "", name: "", folders: [] };
      }
    }
    function configuration(section = "") {
      return {
        get(key, defaultValue) {
          const full = section ? `${section}.${key}` : key;
          try {
            const result = sync("config.get", { key: full });
            return (result == null ? void 0 : result.found) ? result.value : defaultValue;
          } catch {
            return defaultValue;
          }
        },
        has(key) {
          var _a;
          const full = section ? `${section}.${key}` : key;
          try {
            return Boolean((_a = sync("config.get", { key: full })) == null ? void 0 : _a.found);
          } catch {
            return false;
          }
        },
        async update(key, value, target = "workspace") {
          const full = section ? `${section}.${key}` : key;
          await post("config.update", { key: full, value, target });
        }
      };
    }
    const workspace = {
      get rootPath() {
        return workspaceInfo().root;
      },
      get name() {
        return workspaceInfo().name;
      },
      get rootUri() {
        return Uri.file(workspaceInfo().root);
      },
      get folders() {
        return workspaceInfo().folders.map((folder) => ({
          uri: Uri.file(folder.path),
          name: folder.name,
          path: folder.path
        }));
      },
      getInfo() {
        const info = workspaceInfo();
        return {
          root: info.root,
          name: info.name,
          folders: info.folders.map((folder) => ({
            uri: Uri.file(folder.path),
            name: folder.name,
            path: folder.path
          }))
        };
      },
      relativePath(path) {
        const root = workspaceInfo().root.replace(/\/+$/, "");
        if (root && path.startsWith(`${root}/`)) return path.substring(root.length + 1);
        return path;
      },
      findFiles(include, exclude, maxResults = 200) {
        return post("workspace.findFiles", { include, exclude: exclude ?? "", maxResults });
      },
      async openFile(path, options) {
        await post("workspace.openFile", {
          path,
          line: (options == null ? void 0 : options.line) ?? 0,
          column: (options == null ? void 0 : options.column) ?? 0,
          preview: (options == null ? void 0 : options.preview) ?? true
        });
      },
      async saveAll() {
        const result = await post("workspace.saveAll");
        return Boolean(result == null ? void 0 : result.saved);
      },
      watch(pattern = "**/*", options) {
        const unsubscribers = [];
        const created = new EventEmitter();
        const changed = new EventEmitter();
        const deleted = new EventEmitter();
        let watchId = "";
        void post("workspace.watch", {
          pattern,
          recursive: (options == null ? void 0 : options.recursive) ?? true
        }).then((result) => {
          watchId = (result == null ? void 0 : result.id) ?? "";
        });
        const entry = (topic, emitter) => {
          unsubscribers.push(
            nativeEvent(topic)((event) => {
              if (!watchId || (event == null ? void 0 : event.watchId) === watchId) emitter.fire({ path: event.path });
            })
          );
        };
        entry("workspace.fileCreated", created);
        entry("workspace.fileChanged", changed);
        entry("workspace.fileDeleted", deleted);
        const watcher = {
          pattern,
          onDidCreate: created.event,
          onDidChange: changed.event,
          onDidDelete: deleted.event,
          dispose() {
            unsubscribers.forEach((d) => d.dispose());
            if (watchId) void post("workspace.unwatch", { id: watchId });
            created.dispose();
            changed.dispose();
            deleted.dispose();
          }
        };
        return watcher;
      },
      getConfiguration(section) {
        return configuration(section);
      },
      onDidChangeWorkspaceFolders: nativeEvent("workspace.didChangeRoot"),
      onDidCreateFiles: nativeEvent("workspace.fileCreated"),
      onDidChangeFiles: nativeEvent("workspace.fileChanged"),
      onDidDeleteFiles: nativeEvent("workspace.fileDeleted")
    };
    const fs = {
      readFile: (path) => post("fs.readFile", { path }),
      readFileBytes: async (path) => decodeBase64(await post("fs.readFileBytes", { path })),
      readFileSync: (path) => sync("fs.readFileSync", { path }) ?? "",
      writeFile: async (path, content) => {
        await post("fs.writeFile", { path, content });
      },
      writeFileSync: (path, content) => {
        sync("fs.writeFileSync", { path, content });
      },
      exists: (path) => Boolean(sync("fs.exists", { path })),
      stat: (path) => post("fs.stat", { path }),
      statSync: (path) => sync("fs.stat", { path }),
      readDirectory: (path) => post("fs.readDirectory", { path }),
      createDirectory: async (path) => {
        await post("fs.createDirectory", { path });
      },
      delete: async (path, options) => {
        await post("fs.delete", { path, recursive: (options == null ? void 0 : options.recursive) ?? true });
      },
      rename: async (from, to) => {
        await post("fs.rename", { from, to });
      },
      copy: async (from, to) => {
        await post("fs.copy", { from, to });
      },
      resolveWorkspacePath(relative) {
        const info = workspaceInfo();
        if (!info.root) return void 0;
        const parts = [];
        for (const segment of relative.split("/")) {
          if (!segment || segment === ".") continue;
          if (segment === "..") {
            if (!parts.length) return void 0;
            parts.pop();
          } else {
            parts.push(segment);
          }
        }
        const resolved = `${info.root.replace(/\/+$/, "")}/${parts.join("/")}`;
        return resolved.startsWith(info.root) ? resolved : void 0;
      },
      onDidChange: nativeEvent("fs.didChange")
    };
    const editor = {
      getActiveDocument() {
        return activeDocument();
      },
      getActiveEditorState() {
        const snap = snapshot();
        if (!snap) return void 0;
        const doc = documentFrom(snap);
        const selections = snap.selections.map(
          (range) => new Selection(positionAt(snap.text, range.anchor), positionAt(snap.text, range.head))
        );
        const primary = selections[0];
        if (!primary) return void 0;
        return {
          document: doc,
          selection: primary,
          selections,
          visibleRanges: [new Range(new Position(0, 0), positionAt(snap.text, snap.text.length))]
        };
      },
      getText() {
        return currentSnapshot().text;
      },
      getSelection() {
        return selectionOf(currentSnapshot());
      },
      getSelections() {
        const snap = currentSnapshot();
        return snap.selections.map(
          (range) => new Selection(positionAt(snap.text, range.anchor), positionAt(snap.text, range.head))
        );
      },
      insertText: async (text) => (await post("editor.insertText", { text })).ok,
      replaceSelection: async (text) => (await post("editor.replaceSelection", { text })).ok,
      replaceRange: async (start, end, text) => (await post("editor.replaceRange", { start, end, text })).ok,
      applyEdits: async (edits) => (await post("editor.applyEdits", { edits })).ok,
      setSelection: async (start, end) => (await post("editor.setSelection", { anchor: start, head: end ?? start })).ok,
      revealLine: async (line, column) => (await post("editor.revealLine", { line, column: column ?? 1 })).ok,
      save: async () => (await post("editor.save")).saved,
      openFile: async (path, options) => (await post("workspace.openFile", { path, line: (options == null ? void 0 : options.line) ?? 0, column: (options == null ? void 0 : options.column) ?? 0 })).ok,
      find: (query, options) => post("editor.find", { query, ...options }),
      replaceAll: (query, replacement, options) => post("editor.replaceAll", { query, replacement, caseSensitive: (options == null ? void 0 : options.caseSensitive) ?? false }).then((r) => (r == null ? void 0 : r.count) ?? 0),
      setDecorations: async (owner, decorations) => (await post("editor.setDecorations", { owner, decorations })).ok,
      clearDecorations: async (owner) => (await post("editor.clearDecorations", { owner })).ok,
      onDidChangeActiveDocument: nativeEvent("editor.activeChanged"),
      onDidChangeDocument: nativeEvent("editor.documentChanged"),
      onDidChangeSelection: nativeEvent("editor.selectionChanged"),
      onDidSaveDocument: nativeEvent("editor.saved")
    };
    let providerSequence = 0;
    function registerProvider(type, selector, provider, triggerCharacters) {
      const id = ++providerSequence;
      if (!state.providers[type]) state.providers[type] = [];
      state.providers[type].push({ id, selector, provider, triggerCharacters });
      void post("languages.registerProvider", {
        id,
        type,
        selector: selectorToJson(selector),
        triggerCharacters: triggerCharacters ?? []
      });
      return disposable(() => {
        const list = state.providers[type] ?? [];
        const index = list.findIndex((entry) => entry.id === id);
        if (index >= 0) list.splice(index, 1);
        void post("languages.unregisterProvider", { type, id });
      });
    }
    function makeCollection(name) {
      const store = {};
      return {
        name,
        set(uri, diagnostics) {
          store[uri] = diagnostics;
          void post("languages.setDiagnostics", { uri, diagnostics, owner: name });
        },
        get(uri) {
          return store[uri] ?? [];
        },
        delete(uri) {
          delete store[uri];
          void post("languages.setDiagnostics", { uri, diagnostics: [], owner: name });
        },
        clear() {
          for (const uri of Object.keys(store)) {
            void post("languages.setDiagnostics", { uri, diagnostics: [], owner: name });
          }
          for (const key of Object.keys(store)) delete store[key];
        },
        dispose() {
          this.clear();
        }
      };
    }
    const languages = {
      register(language) {
        void post("languages.registerLanguage", language);
        return disposable(() => {
          void post("languages.unregisterLanguage", { id: language.id });
        });
      },
      getLanguages: () => post("languages.list"),
      registerCompletionItemProvider: (selector, provider, triggerCharacters) => registerProvider("completion", selector, provider, triggerCharacters),
      registerHoverProvider: (selector, provider) => registerProvider("hover", selector, provider),
      registerDefinitionProvider: (selector, provider) => registerProvider("definition", selector, provider),
      registerReferenceProvider: (selector, provider) => registerProvider("references", selector, provider),
      registerDocumentFormattingEditProvider: (selector, provider) => registerProvider("formatting", selector, provider),
      registerCodeActionProvider: (selector, provider) => registerProvider("codeActions", selector, provider),
      registerDocumentSymbolProvider: (selector, provider) => registerProvider("symbols", selector, provider),
      createDiagnosticCollection: (name = "diagnostics") => makeCollection(name),
      setDiagnostics(uri, diagnostics) {
        void post("languages.setDiagnostics", { uri, diagnostics, owner: "extension" });
      },
      getDiagnostics: (uri) => post("languages.getDiagnostics", uri ? { uri } : {}),
      // Diagnostic objects are plain JSON; the native side repaints line decorations.
      onDidChangeDiagnostics: nativeEvent("languages.diagnosticsChanged")
    };
    const lsp = {
      registerServer(spec) {
        void post("lsp.registerServer", spec);
        return disposable(() => {
          void post("lsp.unregisterServer", { id: spec.id });
        });
      },
      install: (id) => post("lsp.install", { id }).then((r) => Boolean(r == null ? void 0 : r.ok)),
      start: (id) => post("lsp.start", { id }).then((r) => Boolean(r == null ? void 0 : r.ok)),
      stop: (id) => post("lsp.stop", { id }).then((r) => Boolean(r == null ? void 0 : r.ok)),
      status: () => post("lsp.status"),
      complete: (request) => post("lsp.complete", request).then((r) => r ?? []),
      hover: (request) => post("lsp.hover", request).then(
        (r) => r && Object.keys(r).length ? r : void 0
      ),
      definition: (request) => post("lsp.definition", request).then((r) => r ?? []),
      diagnostics: (request) => post("lsp.diagnostics", request).then((r) => r ?? []),
      onDidChangeStatus: nativeEvent("lsp.statusChanged")
    };
    const terminalObjects = /* @__PURE__ */ new Map();
    const terminalCloseEmitters = /* @__PURE__ */ new Map();
    const terminalDataEmitters = /* @__PURE__ */ new Map();
    const onDidWriteTerminalData = nativeEvent("terminal.data");
    onDidWriteTerminalData((event) => {
      const emitter = terminalDataEmitters.get(event.id);
      emitter == null ? void 0 : emitter.fire(event.data);
    });
    const onDidCloseTerminal = nativeEvent("terminal.closed");
    onDidCloseTerminal((event) => {
      var _a;
      (_a = terminalCloseEmitters.get(event.id)) == null ? void 0 : _a.fire({ exitCode: event.exitCode });
      terminalDataEmitters.delete(event.id);
      terminalCloseEmitters.delete(event.id);
      terminalObjects.delete(event.id);
    });
    function makeTerminal(info) {
      if (!terminalDataEmitters.has(info.id)) terminalDataEmitters.set(info.id, new EventEmitter());
      if (!terminalCloseEmitters.has(info.id)) terminalCloseEmitters.set(info.id, new EventEmitter());
      const dataEmitter = terminalDataEmitters.get(info.id);
      const closeEmitter = terminalCloseEmitters.get(info.id);
      const terminal2 = {
        id: info.id,
        get name() {
          return info.name;
        },
        get cwd() {
          return info.cwd;
        },
        get shellPath() {
          return info.shellPath ?? "";
        },
        get pid() {
          return info.pid;
        },
        sendText: async (text, addNewline = true) => (await post("terminal.sendText", { id: info.id, text, addNewline })).ok,
        execute: async (command) => (await post("terminal.execute", { id: info.id, command })).ok,
        read: () => post("terminal.read", { id: info.id }),
        resize: async (cols, rows) => (await post("terminal.resize", { id: info.id, cols, rows })).ok,
        show: async () => {
          await post("terminal.show", { id: info.id });
        },
        close() {
          void post("terminal.close", { id: info.id });
        },
        onDidWriteData: dataEmitter.event,
        onDidClose: closeEmitter.event
      };
      terminalObjects.set(info.id, terminal2);
      return terminal2;
    }
    const terminal = {
      createTerminal(options) {
        const opts = typeof options === "string" ? { name: options } : options ?? {};
        const created = sync(
          "terminal.create",
          {
            name: opts.name ?? "",
            cwd: opts.cwd ?? "",
            env: opts.env ?? {},
            showInPanel: opts.showInPanel ?? false
          }
        );
        return makeTerminal(created);
      },
      getTerminal(id) {
        return terminalObjects.get(id);
      },
      get terminals() {
        return Array.from(terminalObjects.values());
      },
      list: () => post("terminal.list"),
      getProfiles: () => post("terminal.getProfiles"),
      show: async (id) => {
        await post("terminal.show", id ? { id } : {});
      },
      onDidOpenTerminal: nativeEvent("terminal.opened"),
      onDidCloseTerminal,
      onDidWriteTerminalData,
      get activeTerminal() {
        const id = sync("terminal.active").id;
        return terminalObjects.get(id);
      }
    };
    const network = {
      fetch: (request, token) => {
        const options = typeof request === "string" ? { url: request } : request;
        if (token == null ? void 0 : token.isCancellationRequested) return Promise.reject(new Error("Request cancelled"));
        return post("network.fetch", options);
      },
      cancelAll: async () => {
        await post("network.cancelAll");
      },
      async createWebSocket(url, protocols) {
        await post("network.authorizeWebSocket", { url });
        const open = new EventEmitter();
        const message2 = new EventEmitter();
        const error = new EventEmitter();
        const close = new EventEmitter();
        const socket = new WebSocket(url, protocols);
        socket.onopen = () => open.fire();
        socket.onmessage = (event) => message2.fire(typeof event.data === "string" ? event.data : String(event.data));
        socket.onerror = () => error.fire({ message: "WebSocket error" });
        socket.onclose = (event) => {
          close.fire({ code: event.code ?? 0, reason: event.reason ?? "" });
        };
        const wrapper = {
          url,
          send: (data) => socket.send(data),
          close: (code, reason) => socket.close(code, reason),
          onOpen: open.event,
          onMessage: message2.event,
          onError: error.event,
          onClose: close.event,
          dispose: () => socket.close()
        };
        return wrapper;
      },
      onDidCompleteRequest: nativeEvent("network.completed")
    };
    function localMemento(prefix) {
      const cache = {};
      return {
        get(key, defaultValue) {
          const full = `${prefix}${key}`;
          if (full in cache) return cache[full];
          try {
            const result = sync("storage.get", { key: full });
            if (result == null ? void 0 : result.found) {
              cache[full] = result.value;
              return result.value;
            }
          } catch {
          }
          return defaultValue;
        },
        update(key, value) {
          cache[`${prefix}${key}`] = value;
          return post("storage.set", { key: `${prefix}${key}`, value }).then(() => void 0);
        },
        keys() {
          return Object.keys(cache).map((entry) => entry.substring(prefix.length));
        }
      };
    }
    const storage = {
      get(key, defaultValue) {
        try {
          const result = sync("storage.get", { key });
          return (result == null ? void 0 : result.found) ? result.value : defaultValue;
        } catch {
          return defaultValue;
        }
      },
      async set(key, value) {
        await post("storage.set", { key, value });
      },
      async delete(key) {
        await post("storage.delete", { key });
      },
      keys: () => sync("storage.keys") ?? [],
      async clear() {
        await post("storage.clear");
      },
      secrets: {
        get: (key) => post("storage.secretGet", { key }).then((r) => r == null ? void 0 : r.value),
        set: async (key, value) => {
          await post("storage.secretSet", { key, value });
        },
        delete: async (key) => {
          await post("storage.secretDelete", { key });
        }
      },
      onDidChange: nativeEvent("storage.didChange")
    };
    const config = {
      get(key, defaultValue) {
        return configuration().get(key, defaultValue);
      },
      has: (key) => configuration().has(key),
      update: (key, value, target) => configuration().update(key, value, target),
      onDidChange: nativeEvent("config.didChange"),
      getConfiguration: (section) => configuration(section)
    };
    const android = {
      showNotification: async (options) => (await post("android.showNotification", options)).ok,
      copyToClipboard: async (text) => (await post("android.copyToClipboard", { text })).ok,
      readClipboard: () => post("android.readClipboard"),
      share: async (options) => (await post("android.share", options)).ok,
      openUrl: async (url) => (await post("android.openUrl", { url })).ok,
      getDeviceInfo: () => sync("android.deviceInfo"),
      pickDocument: (options) => post("android.pickDocument", options ?? {}),
      readDocument: (uri) => post("android.readDocument", { uri }),
      readDocumentBytes: async (uri) => decodeBase64(await post("android.readDocumentBytes", { uri })),
      writeDocument: async (uri, content) => (await post("android.writeDocument", { uri, content })).ok,
      onDidChangeLifecycle: nativeEvent("android.lifecycle")
    };
    const streamHandles = /* @__PURE__ */ new Map();
    function streamEmitters(requestId) {
      let entry = streamHandles.get(requestId);
      if (!entry) {
        entry = { chunks: new EventEmitter(), done: new EventEmitter(), error: new EventEmitter() };
        streamHandles.set(requestId, entry);
      }
      return entry;
    }
    nativeEvent("ai.chunk")((event) => {
      streamEmitters(event.requestId).chunks.fire(event.chunk);
    });
    nativeEvent("ai.done")((event) => {
      streamEmitters(event.requestId).done.fire(event.text);
    });
    nativeEvent("ai.error")((event) => {
      streamEmitters(event.requestId).error.fire(event.error);
    });
    const ai = {
      getProviders: () => post("ai.providers"),
      request: (options) => post("ai.request", options).then((r) => r.text),
      stream(options) {
        const requestId = options.requestId ?? `ai-${Date.now()}-${Math.floor(Math.random() * 1e6)}`;
        const emitters = streamEmitters(requestId);
        if (options.onChunk) emitters.chunks.event(options.onChunk);
        if (options.onDone) emitters.done.event(options.onDone);
        if (options.onError) emitters.error.event(options.onError);
        const textPromise = new Promise((resolve, reject) => {
          emitters.done.event((text) => resolve(text));
          emitters.error.event((error) => reject(new Error(error)));
        });
        void post("ai.stream", { ...options, requestId });
        const handle = {
          requestId,
          text: textPromise,
          dispose: () => {
            void post("ai.cancel", { requestId });
          }
        };
        return handle;
      },
      cancel: (requestId) => post("ai.cancel", { requestId }).then((r) => Boolean(r == null ? void 0 : r.ok)),
      getModels: (provider) => post("ai.models", provider ? { provider } : {}),
      onDidRegisterProvider: nativeEvent("ai.providerRegistered")
    };
    let cachedEnv;
    function envInfo() {
      if (!cachedEnv) {
        try {
          cachedEnv = sync("env.info");
        } catch {
          cachedEnv = {};
        }
      }
      return cachedEnv;
    }
    const env = {
      get appVersion() {
        return String(envInfo().appVersion ?? "");
      },
      get sdkVersion() {
        return String(envInfo().sdkVersion ?? SDK_VERSION);
      },
      get platform() {
        return String(envInfo().platform ?? "android");
      },
      get arch() {
        return String(envInfo().arch ?? "");
      },
      get prefix() {
        return String(envInfo().prefix ?? "");
      },
      get home() {
        return String(envInfo().home ?? "");
      },
      get workspace() {
        return String(envInfo().workspace ?? "");
      },
      get isTermuxInstalled() {
        return Boolean(envInfo().isTermuxInstalled);
      }
    };
    let granted;
    const onDidChangePermissions = nativeEvent("permissions.didChange");
    onDidChangePermissions(() => {
      granted = void 0;
    });
    const permissions = {
      check(permission) {
        try {
          if (!granted) {
            const info = sync("permissions.list");
            granted = (info == null ? void 0 : info.granted) ?? [];
          }
          return granted.includes(permission);
        } catch {
          return false;
        }
      },
      getGranted() {
        try {
          return sync("permissions.list").granted ?? [];
        } catch {
          return [];
        }
      },
      getDeclared() {
        try {
          return sync("permissions.list").declared ?? [];
        } catch {
          return [];
        }
      },
      async request(permission) {
        const result = await post("permissions.request", { permission });
        return Boolean(result == null ? void 0 : result.granted);
      },
      onDidChange: onDidChangePermissions
    };
    const api = {
      version: SDK_VERSION,
      commands,
      window: windowApi,
      workspace,
      fs,
      editor,
      languages,
      lsp,
      terminal,
      network,
      storage,
      config,
      android,
      ai,
      env,
      permissions
    };
    const extensionPath = String(binding.manifest.__extensionPath ?? "");
    const logChannel = windowApi.createLogOutputChannel(String(binding.manifest.name ?? binding.extensionId));
    const globalState = localMemento("global.");
    const workspaceState = localMemento("workspace.");
    const context = {
      extensionId: binding.extensionId,
      extensionPath,
      extension: {
        id: binding.extensionId,
        packageJSON: binding.manifest,
        extensionUri: Uri.file(extensionPath)
      },
      subscriptions: [],
      globalState,
      workspaceState,
      storage: localMemento("state."),
      log: logChannel,
      asAbsolutePath(relativePath) {
        return `${extensionPath.replace(/\/+$/, "")}/${relativePath.replace(/^\/+/, "")}`;
      }
    };
    const internal = {
      resolveWebviewView,
      deliverViewMessage(viewId, message2) {
        viewEmitters(viewId).message.fire(message2);
      },
      setViewVisibility(viewId, visible) {
        viewEmitters(viewId).visibility.fire(visible);
      },
      disposeView(viewId) {
        const emitters = webviewViewEmitters.get(viewId);
        if (!emitters) return;
        emitters.dispose.fire();
        emitters.dispose.dispose();
        emitters.message.dispose();
        emitters.visibility.dispose();
        webviewViewEmitters.delete(viewId);
      }
    };
    return { api, context, internal };
  }

  // src/manifest.ts
  var MANIFEST_SCHEMA_VERSION = 1;
  var PERMISSIONS = {
    editorRead: "editor.read",
    editorWrite: "editor.write",
    editorDecorations: "editor.decorations",
    terminalExecute: "terminal.execute",
    terminalRead: "terminal.read",
    filesystemRead: "filesystem.read",
    filesystemWrite: "filesystem.write",
    filesystemUnrestricted: "filesystem.unrestricted",
    workspaceRead: "workspace.read",
    workspaceWrite: "workspace.write",
    networkRequest: "network.request",
    networkWebSocket: "network.websocket",
    uiPanel: "ui.panel",
    uiSidebar: "ui.sidebar",
    uiStatusBar: "ui.statusbar",
    uiNotifications: "ui.notifications",
    androidNotifications: "android.notifications",
    androidDocuments: "android.documents",
    androidClipboard: "android.clipboard",
    androidShare: "android.share",
    androidOpenUrl: "android.openUrl",
    aiRequest: "ai.request",
    configWrite: "config.write",
    storageSecret: "storage.secret",
    commandsRegister: "commands.register",
    languagesRegister: "languages.register",
    lspRegister: "lsp.register"
  };
  function defineManifest(manifest) {
    return manifest;
  }
  return __toCommonJS(host_entry_exports);
})();
