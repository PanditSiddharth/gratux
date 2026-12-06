/*
 * Gratux extension host shim.
 *
 * Runs inside a hidden WebView. Kotlin drives it through the `GratuxHost` global:
 *
 *   GratuxHost.loadExtension(json)      register a package (lazy: code runs on activation)
 *   GratuxHost.activate(id, event)      run activate(context) once
 *   GratuxHost.deactivate(id)           run deactivate() and dispose the context
 *   GratuxHost.receive(id, ok, r, err)  answer of an asynchronous native call
 *   GratuxHost.emit(topic, json)        native event
 *   GratuxHost.dispatchCommand(...)     run a command handler, answer to Kotlin
 *   GratuxHost.requestProvider(...)     query language providers of one extension
 *
 * The rich API (commands, window, workspace, ...) is built by the SDK
 * (`GratuxSdk.createExtensionApi`) over a per-extension `binding` object. The
 * binding also carries the per-extension mutable state (command handlers,
 * providers, event listeners), so an extension that bundles its own copy of the
 * SDK still talks to the same registry as the host-provided `require('gratux')`.
 */
(function () {
  "use strict";

  var NATIVE = globalThis.GratuxNative;
  if (!NATIVE) {
    console.error("Gratux extension host: native bridge is missing");
    return;
  }

  if (!globalThis.GratuxSdk || typeof globalThis.GratuxSdk.createExtensionApi !== "function") {
    NATIVE.crash(
      "The extension SDK bundle (extension-sdk.js) did not load. Extensions cannot run.",
      null
    );
    return;
  }
  var SDK = globalThis.GratuxSdk;

  var modules = Object.create(null);
  var pending = Object.create(null);
  var sequence = 0;

  function safeString(value) {
    if (value === undefined) return "undefined";
    if (typeof value === "string") return value;
    try {
      return JSON.stringify(value);
    } catch (e) {
      return String(value);
    }
  }

  function makeConsole(ext) {
    function emit(level) {
      return function () {
        var parts = [];
        for (var i = 0; i < arguments.length; i++) parts.push(safeString(arguments[i]));
        var message = parts.join(" ");
        try {
          NATIVE.log(ext.id, level, message);
        } catch (e) {
          /* bridge gone */
        }
      };
    }
    return {
      log: emit("info"),
      info: emit("info"),
      warn: emit("warn"),
      error: emit("error"),
      debug: emit("debug"),
      trace: emit("trace")
    };
  }

  function makeTransport(ext) {
    return {
      extensionId: ext.id,
      callSync: function (method, params) {
        var response = NATIVE.call(
          JSON.stringify({
            extensionId: ext.id,
            token: ext.token,
            method: method,
            params: params === undefined ? {} : params
          })
        );
        var parsed;
        try {
          parsed = JSON.parse(response);
        } catch (e) {
          throw new Error("Invalid response from the Gratux runtime for " + method);
        }
        if (!parsed.ok) {
          var error = new Error((parsed.error && parsed.error.message) || "Gratux API error");
          error.code = (parsed.error && parsed.error.code) || "error";
          throw error;
        }
        return parsed.result;
      },
      post: function (method, params) {
        var id = ++sequence;
        return new Promise(function (resolve, reject) {
          pending[id] = { resolve: resolve, reject: reject, method: method };
          try {
            NATIVE.post(
              JSON.stringify({
                id: id,
                extensionId: ext.id,
                token: ext.token,
                method: method,
                params: params === undefined ? {} : params
              })
            );
          } catch (e) {
            delete pending[id];
            reject(e);
          }
        });
      },
      log: function (level, message) {
        try {
          NATIVE.log(ext.id, level || "info", String(message));
        } catch (e) {
          /* ignore */
        }
      }
    };
  }

  function reportRuntime(method, params) {
    try {
      NATIVE.post(
        JSON.stringify({
          id: 0,
          extensionId: "__runtime__",
          token: "__runtime__",
          method: method,
          params: params || {}
        })
      );
    } catch (e) {
      /* bridge gone */
    }
  }

  function createModule(definition) {
    var manifest = definition.manifest || {};
    var ext = {
      id: definition.id,
      token: definition.token,
      manifest: manifest,
      code: definition.code || "",
      activationEvents: manifest.activationEvents || [],
      loaded: false,
      loadedAt: 0,
      activated: false,
      activationError: null,
      activationPromise: null,
      exports: null,
      context: null,
      api: null,
      internal: null,
      binding: null,
      console: null
    };

    ext.console = makeConsole(ext);
    ext.binding = {
      extensionId: ext.id,
      token: ext.token,
      manifest: manifest,
      transport: makeTransport(ext),
      state: SDK.createState(),
      log: function (level, message) {
        ext.console[level === "error" ? "error" : level === "warn" ? "warn" : "log"](message);
      }
    };
    var created = SDK.createExtensionApi(ext.binding);
    ext.api = created.api;
    ext.context = created.context;
    ext.internal = created.internal || null;
    return ext;
  }

  function ensureLoaded(ext) {
    if (ext.loaded) return;
    ext.loaded = true;
    ext.loadedAt = Date.now();
    var module = { exports: {} };
    var requireFn = function (name) {
      if (name === "gratux" || name === "@gratux/sdk" || name === "@gratux/sdk/index") return ext.api;
      if (name === "./gratux" || name === "gratux/sdk") return ext.api;
      throw new Error(
        "Cannot find module '" +
          name +
          "'. Bundled extensions must include their dependencies (use esbuild --bundle)."
      );
    };
    try {
      var factory = new Function(
        "exports",
        "module",
        "require",
        "gratux",
        "console",
        ext.code + "\n//# sourceURL=gratux-extension://" + ext.id + "/" + (ext.manifest.main || "extension.js")
      );
      factory(module.exports, module, requireFn, ext.api, ext.console);
      ext.exports = module.exports || {};
    } catch (e) {
      ext.activationError = "Failed to load " + ext.id + ": " + (e && e.stack ? e.stack : e);
      reportRuntime("runtime.loadFailed", { id: ext.id, error: String(e && e.message ? e.message : e) });
      throw e;
    }
  }

  function ensureActivated(ext, event) {
    if (!ext) return Promise.reject(new Error("Extension is not loaded"));
    if (ext.activationError && !ext.activated) {
      return Promise.reject(new Error(ext.activationError));
    }
    if (ext.activated) return ext.activationPromise || Promise.resolve(true);
    try {
      ensureLoaded(ext);
    } catch (e) {
      return Promise.reject(e);
    }
    ext.activated = true;
    ext.activationPromise = Promise.resolve()
      .then(function () {
        if (ext.exports && typeof ext.exports.activate === "function") {
          return ext.exports.activate(ext.context);
        }
        return undefined;
      })
      .then(function () {
        reportRuntime("runtime.activated", { id: ext.id, event: event || "manual", error: null });
        return true;
      })
      .catch(function (e) {
        ext.activationError = String(e && e.stack ? e.stack : e);
        ext.console.error("activation failed: " + ext.activationError);
        reportRuntime("runtime.activated", {
          id: ext.id,
          event: event || "manual",
          error: String(e && e.message ? e.message : e)
        });
        return false;
      });
    return ext.activationPromise;
  }

  function findModule(id) {
    return modules[id] || null;
  }

  function dispatchEvent(ext, topic, payload) {
    var listeners = ext.binding.state.listeners[topic];
    if (!listeners || !listeners.length) return;
    for (var i = 0; i < listeners.length; i++) {
      try {
        listeners[i](payload);
      } catch (e) {
        ext.console.error("event handler for " + topic + " failed: " + (e && e.stack ? e.stack : e));
      }
    }
  }

  // ------------------------------------------------------------ host surface

  globalThis.GratuxHost = {
    loadExtension: function (json) {
      var definition;
      try {
        definition = JSON.parse(json);
      } catch (e) {
        NATIVE.crash("Invalid extension definition: " + e.message, null);
        return;
      }
      if (modules[definition.id]) {
        // Reloading an extension: drop the old module first.
        try {
          this.deactivate(definition.id);
        } catch (e) {
          /* ignore */
        }
      }
      var ext = createModule(definition);
      modules[ext.id] = ext;
      reportRuntime("runtime.loaded", { id: ext.id });
    },

    activate: function (id, event) {
      var ext = findModule(id);
      if (!ext) return;
      ensureActivated(ext, event || "manual");
    },

    deactivate: function (id) {
      var ext = findModule(id);
      if (!ext) return;
      var result = Promise.resolve();
      try {
        if (ext.loaded && ext.exports && typeof ext.exports.deactivate === "function" && ext.activated) {
          result = Promise.resolve(ext.exports.deactivate()).catch(function (e) {
            ext.console.error("deactivate() failed: " + (e && e.stack ? e.stack : e));
          });
        }
      } catch (e) {
        ext.console.error("deactivate() threw: " + e);
      }
      result.then(function () {
        try {
          if (ext.context && ext.context.subscriptions) {
            SDK.disposeAll(ext.context.subscriptions);
          }
        } catch (e) {
          /* ignore */
        }
        ext.binding.state.commands = Object.create(null);
        ext.binding.state.providers = Object.create(null);
        ext.binding.state.listeners = Object.create(null);
        ext.activated = false;
        ext.activationPromise = null;
        ext.loaded = false;
        ext.exports = null;
        delete modules[ext.id];
        reportRuntime("runtime.deactivated", { id: ext.id });
      });
    },

    receive: function (id, ok, resultJson, errorMessage) {
      var entry = pending[id];
      if (!entry) return;
      delete pending[id];
      if (ok) {
        try {
          entry.resolve(resultJson === null || resultJson === undefined ? undefined : JSON.parse(resultJson));
        } catch (e) {
          entry.resolve(resultJson);
        }
      } else {
        var error = new Error(errorMessage || "Gratux API call failed");
        error.code = "runtime_error";
        entry.reject(error);
      }
    },

    emit: function (topic, payloadJson) {
      var payload;
      try {
        payload = payloadJson ? JSON.parse(payloadJson) : undefined;
      } catch (e) {
        payload = payloadJson;
      }
      for (var id in modules) {
        if (!Object.prototype.hasOwnProperty.call(modules, id)) continue;
        dispatchEvent(modules[id], topic, payload);
      }
    },

    dispatchCommand: function (extensionId, command, argsJson, requestId) {
      var ext = findModule(extensionId);
      var args;
      try {
        args = JSON.parse(argsJson || "[]");
      } catch (e) {
        args = [];
      }
      ensureActivated(ext, "onCommand:" + command)
        .then(function (ok) {
          if (!ok || !ext) throw new Error("Extension " + extensionId + " could not be activated");
          var handler = ext.binding.state.commands[command];
          if (typeof handler !== "function") {
            throw new Error("Command '" + command + "' is not registered by " + extensionId);
          }
          return handler.apply(null, Array.isArray(args) ? args : [args]);
        })
        .then(function (value) {
          reportRuntime("runtime.commandResult", {
            requestId: requestId,
            extensionId: extensionId,
            command: command,
            ok: true,
            result: value === undefined ? null : value
          });
        })
        .catch(function (e) {
          reportRuntime("runtime.commandResult", {
            requestId: requestId,
            extensionId: extensionId,
            command: command,
            ok: false,
            error: String(e && e.message ? e.message : e)
          });
        });
    },

    /** Native opened one of the contributed views. */
    resolveView: function (viewId, payloadJson) {
      var payload = {};
      try {
        payload = JSON.parse(payloadJson || "{}");
      } catch (e) {
        payload = {};
      }
      // Activate first and check the provider afterwards. An extension registers its
      // view provider inside activate(), so checking webviewViews synchronously used
      // to skip the very extension that owns the view when activation was still in
      // flight (first open after start-up). Each module is captured in its own
      // closure: a shared `var ext` made every callback target the last module.
      Object.keys(modules).forEach(function (id) {
        var ext = modules[id];
        ensureActivated(ext, "onView:" + viewId)
          .then(function (ok) {
            if (!ok || !ext.internal) return;
            if (!ext.binding.state.webviewViews[viewId]) return;
            ext.internal.resolveWebviewView(viewId, payload);
          })
          .catch(function (e) {
            ext.console.error("view " + viewId + " failed: " + (e && e.message ? e.message : e));
          });
      });
    },

    /** Native -> extension webview message. */
    deliverViewMessage: function (viewId, messageJson) {
      var message;
      try {
        message = JSON.parse(messageJson);
      } catch (e) {
        message = messageJson;
      }
      for (var id in modules) {
        if (!Object.prototype.hasOwnProperty.call(modules, id)) continue;
        var ext = modules[id];
        if (!ext.binding.state.webviewViews[viewId] || !ext.internal) continue;
        ext.internal.deliverViewMessage(viewId, message);
      }
    },

    setViewVisibility: function (viewId, visible) {
      for (var id in modules) {
        if (!Object.prototype.hasOwnProperty.call(modules, id)) continue;
        var ext = modules[id];
        if (!ext.binding.state.webviewViews[viewId] || !ext.internal) continue;
        ext.internal.setViewVisibility(viewId, !!visible);
      }
    },

    requestProvider: function (extensionId, requestId, type, payloadJson) {
      var ext = findModule(extensionId);
      var payload;
      try {
        payload = JSON.parse(payloadJson || "{}");
      } catch (e) {
        payload = {};
      }
      var event = type === "completion" ? "onLanguage:" + (payload.languageId || "") : "onLanguage:" + (payload.languageId || "");
      ensureActivated(ext, event)
        .then(function (ok) {
          if (!ok || !ext) throw new Error("Extension " + extensionId + " could not be activated");
          var registrations = (ext.binding.state.providers[type] || []).slice();
          if (!registrations.length) return [];
          var work = registrations.map(function (registration) {
            return Promise.resolve()
              .then(function () {
                return SDK.invokeProvider(registration, type, payload);
              })
              .catch(function (e) {
                ext.console.error("provider '" + type + "' failed: " + (e && e.stack ? e.stack : e));
                return null;
              });
          });
          return Promise.all(work).then(function (results) {
            return SDK.normaliseProviderResults(type, results);
          });
        })
        .then(function (result) {
          reportRuntime("runtime.providerResult", {
            requestId: requestId,
            extensionId: extensionId,
            type: type,
            ok: true,
            result: result
          });
        })
        .catch(function (e) {
          reportRuntime("runtime.providerResult", {
            requestId: requestId,
            extensionId: extensionId,
            type: type,
            ok: false,
            error: String(e && e.message ? e.message : e)
          });
        });
    }
  };

  globalThis.addEventListener("error", function (event) {
    try {
      NATIVE.crash(String(event.message), event.error && event.error.stack ? String(event.error.stack) : null);
    } catch (e) {
      /* ignore */
    }
  });
  globalThis.addEventListener("unhandledrejection", function (event) {
    try {
      var reason = event.reason;
      // A call made with the token of a module that was just reloaded: harmless, the new module has a new token.
      if (reason && /Unknown extension token/.test(String(reason.message || reason))) {
        if (event.preventDefault) event.preventDefault();
        return;
      }
      NATIVE.crash(
        "Unhandled promise rejection: " + (reason && reason.message ? reason.message : String(reason)),
        reason && reason.stack ? String(reason.stack) : null
      );
    } catch (e) {
      /* ignore */
    }
  });

  // Tell Kotlin the shim is ready; extension loading starts after this.
  NATIVE.ready();
})();
