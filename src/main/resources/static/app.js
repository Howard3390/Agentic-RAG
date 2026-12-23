(function () {
  "use strict";

  const STAGE_LABELS = {
    dense: "Dense Retrieval",
    linear: "LinearRAG",
    light: "LightRAG local"
  };
  const NODE_LABELS = {
    retrieve: "检索",
    judge: "Judge 判断",
    compress: "保留证据",
    answer: "回答"
  };
  const STATUS_LABELS = {
    answered: "已回答（证据充分）",
    insufficient: "证据不足，已拒答",
    retrieved: "仅检索（retrieveOnly）",
    error: "请求失败"
  };

  const els = {
    form: document.getElementById("ask-form"),
    query: document.getElementById("query"),
    dataset: document.getElementById("dataset"),
    maxStage: document.getElementById("maxStage"),
    retrieveOnly: document.getElementById("retrieveOnly"),
    submitBtn: document.getElementById("submit-btn"),
    modeBadge: document.getElementById("mode-badge"),
    demoBanner: document.getElementById("demo-banner"),
    statusPanel: document.getElementById("status-panel"),
    statusText: document.getElementById("status-text"),
    statusElapsed: document.getElementById("status-elapsed"),
    errorPanel: document.getElementById("error-panel"),
    errorTitle: document.getElementById("error-title"),
    errorMessage: document.getElementById("error-message"),
    errorMeta: document.getElementById("error-meta"),
    resultPanel: document.getElementById("result-panel"),
    statusBadge: document.getElementById("status-badge"),
    resultMeta: document.getElementById("result-meta"),
    answerBox: document.getElementById("answer-box"),
    missingBox: document.getElementById("missing-box"),
    missingList: document.getElementById("missing-list"),
    sourceIdsBox: document.getElementById("source-ids-box"),
    sourceIdsList: document.getElementById("source-ids-list"),
    sourcesList: document.getElementById("sources-list"),
    traceBody: document.getElementById("trace-body")
  };

  let requestSeq = 0;
  let activeController = null;
  let elapsedTimer = null;
  let requestStartedAt = 0;

  function stageLabel(stage) {
    return STAGE_LABELS[stage] || stage || "—";
  }

  function nodeLabel(node) {
    return NODE_LABELS[node] || node || "—";
  }

  function clearChildren(element) {
    while (element.firstChild) {
      element.removeChild(element.firstChild);
    }
  }

  function addMeta(dl, label, value) {
    const wrapper = document.createElement("div");
    const dt = document.createElement("dt");
    dt.textContent = label;
    const dd = document.createElement("dd");
    dd.textContent = value === null || value === undefined || value === "" ? "—" : String(value);
    wrapper.appendChild(dt);
    wrapper.appendChild(dd);
    dl.appendChild(wrapper);
  }

  function setModeBadge(mode) {
    els.modeBadge.classList.remove("hidden", "demo", "live");
    if (mode === "demo") {
      els.modeBadge.textContent = "当前：模拟数据（demo）";
      els.modeBadge.classList.add("demo");
      els.demoBanner.classList.remove("hidden");
    } else if (mode === "live") {
      els.modeBadge.textContent = "当前：真实模型与 MCP（live）";
      els.modeBadge.classList.add("live");
      els.demoBanner.classList.add("hidden");
    } else {
      els.modeBadge.textContent = "等待请求";
      els.demoBanner.classList.add("hidden");
    }
  }

  function stopElapsedTimer() {
    if (elapsedTimer !== null) {
      clearInterval(elapsedTimer);
      elapsedTimer = null;
    }
  }

  function startLoading(seq, payload) {
    els.statusPanel.classList.remove("hidden");
    els.errorPanel.classList.add("hidden");
    els.statusText.textContent = "正在检索证据并判定…";
    requestStartedAt = Date.now();
    els.statusElapsed.textContent = "0.0 秒";
    stopElapsedTimer();
    elapsedTimer = setInterval(function () {
      if (seq !== requestSeq) {
        return;
      }
      const seconds = ((Date.now() - requestStartedAt) / 1000).toFixed(1);
      const maxStage = payload.maxStage;
      const liveHint = (payload._modeHint === "live")
        ? "（live 模式三阶段最长可能需要数分钟，超时会明确提示）"
        : "";
      els.statusElapsed.textContent = seconds + " 秒" + liveHint;
    }, 200);
  }

  function renderError(data, httpStatus) {
    els.errorTitle.textContent =
      "请求失败（HTTP " + httpStatus + "）" +
      (data.errorCode ? " · " + data.errorCode : "");
    const baseMessage = data.errorMessage || "请求未能完成";
    const missing = Array.isArray(data.missingInfo) ? data.missingInfo : [];
    els.errorMessage.textContent = missing.length > 0 && baseMessage.indexOf(missing[0]) < 0
      ? baseMessage + "（缺项：" + missing.join("；") + "）"
      : baseMessage;

    clearChildren(els.errorMeta);
    addMeta(els.errorMeta, "requestId", data.requestId);
    addMeta(els.errorMeta, "模式", data.mode);
    addMeta(els.errorMeta, "出错阶段", data.failedStage ? stageLabel(data.failedStage) : null);
    addMeta(els.errorMeta, "当前阶段", data.currentStage ? stageLabel(data.currentStage) : null);
    addMeta(els.errorMeta, "总耗时", data.elapsedMs !== undefined ? data.elapsedMs + " ms" : null);
    els.errorPanel.classList.remove("hidden");

    if (Array.isArray(data.stageHistory) && data.stageHistory.length > 0) {
      els.resultPanel.classList.remove("hidden");
      els.statusBadge.textContent = STATUS_LABELS.error;
      els.statusBadge.className = "status-badge error";
      clearChildren(els.resultMeta);
      addMeta(els.resultMeta, "requestId", data.requestId);
      addMeta(els.resultMeta, "模式", data.mode);
      addMeta(els.resultMeta, "状态", "失败（" + (data.errorCode || "ERROR") + "）");
      addMeta(els.resultMeta, "出错阶段", data.failedStage ? stageLabel(data.failedStage) : null);
      addMeta(els.resultMeta, "总耗时", data.elapsedMs + " ms");
      els.answerBox.textContent = "本次请求未生成经过引用校验的回答。";
      els.missingBox.classList.add("hidden");
      els.sourceIdsBox.classList.add("hidden");
      clearChildren(els.sourcesList);
      const note = document.createElement("p");
      note.className = "empty-note";
      note.textContent = "没有可展示的已验证回答与引用；请查看错误原因与执行轨迹。";
      els.sourcesList.appendChild(note);
      renderTrace(data.stageHistory || []);
    } else {
      els.resultPanel.classList.add("hidden");
    }
  }

  function renderTrace(history) {
    clearChildren(els.traceBody);
    history.forEach(function (event) {
      const tr = document.createElement("tr");
      const hasError = Boolean(event.errorCode || event.message);
      if (hasError) {
        tr.classList.add("has-error");
      }

      const stageTd = document.createElement("td");
      stageTd.textContent = stageLabel(event.stage);
      tr.appendChild(stageTd);

      const nodeTd = document.createElement("td");
      nodeTd.textContent = nodeLabel(event.node) + (event.tool ? " · " + event.tool : "");
      tr.appendChild(nodeTd);

      const elapsedTd = document.createElement("td");
      elapsedTd.textContent = event.elapsedMs !== undefined ? event.elapsedMs + " ms" : "—";
      tr.appendChild(elapsedTd);

      const countTd = document.createElement("td");
      if (event.evidenceCount !== undefined && event.evidenceCount !== null) {
        countTd.textContent = event.evidenceCount + " 条证据";
      } else if (event.keptCount !== undefined && event.keptCount !== null) {
        countTd.textContent = "保留 " + event.keptCount + " 条";
      } else {
        countTd.textContent = "—";
      }
      tr.appendChild(countTd);

      const summaryTd = document.createElement("td");
      if (event.node === "judge") {
        const verdict = document.createElement("div");
        verdict.className = "verdict " + (event.sufficient ? "ok" : "insufficient");
        verdict.textContent = event.sufficient ? "证据充分" : "证据不足";
        summaryTd.appendChild(verdict);
        if (event.skipped) {
          const skipped = document.createElement("div");
          skipped.className = "trace-skipped";
          skipped.textContent = "已跳过模型调用";
          summaryTd.appendChild(skipped);
        }
        if (event.reason) {
          const reason = document.createElement("div");
          reason.textContent = "理由：" + event.reason;
          summaryTd.appendChild(reason);
        }
        if (Array.isArray(event.missingInfo) && event.missingInfo.length > 0) {
          const missing = document.createElement("div");
          missing.textContent = "缺少：" + event.missingInfo.join("；");
          summaryTd.appendChild(missing);
        }
      }
      if (event.errorCode || event.message) {
        const error = document.createElement("div");
        error.className = "trace-error";
        error.textContent = "错误：" + (event.errorCode || "ERROR") + (event.message ? " · " + event.message : "");
        summaryTd.appendChild(error);
      }
      if (!summaryTd.firstChild) {
        summaryTd.textContent = event.node === "answer" ? "完成" : "—";
      }
      tr.appendChild(summaryTd);
      els.traceBody.appendChild(tr);
    });
  }

  function renderAnswerWithCitations(answerText, sourceNumbers) {
    clearChildren(els.answerBox);
    if (answerText === null || answerText === undefined || answerText === "") {
      const empty = document.createElement("span");
      empty.className = "empty-note";
      empty.textContent = "本次请求没有生成回答文本。";
      els.answerBox.appendChild(empty);
      return;
    }
    const text = String(answerText);
    const regex = /\[(\d+)\]/g;
    let lastIndex = 0;
    let match;
    while ((match = regex.exec(text)) !== null) {
      if (match.index > lastIndex) {
        els.answerBox.appendChild(document.createTextNode(text.slice(lastIndex, match.index)));
      }
      const number = match[1];
      const button = document.createElement("button");
      button.type = "button";
      button.textContent = "[" + number + "]";
      button.className = "citation-link";
      if (sourceNumbers.has(Number(number))) {
        button.title = "定位到证据 [" + number + "]";
        button.addEventListener("click", function () {
          locateSource(number);
        });
      } else {
        button.classList.add("missing");
        button.disabled = true;
        button.title = "没有对应的证据卡片";
      }
      els.answerBox.appendChild(button);
      lastIndex = regex.lastIndex;
    }
    if (lastIndex < text.length) {
      els.answerBox.appendChild(document.createTextNode(text.slice(lastIndex)));
    }
  }

  function locateSource(number) {
    const target = document.getElementById("source-" + number);
    if (!target) {
      return;
    }
    target.scrollIntoView({ behavior: "smooth", block: "center" });
    target.classList.add("highlight");
    window.setTimeout(function () {
      target.classList.remove("highlight");
    }, 1800);
  }

  function renderSources(sources) {
    clearChildren(els.sourcesList);
    if (!Array.isArray(sources) || sources.length === 0) {
      const note = document.createElement("p");
      note.className = "empty-note";
      note.textContent = "本次结果没有可展示的证据摘录。";
      els.sourcesList.appendChild(note);
      return;
    }
    sources.forEach(function (source) {
      const card = document.createElement("article");
      card.className = "source-card";
      card.id = "source-" + source.number;

      const head = document.createElement("div");
      head.className = "source-head";

      const num = document.createElement("span");
      num.className = "source-number";
      num.textContent = "[" + source.number + "]";
      head.appendChild(num);

      const stage = document.createElement("span");
      stage.className = "source-stage";
      stage.textContent = stageLabel(source.stage);
      head.appendChild(stage);

      const sourceId = document.createElement("span");
      sourceId.textContent = "sourceId=" + source.sourceId;
      head.appendChild(sourceId);

      const ref = document.createElement("span");
      ref.className = "source-ref";
      ref.textContent = "来源：" + source.sourceRef;
      head.appendChild(ref);

      const excerpt = document.createElement("pre");
      excerpt.className = "source-excerpt";
      excerpt.textContent = source.excerpt || "";

      card.appendChild(head);
      card.appendChild(excerpt);
      els.sourcesList.appendChild(card);
    });
  }

  function renderResult(data) {
    els.errorPanel.classList.add("hidden");
    els.resultPanel.classList.remove("hidden");
    setModeBadge(data.mode);

    const status = data.status || "error";
    els.statusBadge.textContent = STATUS_LABELS[status] || status;
    els.statusBadge.className = "status-badge " + status;

    clearChildren(els.resultMeta);
    addMeta(els.resultMeta, "requestId", data.requestId);
    addMeta(els.resultMeta, "模式", data.mode === "demo" ? "demo（模拟数据）" : data.mode);
    addMeta(els.resultMeta, "数据集", data.dataset);
    addMeta(els.resultMeta, "阶段上限", stageLabel(data.maxStage));
    addMeta(els.resultMeta, "停止阶段", stageLabel(data.currentStage));
    addMeta(els.resultMeta, "总耗时", data.elapsedMs + " ms");

    const sources = Array.isArray(data.sources) ? data.sources : [];
    const sourceNumbers = new Set(sources.map(function (item) { return Number(item.number); }));
    renderAnswerWithCitations(data.answer, sourceNumbers);

    const missing = Array.isArray(data.missingInfo) ? data.missingInfo : [];
    clearChildren(els.missingList);
    if (status === "insufficient" && missing.length > 0) {
      missing.forEach(function (item) {
        const li = document.createElement("li");
        li.textContent = item;
        els.missingList.appendChild(li);
      });
      els.missingBox.classList.remove("hidden");
    } else {
      els.missingBox.classList.add("hidden");
    }

    const sourceIds = Array.isArray(data.answerSourceIds) ? data.answerSourceIds : [];
    clearChildren(els.sourceIdsList);
    if (sourceIds.length > 0) {
      sourceIds.forEach(function (id) {
        const li = document.createElement("li");
        const code = document.createElement("code");
        code.textContent = id;
        li.appendChild(code);
        els.sourceIdsList.appendChild(li);
      });
      els.sourceIdsBox.classList.remove("hidden");
    } else {
      els.sourceIdsBox.classList.add("hidden");
    }

    renderSources(sources);
    renderTrace(Array.isArray(data.stageHistory) ? data.stageHistory : []);
  }

  async function ask(event) {
    if (event) {
      event.preventDefault();
    }
    const query = els.query.value.trim();
    if (!query) {
      els.errorPanel.classList.remove("hidden");
      els.errorTitle.textContent = "请输入问题";
      els.errorMessage.textContent = "query 不能为空。";
      clearChildren(els.errorMeta);
      return;
    }
    const payload = {
      query: query,
      dataset: els.dataset.value,
      maxStage: els.maxStage.value,
      retrieveOnly: els.retrieveOnly.checked
    };

    if (activeController) {
      activeController.abort();
    }
    const controller = new AbortController();
    activeController = controller;
    const seq = ++requestSeq;
    startLoading(seq, payload);

    try {
      const response = await fetch("/api/rag/ask", {
        method: "POST",
        headers: { "Content-Type": "application/json; charset=utf-8" },
        body: JSON.stringify(payload),
        signal: controller.signal
      });
      let data = null;
      try {
        data = await response.json();
      } catch (parseError) {
        data = null;
      }
      if (seq !== requestSeq) {
        return; // A newer request superseded this one; never overwrite newer results.
      }
      stopElapsedTimer();
      els.statusPanel.classList.add("hidden");
      if (!data) {
        renderError({
          errorCode: "INVALID_RESPONSE",
          errorMessage: "服务器返回了无法解析的响应（HTTP " + response.status + "）"
        }, response.status);
        return;
      }
      if (!response.ok || data.status === "error") {
        renderError(data, response.status);
        return;
      }
      renderResult(data);
    } catch (error) {
      if (seq !== requestSeq) {
        return;
      }
      if (error && error.name === "AbortError") {
        return;
      }
      stopElapsedTimer();
      els.statusPanel.classList.add("hidden");
      renderError({
        errorCode: "NETWORK_ERROR",
        errorMessage: "无法连接本地服务或请求被中断：" + (error && error.message ? error.message : "未知错误")
      }, 0);
    } finally {
      if (seq === requestSeq) {
        stopElapsedTimer();
        els.statusPanel.classList.add("hidden");
        activeController = null;
      }
    }
  }

  els.form.addEventListener("submit", ask);
  document.querySelectorAll(".sample-btn").forEach(function (button) {
    button.addEventListener("click", function () {
      els.query.value = button.getAttribute("data-query") || "";
      els.retrieveOnly.checked = false;
      els.maxStage.value = "light";
      ask();
    });
  });
  setModeBadge(null);
})();