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
      ".cm-line.gx-line-highlight[data-gx-msg]::after{color:#4ec9b0;}",
      "::highlight(gx-error){text-decoration:underline wavy #f48771;text-decoration-thickness:1.5px;}",
      "::highlight(gx-warning){text-decoration:underline wavy #dcdcaa;text-decoration-thickness:1.5px;}",
      "::highlight(gx-info){text-decoration:underline wavy #9cdcfe;text-decoration-thickness:1.5px;}"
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
    clearHighlights();
  }

  /* Wavy underlines use the CSS Custom Highlight API: Range objects painted by CSS,
   * nothing is inserted into CodeMirror's DOM, so the old "foreign node becomes
   * document text" problem cannot come back. */
  function highlightsSupported() {
    return !!(window.Range && window.CSS && CSS.highlights && typeof Highlight !== "undefined");
  }

  function clearHighlights() {
    if (!highlightsSupported()) return;
    try {
      CSS.highlights.delete("gx-error");
      CSS.highlights.delete("gx-warning");
      CSS.highlights.delete("gx-info");
    } catch (e) { /* ignore */ }
  }

  function squiggleRange(v, doc, d) {
    if (!highlightsSupported()) return null;
    if (typeof d.column !== "number" || d.column < 1) return null;
    try {
      var line = doc.line(d.line);
      var from = line.from + Math.min(d.column - 1, line.length);
      var to = from;
      if (typeof d.endLine === "number" && d.endLine === d.line && typeof d.endColumn === "number") {
        to = line.from + Math.min(Math.max(d.endColumn - 1, 0), line.length);
      }
      if (to <= from) {
        var rest = doc.sliceString(from, line.to);
        var m = /^[\w$]+/.exec(rest);
        to = from + (m ? m[0].length : Math.min(1, rest.length));
      }
      if (to <= from) return null;
      var a = v.domAtPos(from);
      var b = v.domAtPos(to);
      if (!a || !b || !a.node || !b.node) return null;
      var r = new Range();
      r.setStart(a.node, a.offset);
      r.setEnd(b.node, b.offset);
      return r;
    } catch (e) {
      return null;
    }
  }

  function applyHighlights(hl) {
    if (!highlightsSupported()) return;
    try {
      ["error", "warning", "info"].forEach(function (k) {
        if (hl[k].length) CSS.highlights.set("gx-" + k, new Highlight(...hl[k]));
      });
    } catch (e) { /* ignore */ }
  }

  function paint() {
    var v = view();
    if (!v) return;
    ensureStyles();
    clearPaint();
    var doc = v.state.doc;
    var painted = 0;
    var hl = { error: [], warning: [], info: [] };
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
        var rng = squiggleRange(v, doc, d);
        if (rng && hl[style]) hl[style].push(rng);
        painted++;
      }
    }
    applyHighlights(hl);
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

  // ------------------------------------------------ diagnostic details (tap an error)
  // Tapping an underlined word, or the message printed under a line, opens a sheet with the
  // full message, the source/code and docs / AI / copy actions. The sheet lives in
  // document.body, outside CodeMirror's DOM.
  var DIAG_COLORS = { error: "#f48771", warning: "#dcdcaa", info: "#9cdcfe" };
  var DIAG_LABELS = { error: "Error", warning: "Warning", info: "Info" };

  function tsDocs(c) {
    if (!c) return null;
    var n = String(c).replace(/^TS/i, "");
    return /^\d+$/.test(n) ? "https://typescript.tv/errors/#TS" + n : null;
  }
  function rustDocs(c) {
    return /^E\d{4}$/.test(String(c || "")) ? "https://doc.rust-lang.org/error_codes/" + c + ".html" : null;
  }
  // Add a language here: diagnostic "source" (lower case) -> function(code) returning a docs URL.
  var DIAG_DOCS = {
    ts: tsDocs,
    typescript: tsDocs,
    eslint: function (c) { return c ? "https://eslint.org/docs/latest/rules/" + encodeURIComponent(c) : null; },
    rustc: rustDocs,
    "rust-analyzer": rustDocs,
    pyright: function (c) { return c ? "https://microsoft.github.io/pyright/#/configuration?id=" + encodeURIComponent(c) : null; },
    pylance: function (c) { return c ? "https://microsoft.github.io/pyright/#/configuration?id=" + encodeURIComponent(c) : null; }
  };

  function docsFor(d) {
    if (d.href) return { url: d.href, label: "Docs" };
    var fn = DIAG_DOCS[String(d.source || "").toLowerCase()];
    var url = fn ? fn(d.code) : null;
    if (url) return { url: url, label: "Docs" };
    var q = [d.source, d.code, d.message].filter(Boolean).join(" ");
    return { url: "https://duckduckgo.com/?q=" + encodeURIComponent(q), label: "Search" };
  }

  function hasBridge(name) {
    return !!(window.Android && typeof window.Android[name] === "function");
  }
  function mk(tag, cls) {
    var e = document.createElement(tag);
    if (cls) e.className = cls;
    return e;
  }
  function diagButton(label, onClick, primary) {
    var b = mk("button", primary ? "gx-pri" : "");
    b.type = "button";
    b.textContent = label;
    b.addEventListener("click", function (ev) { ev.stopPropagation(); onClick(); });
    return b;
  }

  function ensureDiagStyles() {
    if (document.getElementById("gx-diag-style")) return;
    var st = document.createElement("style");
    st.id = "gx-diag-style";
    st.textContent = [
      "#gx-diag-panel{position:fixed;left:0;right:0;bottom:0;max-height:48%;overflow:auto;z-index:2147483000;",
      "background:#252526;color:#d4d4d4;border-top:2px solid #f48771;box-shadow:0 -4px 16px rgba(0,0,0,.5);",
      "font-family:sans-serif;-webkit-user-select:text;user-select:text;padding:10px 12px 12px;box-sizing:border-box;}",
      "#gx-diag-panel .gx-d{padding:6px 0 10px;border-bottom:1px solid #3c3c3c;}",
      "#gx-diag-panel .gx-d:last-child{border-bottom:0;}",
      "#gx-diag-panel .gx-dh{display:flex;align-items:center;gap:8px;font-size:12px;font-weight:600;margin-bottom:4px;padding-right:34px;}",
      "#gx-diag-panel .gx-dot{width:9px;height:9px;border-radius:50%;flex:none;}",
      "#gx-diag-panel .gx-dsrc{margin-left:auto;font-weight:400;color:#9a9a9a;font-size:11px;}",
      "#gx-diag-panel .gx-dm{font-size:14px;line-height:1.45;white-space:pre-wrap;word-break:break-word;}",
      "#gx-diag-panel .gx-dl{font-size:11px;color:#9a9a9a;margin-top:2px;}",
      "#gx-diag-panel .gx-db{display:flex;gap:8px;margin-top:8px;flex-wrap:wrap;}",
      "#gx-diag-panel .gx-db button{background:#37373d;color:#d4d4d4;border:1px solid #4a4a4f;border-radius:6px;padding:8px 12px;font-size:13px;}",
      "#gx-diag-panel .gx-db button.gx-pri{background:#0e639c;border-color:#0e639c;color:#fff;}",
      "#gx-diag-close{position:absolute;top:4px;right:6px;background:transparent;border:0;color:#bbb;font-size:22px;padding:4px 10px;}"
    ].join("\n");
    document.head.appendChild(st);
  }

  function hideDiagPanel() {
    var p = document.getElementById("gx-diag-panel");
    if (p && p.parentNode) p.parentNode.removeChild(p);
  }

  function plainDiag(d) {
    var tag = [d.source, d.code].filter(Boolean).join(" ");
    return (tag ? "[" + tag + "] " : "") + (d.message || "") + " (line " + d.line + (d.column ? ":" + d.column : "") + ")";
  }

  function explainPrompt(v, d) {
    var doc = v.state.doc;
    var n = Math.min(Math.max(d.line, 1), doc.lines);
    var from = Math.max(1, n - 3);
    var to = Math.min(doc.lines, n + 3);
    var ctx = [];
    for (var i = from; i <= to; i++) ctx.push((i === n ? "> " : "  ") + i + ": " + doc.line(i).text);
    var path = String(window.__gxPath || "").replace(/^file:\/\//, "");
    var ext = (path.split(".").pop() || "").toLowerCase();
    var tag = [d.source, d.code].filter(Boolean).join(" ");
    return "Explain this " + (ext ? ext + " " : "") + "error in simple words and show how to fix it.\n\n" +
      "File: " + path + "\nLine " + d.line + (d.column ? ", column " + d.column : "") + "\n" +
      "Error" + (tag ? " (" + tag + ")" : "") + ": " + (d.message || "") +
      "\n\nCode (the line with the error is marked with >):\n```\n" + ctx.join("\n") + "\n```";
  }

  function buildDiag(v, d) {
    var box = mk("div", "gx-d");
    var head = mk("div", "gx-dh");
    var dot = mk("span", "gx-dot");
    dot.style.background = DIAG_COLORS[d.style] || DIAG_COLORS.error;
    head.appendChild(dot);
    head.appendChild(document.createTextNode(DIAG_LABELS[d.style] || "Error"));
    var meta = [d.source, d.code].filter(Boolean).join(" \u00b7 ");
    if (meta) {
      var s = mk("span", "gx-dsrc");
      s.textContent = meta;
      head.appendChild(s);
    }
    box.appendChild(head);
    var msg = mk("div", "gx-dm");
    msg.textContent = d.message || "";
    box.appendChild(msg);
    var loc = mk("div", "gx-dl");
    loc.textContent = "Line " + d.line + (d.column ? ", column " + d.column : "");
    box.appendChild(loc);

    var row = mk("div", "gx-db");
    var docs = docsFor(d);
    row.appendChild(diagButton(docs.label, function () {
      if (hasBridge("openUrl")) window.Android.openUrl(docs.url);
      else window.open(docs.url, "_blank");
    }));
    if (hasBridge("explainDiagnostic")) {
      row.appendChild(diagButton("Explain with AI", function () {
        hideDiagPanel();
        window.Android.explainDiagnostic(explainPrompt(v, d));
      }, true));
    }
    row.appendChild(diagButton("Copy", function () {
      var text = plainDiag(d);
      if (hasBridge("copyText")) window.Android.copyText(text);
      else if (navigator.clipboard) navigator.clipboard.writeText(text);
    }));
    box.appendChild(row);
    return box;
  }

  function showDiagPanel(v, list) {
    ensureDiagStyles();
    hideDiagPanel();
    var panel = mk("div");
    panel.id = "gx-diag-panel";
    panel.style.borderTopColor = DIAG_COLORS[list[0].style] || DIAG_COLORS.error;
    var close = mk("button");
    close.id = "gx-diag-close";
    close.type = "button";
    close.textContent = "\u00d7";
    close.addEventListener("click", function (ev) { ev.stopPropagation(); hideDiagPanel(); });
    panel.appendChild(close);
    list.forEach(function (d) { panel.appendChild(buildDiag(v, d)); });
    document.body.appendChild(panel);
  }

  function allDiagnostics() {
    var out = [];
    for (var owner in decorations) {
      if (!Object.prototype.hasOwnProperty.call(decorations, owner)) continue;
      if (owner.indexOf("diagnostics-") !== 0) continue;
      var list = decorations[owner] || [];
      for (var i = 0; i < list.length; i++) {
        var d = list[i];
        if (!d || typeof d.line !== "number") continue;
        out.push({
          line: d.line, column: d.column, endLine: d.endLine, endColumn: d.endColumn,
          style: d.style === "warning" || d.style === "info" ? d.style : "error",
          message: d.message, code: d.code, source: d.source, href: d.href
        });
      }
    }
    var rank = { error: 0, warning: 1, info: 2 };
    out.sort(function (a, b) { return rank[a.style] - rank[b.style] || a.line - b.line; });
    return out;
  }

  function diagOffsets(doc, d) {
    if (d.line < 1 || d.line > doc.lines) return null;
    var line = doc.line(d.line);
    if (typeof d.column !== "number" || d.column < 1) return { from: line.from, to: line.to, wholeLine: true };
    var from = line.from + Math.min(d.column - 1, line.length);
    var to = from;
    if (typeof d.endLine === "number" && d.endLine === d.line && typeof d.endColumn === "number") {
      to = line.from + Math.min(Math.max(d.endColumn - 1, 0), line.length);
    }
    if (to <= from) {
      var m = /^[\w$]+/.exec(doc.sliceString(from, line.to));
      to = from + (m ? m[0].length : 1);
    }
    return { from: from, to: to, wholeLine: false };
  }

  document.addEventListener("click", function (e) {
    var t = e.target;
    if (!t || !t.closest) return;
    if (t.closest("#gx-diag-panel")) return;
    var v = view();
    if (!v || !t.closest("#editor")) return;
    var all = allDiagnostics();
    if (!all.length) { hideDiagPanel(); return; }
    var doc = v.state.doc;
    var pos = null;
    try { pos = v.posAtCoords({ x: e.clientX, y: e.clientY }); } catch (err) { pos = null; }
    if (pos == null) { hideDiagPanel(); return; }
    var lineNo = doc.lineAt(pos).number;

    // The message printed below a line is a ::after block of the line element.
    var messageTap = false;
    var lineEl = t.closest(".cm-line");
    if (lineEl && lineEl.hasAttribute("data-gx-msg")) {
      try {
        var r = lineEl.getBoundingClientRect();
        var afterH = parseFloat(getComputedStyle(lineEl, "::after").height) || 14;
        messageTap = e.clientY > r.bottom - afterH - 1;
        if (messageTap) lineNo = doc.lineAt(v.posAtDOM(lineEl)).number;
      } catch (err) { /* keep the position based result */ }
    }

    var hits = all.filter(function (d) {
      if (messageTap) return d.line === lineNo;
      var o = diagOffsets(doc, d);
      if (!o) return false;
      if (o.wholeLine) return d.line === lineNo;
      return pos >= o.from - 1 && pos <= o.to + 1;
    });
    if (!hits.length) { hideDiagPanel(); return; }
    showDiagPanel(v, hits);
  }, true);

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
