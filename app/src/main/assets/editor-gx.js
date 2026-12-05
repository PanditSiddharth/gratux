/*
 * Gratux editor host API.
 *
 * editor.bundle.js is a compiled CodeMirror 6 bundle. It exposes only
 * `loadContent()` / `applyTheme()` / `lspResult()` to the page. For the native
 * side (and therefore for the extension platform) we need a stable, small API
 * on top of the real CodeMirror view:
 *
 *   - read the document, selections and cursor position
 *   - apply edits / insert text / move the selection
 *   - scroll to a line
 *   - paint line decorations (extension highlights and diagnostics)
 *   - a programmatic find/replace (the bundle has no search panel)
 *
 * `editor.bundle.js` is patched at build time with one exported accessor:
 *
 *   window.__gxCM = { view: () => <EditorView> }
 *
 * Everything below uses public CodeMirror APIs (state.doc, dispatch, domAtPos,
 * lineBlockAt, scrollDOM), so it keeps working if the bundle is rebuilt from
 * the original sources with the same accessor added.
 */
(function () {
  "use strict";

  function view() {
    return (window.__gxCM && window.__gxCM.view && window.__gxCM.view()) || null;
  }

  function lineCol(v, pos) {
    var doc = v.state.doc;
    var p = Math.max(0, Math.min(pos, doc.length));
    var line = doc.lineAt(p);
    return { line: line.number, column: p - line.from + 1, offset: p };
  }

  function selectionSnapshot(v) {
    var sel = v.state.selection;
    var out = [];
    for (var i = 0; i < sel.ranges.length; i++) {
      var r = sel.ranges[i];
      var a = lineCol(v, r.anchor);
      var h = lineCol(v, r.head);
      out.push({
        anchor: r.anchor,
        head: r.head,
        start: Math.min(r.anchor, r.head),
        end: Math.max(r.anchor, r.head),
        anchorLine: a.line,
        anchorColumn: a.column,
        headLine: h.line,
        headColumn: h.column
      });
    }
    return out;
  }

  // ---------------------------------------------------------------- selection

  var lastSelectionJson = "";
  var selectionFrame = 0;

  function publishSelection() {
    var v = view();
    if (!v) return;
    var state = {
      selections: selectionSnapshot(v),
      lineCount: v.state.doc.lines,
      length: v.state.doc.length
    };
    var json = JSON.stringify(state);
    if (json === lastSelectionJson) return;
    lastSelectionJson = json;
    if (window.Android && typeof window.Android.onSelectionChanged === "function") {
      try {
        window.Android.onSelectionChanged(json);
      } catch (e) {
        /* the bridge may be gone while the WebView is being destroyed */
      }
    }
  }

  function scheduleSelection() {
    if (selectionFrame) return;
    selectionFrame = requestAnimationFrame(function () {
      selectionFrame = 0;
      publishSelection();
    });
  }

  document.addEventListener("selectionchange", scheduleSelection, true);
  document.addEventListener("keyup", scheduleSelection, true);
  document.addEventListener("mouseup", scheduleSelection, true);

  // ------------------------------------------------------------- decorations

  /*
   * Decorations are painted on the CodeMirror line DOM instead of being inserted
   * as CodeMirror Decoration ranges: the bundle does not export the Decoration
   * class.
   *
   * IMPORTANT: never add DOM nodes (spans, text nodes) inside `.cm-line`.
   * CodeMirror observes its content DOM and treats foreign nodes as user typing,
   * which copied diagnostic messages into the document in a feedback loop
   * (message inserted -> text changed -> new diagnostic -> inserted again).
   * Only CSS classes and a `data-gx-msg` attribute are used here; the message is
   * rendered by a `::after` pseudo-element, which is not part of the DOM tree and
   * can never become document text.
   * Lines outside the rendered viewport are applied when they scroll in.
   */
  var decorations = {}; // owner (extension id) -> [{line, style, message}]
  var viewportSignature = "";
  var decoTimer = 0;

  function ensureStyles() {
    if (document.getElementById("gx-deco-style")) return;
    var style = document.createElement("style");
    style.id = "gx-deco-style";
    style.textContent = [
      ".cm-line.gx-line-error{background:rgba(244,135,113,0.14)!important;box-shadow:inset 2px 0 0 #f48771;}",
      ".cm-line.gx-line-warning{background:rgba(220,220,170,0.13)!important;box-shadow:inset 2px 0 0 #dcdcaa;}",
      ".cm-line.gx-line-info{background:rgba(156,220,254,0.12)!important;box-shadow:inset 2px 0 0 #9cdcfe;}",
      ".cm-line.gx-line-highlight{background:rgba(78,201,176,0.16)!important;box-shadow:inset 2px 0 0 #4ec9b0;}",
      ".cm-line[data-gx-msg]::after{content:attr(data-gx-msg);display:block;font-size:11px;line-height:14px;" +
        "opacity:.85;padding-left:6px;pointer-events:none;user-select:none;-webkit-user-select:none;" +
        "white-space:normal;font-family:sans-serif;font-style:normal;}",
      ".cm-line.gx-line-error[data-gx-msg]::after{color:#f48771;}",
      ".cm-line.gx-line-warning[data-gx-msg]::after{color:#dcdcaa;}",
      ".cm-line.gx-line-info[data-gx-msg]::after{color:#9cdcfe;}",
      ".cm-line.gx-line-highlight[data-gx-msg]::after{color:#4ec9b0;}"
    ].join("\n");
    document.head.appendChild(style);
  }

  function clearPaint() {
    var lines = document.querySelectorAll("#editor .cm-line");
    for (var i = 0; i < lines.length; i++) {
      var el = lines[i];
      el.classList.remove("gx-line-error", "gx-line-warning", "gx-line-info", "gx-line-highlight");
      el.removeAttribute("data-gx-msg");
    }
  }

  function paint() {
    var v = view();
    if (!v) return;
    ensureStyles();
    clearPaint();
    var doc = v.state.doc;
    var painted = 0;
    for (var owner in decorations) {
      if (!Object.prototype.hasOwnProperty.call(decorations, owner)) continue;
      var list = decorations[owner] || [];
      for (var i = 0; i < list.length; i++) {
        var d = list[i];
        if (!d || typeof d.line !== "number") continue;
        if (d.line < 1 || d.line > doc.lines) continue;
        var from = doc.line(d.line).from;
        var block = v.lineBlockAt(from);
        // lineBlockAt() clamps to the nearest rendered block: skip lines that
        // are not actually in the viewport instead of painting the wrong line.
        if (!block || block.from !== from) continue;
        var node = null;
        try {
          var at = v.domAtPos(from);
          node = at && at.node ? (at.node.nodeType === 1 ? at.node : at.node.parentElement) : null;
        } catch (e) {
          node = null;
        }
        if (!node) continue;
        var lineEl = node.closest ? node.closest(".cm-line") : null;
        if (!lineEl) continue;
        var style = d.style === "warning" || d.style === "info" || d.style === "highlight" ? d.style : "error";
        lineEl.classList.add("gx-line-" + style);
        if (d.message && !lineEl.hasAttribute("data-gx-msg")) {
          // First message wins; keep it short so a wrapped line stays readable.
          var message = String(d.message).replace(/\s+/g, " ").slice(0, 200);
          lineEl.setAttribute("data-gx-msg", message);
        }
        painted++;
      }
    }
    return painted;
  }

  function currentViewportSignature() {
    var v = view();
    if (!v) return "";
    var doc = v.state.doc;
    var top = v.lineBlockAt(0);
    var scroller = v.scrollDOM;
    var first = doc.lineAt(Math.min(doc.length, Math.max(0, scroller.scrollTop))).number;
    return first + ":" + doc.length + ":" + (top ? top.height : 0) + ":" + Math.round(scroller.scrollTop);
  }

  function schedulePaint(force) {
    if (decoTimer && !force) return;
    decoTimer = setTimeout(function () {
      decoTimer = 0;
      var sig = currentViewportSignature();
      if (!force && sig === viewportSignature) return;
      viewportSignature = sig;
      paint();
    }, force ? 0 : 120);
  }

  var scroller = null;
  function attachScrollListener() {
    var v = view();
    if (!v || scroller === v.scrollDOM) return;
    scroller = v.scrollDOM;
    scroller.addEventListener("scroll", function () { schedulePaint(false); }, { passive: true });
  }

  function hasDecorations() {
    for (var owner in decorations) {
      if (Object.prototype.hasOwnProperty.call(decorations, owner) && decorations[owner].length) return true;
    }
    return false;
  }

  setInterval(function () {
    if (!hasDecorations()) return;
    attachScrollListener();
    schedulePaint(false);
  }, 400);

  // -------------------------------------------------------------- public API

  window.GxEditor = {
    isReady: function () {
      return !!view();
    },

    /** {text, lineCount, selections:[...], path} */
    getState: function () {
      var v = view();
      if (!v) return { text: "", lineCount: 1, selections: [], path: window.__gxPath || "" };
      return {
        text: v.state.doc.toString(),
        lineCount: v.state.doc.lines,
        selections: selectionSnapshot(v),
        path: window.__gxPath || ""
      };
    },

    getSelectionText: function () {
      var v = view();
      if (!v) return "";
      var out = [];
      var ranges = v.state.selection.ranges;
      for (var i = 0; i < ranges.length; i++) {
        out.push(v.state.sliceDoc(ranges[i].from, ranges[i].to));
      }
      return out.join("\n");
    },

    insertText: function (text) {
      var v = view();
      if (!v) return false;
      v.dispatch(v.state.replaceSelection(String(text == null ? "" : text)));
      v.focus();
      scheduleSelection();
      return true;
    },

    selectAll: function () {
      var v = view();
      if (!v) return false;
      v.dispatch({ selection: { anchor: 0, head: v.state.doc.length } });
      v.focus();
      scheduleSelection();
      return true;
    },

    replaceRange: function (from, to, text) {
      var v = view();
      if (!v) return false;
      var len = v.state.doc.length;
      var a = Math.max(0, Math.min(Number(from) | 0, len));
      var b = Math.max(a, Math.min(Number(to) | 0, len));
      v.dispatch({ changes: { from: a, to: b, insert: String(text == null ? "" : text) } });
      scheduleSelection();
      return true;
    },

    /** offsets are absolute document offsets; anchor === head is a caret. */
    setSelection: function (anchor, head) {
      var v = view();
      if (!v) return false;
      var len = v.state.doc.length;
      var a = Math.max(0, Math.min(Number(anchor) | 0, len));
      var h = head === undefined || head === null ? a : Math.max(0, Math.min(Number(head) | 0, len));
      v.dispatch({ selection: { anchor: a, head: h }, scrollIntoView: true });
      v.focus();
      scheduleSelection();
      return true;
    },

    setSelections: function (json) {
      var v = view();
      if (!v) return false;
      var list;
      try {
        list = JSON.parse(json || "[]");
      } catch (e) {
        return false;
      }
      if (!list.length) return false;
      // Only the primary range can be applied without importing EditorSelection;
      // additional cursors are read-only for extensions (documented limitation).
      return window.GxEditor.setSelection(list[0].anchor, list[0].head);
    },

    revealLine: function (line, column) {
      var v = view();
      if (!v) return false;
      var doc = v.state.doc;
      var n = Math.max(1, Math.min(Number(line) | 0 || 1, doc.lines));
      var l = doc.line(n);
      var pos = l.from + Math.max(0, Math.min((Number(column) | 0 || 1) - 1, l.length));
      var block = v.lineBlockAt(l.from);
      if (block) v.scrollDOM.scrollTop = Math.max(0, block.top - 60);
      v.dispatch({ selection: { anchor: pos, head: pos } });
      v.focus();
      scheduleSelection();
      return true;
    },

    /** decorationsJson: [{line, style: "error"|"warning"|"info"|"highlight", message?}] */
    setDecorations: function (owner, decorationsJson) {
      var list;
      try {
        list = JSON.parse(decorationsJson || "[]");
      } catch (e) {
        return false;
      }
      if (!Array.isArray(list)) list = [];
      decorations[String(owner)] = list;
      viewportSignature = "";
      schedulePaint(true);
      return true;
    },

    clearDecorations: function (owner) {
      if (owner === undefined || owner === null) {
        decorations = {};
      } else {
        delete decorations[String(owner)];
      }
      viewportSignature = "";
      schedulePaint(true);
      return true;
    },

    /** Programmatic search. Returns [{start,end,line,column}] (max `limit`). */
    find: function (query, optionsJson) {
      var v = view();
      if (!v || !query) return [];
      var opts = {};
      try {
        opts = JSON.parse(optionsJson || "{}");
      } catch (e) {
        opts = {};
      }
      var text = v.state.doc.toString();
      var needle = String(query);
      var haystack = opts.caseSensitive ? text : text.toLowerCase();
      var match = opts.caseSensitive ? needle : needle.toLowerCase();
      var out = [];
      var limit = Math.max(1, Math.min(Number(opts.limit) | 0 || 500, 5000));
      var from = 0;
      while (out.length < limit) {
        var idx = haystack.indexOf(match, from);
        if (idx < 0) break;
        var lc = lineCol(v, idx);
        out.push({ start: idx, end: idx + needle.length, line: lc.line, column: lc.column });
        from = idx + Math.max(1, needle.length);
      }
      return out;
    },

    /** Replaces every match; returns the number of replacements. */
    replaceAll: function (query, replacement, optionsJson) {
      var v = view();
      if (!v || !query) return 0;
      var matches = window.GxEditor.find(query, optionsJson);
      if (!matches.length) return 0;
      // Apply back to front so earlier offsets stay valid.
      var changes = [];
      for (var i = matches.length - 1; i >= 0; i--) {
        changes.push({ from: matches[i].start, to: matches[i].end, insert: String(replacement == null ? "" : replacement) });
      }
      v.dispatch({ changes: changes });
      scheduleSelection();
      return changes.length;
    },

    setFilePath: function (path) {
      window.__gxPath = String(path || "");
    }
  };

  // CodeMirror can replace the view (language change) without firing a DOM
  // selectionchange; poll once after load and when the document is pushed.
  var poll = setInterval(function () {
    if (!view()) return;
    clearInterval(poll);
    publishSelection();
    schedulePaint(true);
  }, 250);
})();
